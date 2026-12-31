using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.Cryptography;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon;
using Amazon.CognitoIdentityProvider;
using Amazon.CognitoIdentityProvider.Model;
using Amazon.Runtime.CredentialManagement;

namespace ForeignLanguageLearner.Release;

/// <summary>
/// Live tests of the model features against the deployed operator backend without a person signing in (docs/LIVE_TESTING.md):
/// <c>backend</c> sends one real request of each kind, <c>ios</c> and <c>android</c> open a debug build signed in as the test user.
/// The requests spend OpenAI credits.
/// </summary>
internal static class LiveTest
{
    internal const string Stack = "ForeignLanguageLearnerOperator-prod";
    internal const string AppId = "com.rubleuskia.foreignlanguagelearner";
    internal const string SessionFile = "live-test-session.json";

    public static async Task<int> Run(string root, string target, string[] arguments)
    {
        if (target is not ("backend" or "ios" or "android")) throw new ArgumentException("Choose live-test backend, ios or android");
        var options = ReleaseArguments.Parse(arguments);
        var profile = options.Optional("--profile") ?? "default";
        var device = target == "backend" ? null : options.Required("--device");
        options.RequireComplete();

        var aws = new AwsCommand(root, profile);
        var backend = LiveTestBackend.Read(await aws.Json<CloudFormationStacks>("cloudformation", "describe-stacks", "--stack-name", Stack));
        using var user = new LiveTestUser(profile, backend);
        var session = await user.SignIn();
        using (var api = new LiveTestApi(backend.ApiUrl, session.AccessToken))
        {
            // The trial is counted for life per user, so a used-up test user is replaced by a new one.
            if (await api.RemainingRequests() < LiveTestRequest.All.Sum(request => request.Units)) session = await user.Recreate();
        }
        switch (target)
        {
            case "ios":
                await OpenIos(root, device!, session);
                break;
            case "android":
                await OpenAndroid(root, device!, session);
                break;
            default:
                return await Check(aws, backend, session);
        }
        Console.WriteLine($"The app on {device} is open as the live test user");
        return 0;
    }

    private static async Task<int> Check(AwsCommand aws, LiveTestBackend backend, LiveTestSession session)
    {
        using var api = new LiveTestApi(backend.ApiUrl, session.AccessToken);
        var started = DateTimeOffset.UtcNow;
        var failed = 0;
        foreach (var request in LiveTestRequest.All)
        {
            var (passed, answer) = await api.Send(request);
            if (!passed) failed++;
            Console.WriteLine($"{(passed ? "PASS" : "FAIL")} {request.Path}: {answer}");
        }
        // An answer from the fallback key looks like any other to the client; only the log tells that the primary key failed.
        await Task.Delay(TimeSpan.FromSeconds(10));
        var resources = await aws.Json<StackResources>("cloudformation", "describe-stack-resources", "--stack-name", Stack);
        var log = resources.Items.Single(item => item.Type == "AWS::Logs::LogGroup" && item.LogicalId?.StartsWith("HandlerLogs", StringComparison.Ordinal) == true).PhysicalId!;
        var events = await aws.Json<LogEvents>("logs", "filter-log-events", "--log-group-name", log,
            "--start-time", started.ToUnixTimeMilliseconds().ToString(System.Globalization.CultureInfo.InvariantCulture), "--filter-pattern", "\"FLL/Inference\"");
        foreach (var line in events.Items) Console.WriteLine($"PROVIDER {line.Message?.Trim()}");
        Console.WriteLine($"{LiveTestRequest.All.Count - failed} of {LiveTestRequest.All.Count} requests answered, {events.Items.Count} provider failures or fallback answers");
        return failed == 0 && events.Items.Count == 0 ? 0 : 1;
    }

    private static async Task OpenIos(string root, string device, LiveTestSession session)
    {
        var container = (await ExternalCommand.Run(root, "xcrun", ["simctl", "get_app_container", device, AppId, "data"])).Trim();
        await session.Write(Path.Combine(container, "tmp", SessionFile));
        await ExternalCommand.Run(root, "xcrun", ["simctl", "launch", "--terminate-running-process", device, AppId, "--live-test-session"]);
    }

    private static async Task OpenAndroid(string root, string device, LiveTestSession session)
    {
        const string remote = $"/data/local/tmp/{SessionFile}";
        var local = Path.Combine(Path.GetTempPath(), $"live-test-{Guid.NewGuid():N}.json");
        try
        {
            await session.Write(local);
            await Adb("push", local, remote);
            await Adb("shell", $"chmod 644 {remote} && run-as {AppId} sh -c 'mkdir -p files && cp {remote} files/{SessionFile}'");
        }
        finally
        {
            File.Delete(local);
            await Adb("shell", "rm", "-f", remote);
        }
        await Adb("shell", "am", "start", "-S", "-n", $"{AppId}/.MainActivity", "--ez", "live-test-session", "true");

        Task<string> Adb(params string[] command) => ExternalCommand.Run(root, "adb", ["-s", device, .. command]);
    }
}

/// <summary>The deployed backend, from the outputs of the operator stack.</summary>
internal sealed record LiveTestBackend(string ApiUrl, string UserPoolId, string ClientId)
{
    public static LiveTestBackend Read(CloudFormationStacks stacks)
    {
        var outputs = stacks.Items.Single().Outputs ?? [];
        return new LiveTestBackend(Output("ApiUrl"), Output("UserPoolId"), Output("ClientId"));

        string Output(string key) => outputs.SingleOrDefault(output => output.OutputKey == key)?.OutputValue is { Length: > 0 } value
            ? value : throw new InvalidOperationException($"The operator stack has no output {key}");
    }
}

/// <summary>Tokens of the test user in the form the debug apps read.</summary>
internal sealed record LiveTestSession(
    [property: JsonPropertyName("access_token")] string AccessToken,
    [property: JsonPropertyName("refresh_token")] string RefreshToken,
    [property: JsonPropertyName("expires_at")] long ExpiresAt)
{
    public async Task Write(string path)
    {
        File.Delete(path);
        var file = new FileStreamOptions { Mode = FileMode.CreateNew, Access = FileAccess.Write };
        if (!OperatingSystem.IsWindows()) file.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
        await using var stream = new FileStream(path, file);
        await JsonSerializer.SerializeAsync(stream, this);
    }
}

/// <summary>
/// The synthetic pool user <see cref="Name"/>, without the operator role. Its password is random, set anew for every sign-in and kept
/// nowhere, so only someone with AWS credentials of the project can sign in as it.
/// </summary>
internal sealed class LiveTestUser(string profile, LiveTestBackend backend) : IDisposable
{
    public const string Name = "live-test";
    private readonly AmazonCognitoIdentityProviderClient cognito = Client(profile);

    public async Task<LiveTestSession> SignIn()
    {
        try { await cognito.AdminGetUserAsync(new AdminGetUserRequest { UserPoolId = backend.UserPoolId, Username = Name }); }
        catch (UserNotFoundException) { await Create(); }
        var password = Password();
        await cognito.AdminSetUserPasswordAsync(new AdminSetUserPasswordRequest
        {
            UserPoolId = backend.UserPoolId, Username = Name, Password = password, Permanent = true,
        });
        var reply = await cognito.AdminInitiateAuthAsync(new AdminInitiateAuthRequest
        {
            UserPoolId = backend.UserPoolId, ClientId = backend.ClientId, AuthFlow = AuthFlowType.ADMIN_USER_PASSWORD_AUTH,
            AuthParameters = new Dictionary<string, string> { ["USERNAME"] = Name, ["PASSWORD"] = password },
        });
        var tokens = reply.AuthenticationResult ?? throw new InvalidOperationException($"Cognito asked for {reply.ChallengeName} instead of signing the test user in");
        return new LiveTestSession(tokens.AccessToken, tokens.RefreshToken,
            DateTimeOffset.UtcNow.AddSeconds(tokens.ExpiresIn ?? 0).ToUnixTimeSeconds());
    }

    /// <summary>A new user has a new Cognito subject and with it an unused trial.</summary>
    public async Task<LiveTestSession> Recreate()
    {
        await cognito.AdminDeleteUserAsync(new AdminDeleteUserRequest { UserPoolId = backend.UserPoolId, Username = Name });
        return await SignIn();
    }

    public void Dispose() => cognito.Dispose();

    private Task Create() => cognito.AdminCreateUserAsync(new AdminCreateUserRequest
    {
        UserPoolId = backend.UserPoolId, Username = Name, MessageAction = MessageActionType.SUPPRESS,
    });

    /// <summary>256 random bits, with a suffix that satisfies every character class of the pool's policy.</summary>
    internal static string Password() => Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(32)) + "aA1!";

    private static AmazonCognitoIdentityProviderClient Client(string profile) =>
        new CredentialProfileStoreChain().TryGetAWSCredentials(profile, out var credentials)
            ? new(credentials, new AmazonCognitoIdentityProviderConfig { RegionEndpoint = RegionEndpoint.EUNorth1, Timeout = TimeSpan.FromSeconds(30) })
            : throw new InvalidOperationException($"AWS profile {profile} is unavailable");
}

/// <summary>One model request with the body the apps send.</summary>
internal sealed record LiveTestRequest(string Path, object Body, int Units = 1)
{
    private const string Sentence = "Anna czyta książkę przy oknie.";

    public static IReadOnlyList<LiveTestRequest> All { get; } =
    [
        new("v1/context-analyses", new ContextBody { SelectedText = "czyta", Context = Sentence, Location = 5, Length = 5, WordsToExplain = ["czyta"] }),
        // The dear model understands this one and the others do not (docs/TRANSLATION_MODEL_BENCHMARK.md).
        new("v1/precise-translations", new ContextBody
        {
            SelectedText = "w odległej rwany stronie", Context = "Niech leży niczym suchy kwiat w odległej rwany stronie.", Location = 30, Length = 24,
            WordsToExplain = ["odległej", "rwany", "stronie"],
        }, Units: 30),
        new("v1/word-explanations", new WordBody { SelectedText = "książkę", Context = Sentence, Location = 11, Length = 7, Lemma = "książka" }),
        new("v1/listening-choices", new ListeningBody { Phrase = Sentence, Translation = "Анна читает книгу у окна." }),
        new("v1/sentence-questions", new QuestionBody { Sentence = Sentence, SelectedText = "książkę", Kind = "why_this_form" }),
        // Four sentences are two units: one for every three begun.
        new("v1/page-translations", new PageBody
        {
            Sentences = ["— Kto tam?", "— To ja.", "Za drzwiami zapadła cisza.", "Anna otworzyła okno."],
        }, Units: 2),
    ];

    internal abstract record LanguageBody
    {
        [JsonPropertyName("schema_version")] public int SchemaVersion { get; init; } = 1;
        [JsonPropertyName("source_language")] public string SourceLanguage { get; init; } = "pl";
        [JsonPropertyName("target_language")] public string TargetLanguage { get; init; } = "ru";
    }

    internal abstract record SelectionBody : LanguageBody
    {
        [JsonPropertyName("selected_text")] public required string SelectedText { get; init; }
        [JsonPropertyName("context")] public required string Context { get; init; }
        [JsonPropertyName("selection_location_utf16")] public required int Location { get; init; }
        [JsonPropertyName("selection_length_utf16")] public required int Length { get; init; }
    }

    internal sealed record ContextBody : SelectionBody
    {
        [JsonPropertyName("words_to_explain")] public required IReadOnlyList<string> WordsToExplain { get; init; }
    }

    internal sealed record WordBody : SelectionBody
    {
        [JsonPropertyName("lemma")] public required string Lemma { get; init; }
    }

    internal sealed record ListeningBody : LanguageBody
    {
        [JsonPropertyName("phrase")] public required string Phrase { get; init; }
        [JsonPropertyName("dictionary_translation")] public required string Translation { get; init; }
    }

    internal sealed record PageBody : LanguageBody
    {
        [JsonPropertyName("sentences")] public required IReadOnlyList<string> Sentences { get; init; }
    }

    internal sealed record QuestionBody : LanguageBody
    {
        [JsonPropertyName("sentence")] public required string Sentence { get; init; }
        [JsonPropertyName("selected_text")] public string? SelectedText { get; init; }
        [JsonPropertyName("question_kind")] public required string Kind { get; init; }
        [JsonPropertyName("question")] public string? Question { get; init; }
    }
}

/// <summary>The account API as the test user calls it.</summary>
internal sealed class LiveTestApi : IDisposable
{
    private readonly HttpClient http;

    public LiveTestApi(string url, string token, HttpMessageHandler? handler = null)
    {
        http = new HttpClient(handler ?? new HttpClientHandler { AllowAutoRedirect = false })
        {
            BaseAddress = new Uri(url.TrimEnd('/') + "/"), Timeout = TimeSpan.FromSeconds(40),
        };
        http.DefaultRequestHeaders.Authorization = new AuthenticationHeaderValue("Bearer", token);
    }

    public async Task<int> RemainingRequests()
    {
        using var reply = await http.GetAsync("v1/me");
        if (!reply.IsSuccessStatusCode) throw new InvalidOperationException($"GET v1/me answered HTTP {(int)reply.StatusCode}: {await reply.Content.ReadAsStringAsync()}");
        var account = await reply.Content.ReadFromJsonAsync<Account>();
        return account?.Library?.ModelRequests?.Remaining ?? throw new InvalidOperationException("The test user has no trial: it must not be an operator");
    }

    /// <summary>Sends the request once; a failure is reported and never repeated, because a repeat could pay twice.</summary>
    public async Task<(bool Passed, string Answer)> Send(LiveTestRequest request)
    {
        using var message = new HttpRequestMessage(HttpMethod.Post, request.Path) { Content = JsonContent.Create(request.Body, request.Body.GetType()) };
        message.Headers.Add("Idempotency-Key", Guid.NewGuid().ToString("D"));
        try
        {
            using var reply = await http.SendAsync(message);
            var text = await reply.Content.ReadAsStringAsync();
            if (reply.StatusCode != HttpStatusCode.OK) return (false, $"HTTP {(int)reply.StatusCode} {text}");
            var view = JsonSerializer.Deserialize<RequestView>(text);
            return view is { State: "succeeded", Result: { ValueKind: JsonValueKind.Object } result } ? (true, Readable(result)) : (false, text);
        }
        catch (TaskCanceledException) { return (false, "no answer in 40 seconds"); }
    }

    public void Dispose() => http.Dispose();

    private static string Readable(JsonElement result) => JsonSerializer.Serialize(result,
        new JsonSerializerOptions { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping });

    private sealed record Account([property: JsonPropertyName("library")] AccountLibrary? Library);

    private sealed record AccountLibrary([property: JsonPropertyName("model_requests")] RequestAllowance? ModelRequests);

    private sealed record RequestAllowance([property: JsonPropertyName("remaining")] int Remaining);

    /// <summary>The result's shape depends on the request kind and is only shown, so it stays open JSON.</summary>
    private sealed record RequestView(
        [property: JsonPropertyName("state")] string? State,
        [property: JsonPropertyName("result")] JsonElement? Result);
}

internal sealed record StackResources([property: JsonPropertyName("StackResources")] IReadOnlyList<StackResource>? Resources)
{
    public IReadOnlyList<StackResource> Items => Resources ?? [];
}

internal sealed record StackResource(
    [property: JsonPropertyName("LogicalResourceId")] string? LogicalId,
    [property: JsonPropertyName("PhysicalResourceId")] string? PhysicalId,
    [property: JsonPropertyName("ResourceType")] string? Type);

internal sealed record LogEvents([property: JsonPropertyName("events")] IReadOnlyList<LogEvent>? Events)
{
    public IReadOnlyList<LogEvent> Items => Events ?? [];
}

internal sealed record LogEvent([property: JsonPropertyName("message")] string? Message);
