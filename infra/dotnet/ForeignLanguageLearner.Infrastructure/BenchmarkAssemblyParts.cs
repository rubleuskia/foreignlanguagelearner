using Amazon.CDK;
using Amazon.CDK.AWS.EC2;
using Amazon.CDK.AWS.ECR;
using Amazon.CDK.AWS.ECS;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using EcsCluster = Amazon.CDK.AWS.ECS.Cluster;

namespace ForeignLanguageLearner.Infrastructure;

// Plain builders creating resources in the benchmark stack scope with their original construct IDs.

internal static class BenchmarkEvidence
{
    /// <summary>Versioned private bucket whose inputs and results expire after a day.</summary>
    public static Bucket Bucket(Stack stack) => new(stack, "Evidence", new BucketProps
    {
        Encryption = BucketEncryption.S3_MANAGED, BlockPublicAccess = BlockPublicAccess.BLOCK_ALL, EnforceSSL = true, Versioned = true,
        RemovalPolicy = RemovalPolicy.DESTROY, LifecycleRules = [new Amazon.CDK.AWS.S3.LifecycleRule
        {
            Expiration = Duration.Days(1), NoncurrentVersionExpiration = Duration.Days(1),
        }],
    });
}

/// <summary>Single public subnet with an S3 gateway endpoint, egress-only security group and the ECS cluster.</summary>
internal sealed class BenchmarkNetwork
{
    public Vpc Vpc { get; }
    public SecurityGroup SecurityGroup { get; }
    public EcsCluster Cluster { get; }

    public BenchmarkNetwork(Stack stack, string zone)
    {
        Vpc = new Vpc(stack, "Network", new VpcProps
        {
            AvailabilityZones = [zone], NatGateways = 0, SubnetConfiguration = [new SubnetConfiguration { Name = "Task", SubnetType = SubnetType.PUBLIC }],
            GatewayEndpoints = new Dictionary<string, IGatewayVpcEndpointOptions>
            {
                ["S3"] = new GatewayVpcEndpointOptions { Service = GatewayVpcEndpointAwsService.S3 },
            },
        });
        SecurityGroup = new SecurityGroup(stack, "TaskNetwork", new SecurityGroupProps { Vpc = Vpc, AllowAllOutbound = false });
        SecurityGroup.AddEgressRule(Peer.AnyIpv4(), Port.Tcp(443));
        SecurityGroup.AddEgressRule(Peer.Ipv4(Vpc.VpcCidrBlock), Port.Udp(53));
        SecurityGroup.AddEgressRule(Peer.Ipv4(Vpc.VpcCidrBlock), Port.Tcp(53));
        Cluster = new EcsCluster(stack, "Cluster", new ClusterProps { Vpc = Vpc });
    }
}

/// <summary>The measurement task definition with project-scoped task and execution roles, evidence access, logs and the pinned image.</summary>
internal sealed class BenchmarkMeasurementTask
{
    public FargateTaskDefinition Definition { get; }

    public BenchmarkMeasurementTask(Stack stack, BenchmarkOptions options, Bucket evidence)
    {
        var role = TaskRole("MeasurementRole");
        evidence.GrantRead(role, "input/*");
        evidence.GrantPut(role, "results/*");
        var execution = TaskRole("ExecutionRole");
        Definition = new FargateTaskDefinition(stack, "Task", new FargateTaskDefinitionProps
        {
            Cpu = 2048, MemoryLimitMiB = 8192, TaskRole = role, ExecutionRole = execution,
            RuntimePlatform = new RuntimePlatform { CpuArchitecture = CpuArchitecture.X86_64, OperatingSystemFamily = OperatingSystemFamily.LINUX },
        });
        var log = new LogGroup(stack, "Logs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK, RemovalPolicy = RemovalPolicy.DESTROY });
        Definition.AddContainer("Measurement", new ContainerDefinitionOptions
        {
            Image = ContainerImage.FromEcrRepository(Repository.FromRepositoryName(stack, "Image", options.Repository), options.Digest),
            Command = ["benchmark-aws"],
            Environment = new Dictionary<string, string>
            {
                ["BENCHMARK_BUCKET"] = evidence.BucketName, ["OPERATOR_ALIGNMENT_PILOT"] = "pl-300-v1", ["OMP_NUM_THREADS"] = "2", ["MKL_NUM_THREADS"] = "2",
            },
            Logging = LogDrivers.AwsLogs(new AwsLogDriverProps { LogGroup = log, StreamPrefix = "safe-measurement" }),
        });

        Role TaskRole(string id) => new(stack, id, new RoleProps
        {
            AssumedBy = new ServicePrincipal("ecs-tasks.amazonaws.com", new ServicePrincipalOpts
            {
                Conditions = new Dictionary<string, object>
                {
                    ["StringEquals"] = new Dictionary<string, string> { ["aws:SourceAccount"] = options.Project },
                    ["ArnLike"] = new Dictionary<string, string> { ["aws:SourceArn"] = $"arn:aws:ecs:{ExamWebStack.DeploymentRegion}:{options.Project}:*" },
                },
            }),
        });
    }
}
