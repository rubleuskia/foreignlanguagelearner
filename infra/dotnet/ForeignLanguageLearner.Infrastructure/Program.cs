using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;
using ForeignLanguageLearner.Infrastructure;

var app = new App();
var context = new CdkContext(app);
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
        }, Code.FromAsset(Path.GetFullPath(context.Required("examWebLambdaZip"))), context.Required("examWebDomainPrefix"), WorkspacePath("web", "exams"));
        break;
    case ["alignment"]:
        var requestedRegion = context.Optional("region") ?? System.Environment.GetEnvironmentVariable("CDK_DEFAULT_REGION") ?? environment.Region;
        if (requestedRegion != environment.Region) throw new ArgumentException("Alignment requires eu-north-1");
        _ = new AlignmentStack(app, "ForeignLanguageLearnerAlignmentDev", new StackProps
        {
            Env = environment, Description = "Public-test, capability-authorized audio/TXT alignment backend",
        }, context.Zip("alignmentAsset"));
        break;
    case ["operator"]:
        OperatorAssembly.Define(app, environment);
        break;
    case ["benchmark"]:
        BenchmarkAssembly.Define(app);
        break;
    default:
        throw new ArgumentException("Supply exam-web, cloud, alignment, operator or benchmark");
}
app.Synth();

static string WorkspacePath(params string[] segments)
{
    DirectoryInfo? root = new(Directory.GetCurrentDirectory());
    while (root is not null && !File.Exists(Path.Combine(root.FullName, "ForeignLanguageLearner.sln"))) root = root.Parent;
    if (root is null) throw new InvalidOperationException("Run the infrastructure app from the repository");
    return Path.Combine([root.FullName, .. segments]);
}
