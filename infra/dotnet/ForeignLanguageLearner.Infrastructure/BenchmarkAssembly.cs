using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.EC2;
using Amazon.CDK.AWS.ECR;
using Amazon.CDK.AWS.ECS;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using EcsCluster = Amazon.CDK.AWS.ECS.Cluster;

namespace ForeignLanguageLearner.Infrastructure;

internal static class BenchmarkAssembly
{
    public static void Define(App app)
    {
        var project = Context("benchmarkProject");
        var digest = Context("workerImageDigest");
        var repository = Context("workerRepositoryName");
        var zone = Context("benchmarkZone");
        if (!Regex.IsMatch(project, @"\A[0-9]{12}\z") || !Regex.IsMatch(digest, @"\Asha256:[a-f0-9]{64}\z") ||
            !Regex.IsMatch(repository, @"\A[a-z0-9][a-z0-9._/-]+\z") || !Regex.IsMatch(zone, @"\Aeu-north-1[a-z]\z"))
            throw new ArgumentException("Supply explicit benchmarkProject, workerRepositoryName, workerImageDigest and verified benchmarkZone");

        const string region = ExamWebStack.DeploymentRegion;
        app.Node.SetContext($"availability-zones:account={project}:region={region}", new[] { zone });
        var stack = new Stack(app, "ForeignLanguageLearnerAudioBenchmark", new StackProps
        {
            Env = new Amazon.CDK.Environment { Account = project, Region = region },
            Synthesizer = new BootstraplessSynthesizer(),
            Description = "Disposable private Polish audio measurements; no API or ECS service. Export evidence before cleanup.",
        });
        stack.TemplateOptions.Metadata = new Dictionary<string, object>
        {
            ["AWSToolsMetrics"] = new Dictionary<string, object> { ["AWSAgentToolkit"] = "aws-cloudformation@3" },
        };
        Tags.Of(stack).Add("Purpose", "fll-audio-benchmark");
        var bucket = new Bucket(stack, "Evidence", new BucketProps
        {
            Encryption = BucketEncryption.S3_MANAGED, BlockPublicAccess = BlockPublicAccess.BLOCK_ALL, EnforceSSL = true, Versioned = true,
            RemovalPolicy = RemovalPolicy.DESTROY, LifecycleRules = [new Amazon.CDK.AWS.S3.LifecycleRule
            {
                Expiration = Duration.Days(1), NoncurrentVersionExpiration = Duration.Days(1),
            }],
        });
        var vpc = new Vpc(stack, "Network", new VpcProps
        {
            AvailabilityZones = [zone], NatGateways = 0, SubnetConfiguration = [new SubnetConfiguration { Name = "Task", SubnetType = SubnetType.PUBLIC }],
            GatewayEndpoints = new Dictionary<string, IGatewayVpcEndpointOptions>
            {
                ["S3"] = new GatewayVpcEndpointOptions { Service = GatewayVpcEndpointAwsService.S3 },
            },
        });
        var group = new SecurityGroup(stack, "TaskNetwork", new SecurityGroupProps { Vpc = vpc, AllowAllOutbound = false });
        group.AddEgressRule(Peer.AnyIpv4(), Port.Tcp(443));
        group.AddEgressRule(Peer.Ipv4(vpc.VpcCidrBlock), Port.Udp(53));
        group.AddEgressRule(Peer.Ipv4(vpc.VpcCidrBlock), Port.Tcp(53));
        var cluster = new EcsCluster(stack, "Cluster", new ClusterProps { Vpc = vpc });
        var role = TaskRole("MeasurementRole");
        bucket.GrantRead(role, "input/*");
        bucket.GrantPut(role, "results/*");
        var execution = TaskRole("ExecutionRole");
        var task = new FargateTaskDefinition(stack, "Task", new FargateTaskDefinitionProps
        {
            Cpu = 2048, MemoryLimitMiB = 8192, TaskRole = role, ExecutionRole = execution,
            RuntimePlatform = new RuntimePlatform { CpuArchitecture = CpuArchitecture.X86_64, OperatingSystemFamily = OperatingSystemFamily.LINUX },
        });
        var log = new LogGroup(stack, "Logs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK, RemovalPolicy = RemovalPolicy.DESTROY });
        task.AddContainer("Measurement", new ContainerDefinitionOptions
        {
            Image = ContainerImage.FromEcrRepository(Repository.FromRepositoryName(stack, "Image", repository), digest),
            Command = ["benchmark-aws"],
            Environment = new Dictionary<string, string>
            {
                ["BENCHMARK_BUCKET"] = bucket.BucketName, ["OPERATOR_ALIGNMENT_PILOT"] = "pl-300-v1", ["OMP_NUM_THREADS"] = "2", ["MKL_NUM_THREADS"] = "2",
            },
            Logging = LogDrivers.AwsLogs(new AwsLogDriverProps { LogGroup = log, StreamPrefix = "safe-measurement" }),
        });
        (string Name, string Value)[] outputs =
        [
            ("Bucket", bucket.BucketName), ("Cluster", cluster.ClusterArn), ("TaskDefinition", task.TaskDefinitionArn),
            ("Subnet", vpc.PublicSubnets[0].SubnetId), ("SecurityGroup", group.SecurityGroupId), ("ImageDigest", digest),
        ];
        foreach (var (name, value) in outputs)
            new CfnOutput(stack, $"{name}Output", new CfnOutputProps { Value = value }).OverrideLogicalId(name);
        foreach (var resource in stack.Node.FindAll().OfType<CfnResource>())
            resource.AddMetadata("com.aws.cloudformation.Context", new Dictionary<string, string>
            {
                ["why"] = "Disposable private benchmark infrastructure; export evidence before deleting the stack.",
                ["must"] = "Use eu-north-1, no public API or service, and retain project/application resources outside this stack.",
            });

        string Context(string name) => app.Node.TryGetContext(name) as string ?? "";
        Role TaskRole(string id) => new(stack, id, new RoleProps
        {
            AssumedBy = new ServicePrincipal("ecs-tasks.amazonaws.com", new ServicePrincipalOpts
            {
                Conditions = new Dictionary<string, object>
                {
                    ["StringEquals"] = new Dictionary<string, string> { ["aws:SourceAccount"] = project },
                    ["ArnLike"] = new Dictionary<string, string> { ["aws:SourceArn"] = $"arn:aws:ecs:{region}:{project}:*" },
                },
            }),
        });
    }
}
