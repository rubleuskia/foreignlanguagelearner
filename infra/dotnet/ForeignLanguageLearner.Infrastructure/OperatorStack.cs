using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Authorizers;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.SNS;
using Constructs;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed record OperatorOptions
{
    public required string GoogleClientId { get; init; }
    public required string GoogleClientSecretArn { get; init; }
    public required string LoginDomainPrefix { get; init; }
    /// <summary>Sign in with Apple; <c>null</c> leaves Google as the only provider.</summary>
    public AppleSignInOptions? AppleSignIn { get; init; }
    public required int DailyModelLimit { get; init; }
    public required string OpenAiSecretArn { get; init; }
    public required bool AlignmentEnabled { get; init; }
    /// <summary>Lifetime model requests of a signed-in user without the operator group.</summary>
    public int TrialRequests { get; init; } = 100;
    /// <summary>Model requests of all trial users together per UTC day: a cost ceiling against a flood of new accounts.</summary>
    public int TrialDailyLimit { get; init; } = 3000;
    /// <summary>Model requests a person with Premium may make per UTC month.</summary>
    public int PremiumRequests { get; init; } = 5000;
    /// <summary>Model requests of all Premium users together per UTC day: a cost ceiling apart from the trial users' one.</summary>
    public int PremiumDailyLimit { get; init; } = 25000;
    /// <summary>Model requests one trial user may send per UTC day, failed ones included.</summary>
    public int TrialDailyAttempts { get; init; } = 150;
    /// <summary>Model requests one person with Premium may send per UTC day, failed ones included: failed requests give their units
    /// back, so without it a person whose requests keep failing could call the model without end.</summary>
    public int PremiumDailyAttempts { get; init; } = 600;
    /// <summary>Gigabytes of own books (uploads and results) one person may keep in the cloud. Files have no expiry, so this bounds
    /// what a subscriber costs in storage.</summary>
    public int PremiumStorageGigabytes { get; init; } = 10;
    /// <summary>Gigabytes of book archives a person may be given to download per UTC day, with Premium too: data transfer is paid per byte.</summary>
    public int DownloadDailyGigabytes { get; init; } = 5;
    /// <summary>Audio hours of own files a person may align per UTC month with Premium; without Premium own files are not aligned.</summary>
    public int PremiumAlignmentHours { get; init; } = 20;
    /// <summary>Alignment requests each person may create per UTC day: bounds repeated failing alignments, which use no hours.</summary>
    public int AlignmentDailyLimit { get; init; } = 10;
    public string TrialModel { get; init; } = "gpt-6-luna";
    /// <summary>
    /// Book worker tasks (8 vCPU each) that may align at once. 1 until the App Store release, 4 after it; bounded by the project's
    /// Fargate On-Demand vCPU quota of 32 (docs/PRODUCTION_CHECKLIST.md).
    /// </summary>
    public int BookWorkerLimit { get; init; } = 1;
    /// <summary>Sentence questions each person (operators included) may ask per UTC day.</summary>
    public int QuestionDailyLimit { get; init; } = 30;
    /// <summary>Catalog books an account chooses without Premium, for good.</summary>
    public int FreeCatalogBooks { get; init; } = 3;
    /// <summary>New catalog books a person may add per UTC month with Premium. They stay when it ends, so this keeps one month of Premium
    /// from taking the whole catalog.</summary>
    public int PremiumCatalogBooks { get; init; } = 15;
    /// <summary>Works of the catalog shorter than this many minutes count in neither limit.</summary>
    public int ShortWorkMinutes { get; init; } = 10;
    /// <summary>Catalog book IDs offered first, the best one first. A setting and not a field of the catalog, whose records are replaced
    /// every week.</summary>
    public IReadOnlyList<string> PopularBooks { get; init; } = DefaultPopularBooks;
    /// <summary>Approved by the owner on 2027-01-02, from simple to difficult (knowledgebase/decisions/2027-01-02-three-books-of-ones-choice-from-the-whole-catalog.md).</summary>
    public static readonly IReadOnlyList<string> DefaultPopularBooks =
    [
        "wl-sniezka-041b2569",
        "wl-legendy-warszawskie-zlota-kaczka-f3eabe0c",
        "wl-brzydkie-kaczatko-5647f710",
        "wl-carroll-alicja-w-krainie-czarow-537c341c",
        "wl-piekna-bestia-23ae5fd8",
        "wl-hugh-lofting-doktor-dolittle-i-jego-zwierzeta-c714da8a",
        "wl-katarynka-3dab91e1",
        "wl-krolowa-sniegu-77ed75d7",
        "wl-porter-pollyanna-806cc8b0",
        "wl-salten-bambi-884baadb",
        "wl-hoffmann-dziadek-do-orzechow-11343e99",
        "wl-robinson-crusoe-6e335391",
        "wl-klechdy-sezamowe-ali-baba-i-czterdziestu-zbojcow-bef34cac",
        "wl-tajemniczy-ogrod-4b89d8e3",
        "wl-przygody-tomka-sawyera-5308cace",
        "wl-czarny-kot-f079bf5b",
        "wl-latarnik-1f5a1fa1",
        "wl-pies-baskervilleow-06d59fdf",
        "wl-w-80-dni-dookola-swiata-62c26da6",
        "wl-orwell-rok-1984-fdc8bc68",
    ];
    /// <summary>App Store purchases; <c>null</c> keeps Premium off sale there.</summary>
    public AppleOptions? Apple { get; init; }
    /// <summary>Google Play purchases; <c>null</c> keeps Premium off sale there.</summary>
    public GooglePlayOptions? GooglePlay { get; init; }
}

internal sealed record AppleSignInOptions
{
    /// <summary>The Services ID in the Apple Developer portal, not the app's bundle ID.</summary>
    public required string ServicesId { get; init; }
    public required string TeamId { get; init; }
    public required string KeyId { get; init; }
    /// <summary>Secret with the Sign in with Apple key: <c>private_key</c>, the content of the <c>.p8</c> file.</summary>
    public required string SecretArn { get; init; }
}

internal sealed record AppleOptions
{
    /// <summary>The iOS app (<c>PRODUCT_BUNDLE_IDENTIFIER</c> in <c>project.yml</c>).</summary>
    public const string BundleId = "com.rubleuskia.foreignlanguagelearner";
    /// <summary>Kept in step with <c>PremiumProduct</c> in the app and the products in App Store Connect.</summary>
    public static readonly IReadOnlyList<string> Products = [$"{BundleId}.premium.monthly", $"{BundleId}.premium.yearly"];

    /// <summary>Secret with the App Store Connect In-App Purchase key: <c>private_key</c> (PEM), <c>key_id</c> and <c>issuer_id</c>.</summary>
    public required string ApiSecretArn { get; init; }
    /// <summary><c>Sandbox</c>, and for a released app also <c>Production</c>: App Review and TestFlight keep buying in Sandbox.</summary>
    public required IReadOnlyList<string> Environments { get; init; }
    /// <summary>The numeric Apple ID of the app, required for <c>Production</c>.</summary>
    public long? AppId { get; init; }
}

internal sealed record GooglePlayOptions
{
    /// <summary>The Android app (<c>applicationId</c> in <c>android/app/build.gradle.kts</c>).</summary>
    public const string PackageName = "com.rubleuskia.foreignlanguagelearner";
    /// <summary>One subscription whose base plans are the monthly and the yearly plan, so nobody can hold both at once. Google limits
    /// product ids to 40 characters.</summary>
    public static readonly IReadOnlyList<string> Products = ["premium"];

    /// <summary>Secret with the key file (JSON) of the service account that reads and acknowledges purchases.</summary>
    public required string ServiceAccountSecretArn { get; init; }
    /// <summary>Email of the service account whose token the Pub/Sub push subscription adds to notifications.</summary>
    public required string PushServiceAccount { get; init; }
}

/// <summary>
/// Operator backend: the Google-federated operator user pool, request, sync report and feedback tables, the throttled JWT-protected HTTP API, the operator Lambda with
/// library, exam and model access, and its alarms. Each entity group is built in <c>OperatorStackParts.cs</c>.
/// </summary>
internal sealed class OperatorStack : Stack
{
    public const string ScopeName = "aws.cognito.signin.user.admin";
    public HttpApi Api { get; }
    public HttpJwtAuthorizer Authorizer { get; }
    public Table Table { get; }
    public Table Feedback { get; }
    public Dictionary<string, string> Common { get; }
    public Topic Alarms { get; }
    /// <summary>Most book worker tasks at once (<see cref="OperatorOptions.BookWorkerLimit"/>).</summary>
    public int BookWorkerLimit { get; }
    /// <summary>Catalog books offered first (<see cref="OperatorOptions.PopularBooks"/>).</summary>
    public IReadOnlyList<string> PopularBooks { get; }

    public OperatorStack(Construct scope, string id, StackProps props, Code code, OperatorOptions options) : base(scope, id, props)
    {
        if (props.Env?.Region != ExamWebStack.DeploymentRegion) throw new ArgumentException("Operator requires eu-north-1");
        if (!Regex.IsMatch(options.GoogleClientId, @"\A[0-9]+-[a-z0-9]+\.apps\.googleusercontent\.com\z"))
            throw new ArgumentException("googleClientId must be a Google OAuth web client ID");
        if (!Regex.IsMatch(options.GoogleClientSecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
            throw new ArgumentException("googleClientSecretArn must be a complete secret ARN in the selected project and Region");
        if (!Regex.IsMatch(options.LoginDomainPrefix, @"\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\z")) throw new ArgumentException("Invalid operatorLoginDomainPrefix");
        if (options.AppleSignIn is { } appleSignIn)
        {
            if (!Regex.IsMatch(appleSignIn.ServicesId, @"\A[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+\z") || appleSignIn.ServicesId == AppleOptions.BundleId)
                throw new ArgumentException("appleSignInServicesId must be an Apple Services ID, not the app's bundle ID");
            if (!Regex.IsMatch(appleSignIn.TeamId, @"\A[A-Z0-9]{10}\z") || !Regex.IsMatch(appleSignIn.KeyId, @"\A[A-Z0-9]{10}\z"))
                throw new ArgumentException("appleSignInTeamId and appleSignInKeyId must be 10-character Apple IDs");
            if (!Regex.IsMatch(appleSignIn.SecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
                throw new ArgumentException("appleSignInSecretArn must be a complete secret ARN in the selected project and Region");
        }
        if (options.DailyModelLimit is < 1 or > 1000) throw new ArgumentException("dailyModelLimit must be 1..1000");
        if (options.TrialRequests is < 1 or > 10000) throw new ArgumentException("trialRequests must be 1..10000");
        if (options.TrialDailyLimit is < 1 or > 100000) throw new ArgumentException("trialDailyLimit must be 1..100000");
        if (options.PremiumRequests is < 1 or > 100000) throw new ArgumentException("premiumRequests must be 1..100000");
        if (options.PremiumDailyLimit is < 1 or > 100000) throw new ArgumentException("premiumDailyLimit must be 1..100000");
        if (options.QuestionDailyLimit is < 1 or > 1000) throw new ArgumentException("questionDailyLimit must be 1..1000");
        if (options.TrialDailyAttempts is < 1 or > 100000) throw new ArgumentException("trialDailyAttempts must be 1..100000");
        if (options.PremiumDailyAttempts is < 1 or > 100000) throw new ArgumentException("premiumDailyAttempts must be 1..100000");
        if (options.PremiumStorageGigabytes is < 1 or > 1000) throw new ArgumentException("premiumStorageGigabytes must be 1..1000");
        if (options.DownloadDailyGigabytes is < 1 or > 1000) throw new ArgumentException("downloadDailyGigabytes must be 1..1000");
        if (options.PremiumAlignmentHours is < 1 or > 1000) throw new ArgumentException("premiumAlignmentHours must be 1..1000");
        if (options.AlignmentDailyLimit is < 1 or > 1000) throw new ArgumentException("alignmentDailyLimit must be 1..1000");
        if (options.BookWorkerLimit is < 1 or > 10) throw new ArgumentException("bookWorkerLimit must be 1..10");
        BookWorkerLimit = options.BookWorkerLimit;
        PopularBooks = options.PopularBooks;
        // Kept in step with TranslationProtocol.ModelReasoning; the Lambda rejects any other model at start too.
        if (options.TrialModel is not ("gpt-6-luna" or "gpt-6.1-terra" or "gpt-6.1-sol"))
            throw new ArgumentException("trialModel must be a supported model");
        if (!Regex.IsMatch(options.OpenAiSecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
            throw new ArgumentException("openaiSecretArn must be a complete secret ARN in the selected project and Region");
        if (options.FreeCatalogBooks is < 1 or > 100) throw new ArgumentException("freeCatalogBooks must be 1..100");
        if (options.PremiumCatalogBooks is < 1 or > 1000) throw new ArgumentException("premiumCatalogBooks must be 1..1000");
        if (options.ShortWorkMinutes is < 1 or > 120) throw new ArgumentException("shortWorkMinutes must be 1..120");
        // All variables of a Lambda function together are limited to 4 KB.
        if (options.PopularBooks.Count > 40 || options.PopularBooks.Distinct(StringComparer.Ordinal).Count() != options.PopularBooks.Count ||
            options.PopularBooks.Any(book => !Regex.IsMatch(book, @"\A[a-z0-9-]{1,120}\z")) || string.Join(',', options.PopularBooks).Length > 2048)
            throw new ArgumentException("popularBooks must be at most 40 different comma-separated catalog book IDs, 2048 characters together");
        if (options.Apple is { } apple)
        {
            if (!Regex.IsMatch(apple.ApiSecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
                throw new ArgumentException("appleApiSecretArn must be a complete secret ARN in the selected project and Region");
            if (apple.Environments.Count == 0 || apple.Environments.Any(item => item is not ("Sandbox" or "Production")))
                throw new ArgumentException("appleEnvironments must be Sandbox, Production or both, comma-separated");
            if (apple.Environments.Contains("Production") && apple.AppId is not > 0)
                throw new ArgumentException("Production purchases require appleAppId, the numeric Apple ID of the app");
        }
        if (options.GooglePlay is { } google)
        {
            if (!Regex.IsMatch(google.ServiceAccountSecretArn, $@"\Aarn:aws:secretsmanager:{ExamWebStack.DeploymentRegion}:{Regex.Escape(Account)}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{{6}}\z"))
                throw new ArgumentException("googlePlaySecretArn must be a complete secret ARN in the selected project and Region");
            if (!Regex.IsMatch(google.PushServiceAccount, @"\A[a-z0-9-]+@[a-z0-9.-]+\.gserviceaccount\.com\z"))
                throw new ArgumentException("googlePlayPushAccount must be the email of a Google service account");
        }
        var signIn = new OperatorSignIn(this, options);
        Table = OperatorStorage.Requests(this);
        var syncReports = OperatorStorage.SyncReports(this);
        Feedback = OperatorStorage.Feedback(this);
        var api = new OperatorHttpApi(this, signIn);
        (Api, Authorizer) = (api.Api, api.Authorizer);
        Common = OperatorEnvironment.Common(options, signIn, Table);
        var handler = new OperatorHandler(this, new OperatorHandlerProps
        {
            Code = code, Environment = Common, Table = Table, SyncReports = syncReports, Feedback = Feedback, Options = options,
        });
        api.AddRoutes(handler.Function);
        Alarms = new OperatorMonitoring(this, handler, Api, options).Topic;
        new OperatorModelCheck(this, code, options, Alarms);

        new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = Api.ApiEndpoint });
        new CfnOutput(this, "UserPoolId", new CfnOutputProps { Value = signIn.Pool.UserPoolId });
        new CfnOutput(this, "ClientId", new CfnOutputProps { Value = signIn.Client.UserPoolClientId });
        new CfnOutput(this, "LoginUrl", new CfnOutputProps { Value = signIn.Domain.BaseUrl() });
        new CfnOutput(this, "OperatorGroupName", new CfnOutputProps { Value = OperatorSignIn.GroupName });
        new CfnOutput(this, "OpenAIModelId", new CfnOutputProps { Value = "gpt-6.1-terra" });
        new CfnOutput(this, "AlarmTopicArn", new CfnOutputProps { Value = Alarms.TopicArn });
    }
}
