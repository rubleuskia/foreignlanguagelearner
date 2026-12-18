using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;
using ForeignLanguageLearner.Infrastructure;
using System.Globalization;
using System.Text.RegularExpressions;

var app = new App();
var environment = new Amazon.CDK.Environment
{
    Account = System.Environment.GetEnvironmentVariable("CDK_DEFAULT_ACCOUNT"),
    Region = ExamWebStack.DeploymentRegion,
};
switch (args)
{
    case ["cloud"]:
        CloudAssembly.Define(app, new StackProps { Env = environment });
        break;
    case ["exam-web"]:
        _ = new ExamWebStack(app, "ForeignLanguageLearnerExamWebTest", new StackProps
        {
            Env = environment, Description = "Isolated test website and .NET exam API; does not modify operator resources",
        }, Code.FromAsset(Path.GetFullPath(RequireContext("examWebLambdaZip"))), RequireContext("examWebDomainPrefix"), WorkspacePath("web", "exams"));
        break;
    case ["alignment"]:
        var requestedRegion = Context("region") ?? System.Environment.GetEnvironmentVariable("CDK_DEFAULT_REGION") ?? environment.Region;
        if (requestedRegion != environment.Region) throw new ArgumentException("Alignment requires eu-north-1");
        _ = new AlignmentStack(app, "ForeignLanguageLearnerAlignmentDev", new StackProps
        {
            Env = environment, Description = "Public-test, capability-authorized audio/TXT alignment backend",
        }, Zip(RequireContext("alignmentAsset")));
        break;
    case ["operator"]:
        Operator();
        break;
    case ["benchmark"]:
        BenchmarkAssembly.Define(app);
        break;
    default:
        throw new ArgumentException("Supply exam-web, cloud, alignment, operator or benchmark");
}
app.Synth();

string? Context(string name) => app.Node.TryGetContext(name) as string;
string RequireContext(string name) => Context(name) is { Length: > 0 } value
    ? value : throw new ArgumentException($"Supply CDK context {name}");

static string WorkspacePath(params string[] segments)
{
    DirectoryInfo? root = new(Directory.GetCurrentDirectory());
    while (root is not null && !File.Exists(Path.Combine(root.FullName, "ForeignLanguageLearner.sln"))) root = root.Parent;
    if (root is null) throw new InvalidOperationException("Run the infrastructure app from the repository");
    return Path.Combine([root.FullName, .. segments]);
}

void Operator()
{
    var code = RequireContext("operatorAsset");
    var alignmentEnabled = Context("operatorAlignment") != "false";
    var zones = Context("workerAvailabilityZones")?.Split(',') ?? [];
    if (alignmentEnabled)
    {
        if (zones.Length != 2 || zones.Distinct(StringComparer.Ordinal).Count() != 2 || zones.Any(zone => !Regex.IsMatch(zone, @"\Aeu-north-1[a-z]\z")))
            throw new ArgumentException("Supply two verified Stockholm workerAvailabilityZones for lookup-free preparation");
        app.Node.SetContext($"availability-zones:account={environment.Account}:region={environment.Region}", zones);
    }
    if (!int.TryParse(Context("dailyModelLimit") ?? "50", NumberStyles.None, CultureInfo.InvariantCulture, out var dailyLimit))
        throw new ArgumentException("dailyModelLimit must be an integer");
    var props = new StackProps { Env = environment };
    var foundation = new OperatorStack(app, "ForeignLanguageLearnerOperator-prod", props, Zip(code),
        Context("operatorUsername") ?? "operator", dailyLimit, RequireContext("openaiSecretArn"), alignmentEnabled);
    if (alignmentEnabled)
    {
        _ = new AlignmentStack(app, "ForeignLanguageLearnerOperatorAlignment-prod", props, Zip(RequireContext("alignmentAsset")),
            operatorStack: foundation, availabilityZones: zones, bookCode: Zip(code));
    }
}

static Code Zip(string source)
{
    var path = Path.GetFullPath(source);
    if (!path.EndsWith(".zip", StringComparison.Ordinal) || !File.Exists(path)) throw new ArgumentException("Supply a packaged Lambda ZIP");
    return Code.FromAsset(path);
}
