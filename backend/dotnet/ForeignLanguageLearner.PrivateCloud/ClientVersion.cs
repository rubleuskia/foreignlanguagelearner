using System.Text.Json.Serialization;
using System.Text.RegularExpressions;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// The app that sent a request, from its <c>X-Client</c> header: <c>ios/0.1.0/4.1/release</c> is the platform, the version people see
/// in the store, the build number and the kind of build. It names a build and nothing about the person or the device.
/// </summary>
internal sealed partial record ClientVersion(string Platform, Version Version, string Build, bool IsDebug)
{
    public const string HeaderName = "X-Client";

    /// <summary><c>null</c> for a caller that is not one of the apps (a store, <c>live-test</c>) and for a malformed header.</summary>
    public static ClientVersion? Of(CloudRequest request) =>
        Header().Match(request.Header(HeaderName) ?? "") is { Success: true } match
            ? new(match.Groups["platform"].Value, Version.Parse(match.Groups["version"].Value), match.Groups["build"].Value, match.Groups["kind"].Value == "debug")
            : null;

    /// <summary>The header as the logs carry it.</summary>
    public override string ToString() => $"{Platform}/{Version}/{Build}/{(IsDebug ? "debug" : "release")}";

    [GeneratedRegex(@"\A(?<platform>ios|android)/(?<version>[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4})/(?<build>[0-9]{1,10}(?:\.[0-9]{1,10}){0,2})/(?<kind>release|debug)\z")]
    private static partial Regex Header();
}

/// <summary>
/// The oldest version of each app the backend still serves (<c>minimumIosVersion</c> and <c>minimumAndroidVersion</c> in the CDK context);
/// <c>null</c> serves every version. A published build cannot be taken back, so this is the only way to retire a broken one.
/// </summary>
internal sealed record MinimumVersions(Version? Ios, Version? Android)
{
    /// <summary>Routes an outdated app may still call: a purchase already paid for, the deletion of the account and the feedback.</summary>
    private static readonly IReadOnlySet<string> AlwaysServed = new HashSet<string>(StringComparer.Ordinal)
    {
        "POST /v1/purchases/apple", "POST /v1/purchases/google", "DELETE /v1/me", "GET /v1/feedback", "POST /v1/feedback",
    };

    public static MinimumVersions Configured() => new(Setting("MINIMUM_IOS_VERSION"), Setting("MINIMUM_ANDROID_VERSION"));

    /// <summary>Refuses an outdated app with <c>426 UPDATE_REQUIRED</c>. Debug builds pass: their version is not that of a release.</summary>
    public void Require(CloudRequest request)
    {
        if (ClientVersion.Of(request) is not { IsDebug: false } client || AlwaysServed.Contains(request.Route ?? "")) return;
        if (client.Version < (client.Platform == "ios" ? Ios : Android)) throw new CloudException("UPDATE_REQUIRED", 426);
    }

    private static Version? Setting(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? Version.TryParse(value, out var version) ? version : throw new InvalidOperationException($"Invalid {name}")
        : null;
}

/// <summary>A request an API route refused, with the code the app received.</summary>
internal sealed record ApiRefusedLog
{
    [JsonPropertyName("event")] public string Event { get; init; } = "api_refused";
    [JsonPropertyName("route")] public required string? Route { get; init; }
    [JsonPropertyName("status")] public required int Status { get; init; }
    [JsonPropertyName("code")] public required string Code { get; init; }
    [JsonPropertyName("client")] public required string? Client { get; init; }

    public static ApiRefusedLog Of(CloudRequest request, CloudException error) =>
        new() { Route = request.Route, Status = error.Status, Code = error.Code, Client = ClientVersion.Of(request)?.ToString() };
}
