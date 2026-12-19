using System.Text.RegularExpressions;
using Amazon.CDK;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>
/// Disposable private audio benchmark: evidence bucket, a NAT-free single-subnet network and one Fargate measurement task in an
/// explicitly named project. Each entity group is built in <c>BenchmarkAssemblyParts.cs</c>.
/// </summary>
internal static class BenchmarkAssembly
{
    public static void Define(App app)
    {
        var options = BenchmarkOptions.FromContext(new CdkContext(app));
        const string region = ExamWebStack.DeploymentRegion;
        app.Node.SetContext($"availability-zones:account={options.Project}:region={region}", new[] { options.Zone });
        var stack = new Stack(app, "ForeignLanguageLearnerAudioBenchmark", new StackProps
        {
            Env = new Amazon.CDK.Environment { Account = options.Project, Region = region },
            Synthesizer = new BootstraplessSynthesizer(),
            Description = "Disposable private Polish audio measurements; no API or ECS service. Export evidence before cleanup.",
        });
        stack.TemplateOptions.Metadata = new Dictionary<string, object>
        {
            ["AWSToolsMetrics"] = new Dictionary<string, object> { ["AWSAgentToolkit"] = "aws-cloudformation@3" },
        };
        Tags.Of(stack).Add("Purpose", "fll-audio-benchmark");
        var evidence = BenchmarkEvidence.Bucket(stack);
        var network = new BenchmarkNetwork(stack, options.Zone);
        var task = new BenchmarkMeasurementTask(stack, options, evidence);

        (string Name, string Value)[] outputs =
        [
            ("Bucket", evidence.BucketName), ("Cluster", network.Cluster.ClusterArn), ("TaskDefinition", task.Definition.TaskDefinitionArn),
            ("Subnet", network.Vpc.PublicSubnets[0].SubnetId), ("SecurityGroup", network.SecurityGroup.SecurityGroupId), ("ImageDigest", options.Digest),
        ];
        foreach (var (name, value) in outputs)
            new CfnOutput(stack, $"{name}Output", new CfnOutputProps { Value = value }).OverrideLogicalId(name);
        foreach (var resource in stack.Node.FindAll().OfType<CfnResource>())
            resource.AddMetadata("com.aws.cloudformation.Context", new Dictionary<string, string>
            {
                ["why"] = "Disposable private benchmark infrastructure; export evidence before deleting the stack.",
                ["must"] = "Use eu-north-1, no public API or service, and retain project/application resources outside this stack.",
            });
    }
}

/// <summary>Explicit benchmark target read from the CDK context: project, worker image and verified availability zone.</summary>
internal sealed record BenchmarkOptions(string Project, string Repository, string Digest, string Zone)
{
    public static BenchmarkOptions FromContext(CdkContext context)
    {
        var options = new BenchmarkOptions(Value("benchmarkProject"), Value("workerRepositoryName"), Value("workerImageDigest"), Value("benchmarkZone"));
        if (!Regex.IsMatch(options.Project, @"\A[0-9]{12}\z") || !Regex.IsMatch(options.Digest, @"\Asha256:[a-f0-9]{64}\z") ||
            !Regex.IsMatch(options.Repository, @"\A[a-z0-9][a-z0-9._/-]+\z") || !Regex.IsMatch(options.Zone, @"\Aeu-north-1[a-z]\z"))
            throw new ArgumentException("Supply explicit benchmarkProject, workerRepositoryName, workerImageDigest and verified benchmarkZone");
        return options;

        string Value(string name) => context.Optional(name) ?? "";
    }
}
