using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.CloudWatch.Actions;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Events;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using Ec2 = Amazon.CDK.AWS.EC2;
using Ecr = Amazon.CDK.AWS.ECR;
using Ecs = Amazon.CDK.AWS.ECS;
using Sfn = Amazon.CDK.AWS.StepFunctions;
using SfnTasks = Amazon.CDK.AWS.StepFunctions.Tasks;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;
using LambdaTarget = Amazon.CDK.AWS.Events.Targets.LambdaFunction;

namespace ForeignLanguageLearner.Infrastructure;

// The alignment builders below are deliberately plain classes, not Constructs: every resource is created directly in the stack scope
// with the construct ID it had before the stack was split. A Construct would add a path segment and change every CloudFormation
// logical ID, which would make CloudFormation replace the retained table, bucket and VPC on the next deploy.

/// <summary>Authentication mode of an alignment deployment: public test, paid accounts or the single operator.</summary>
internal sealed record AlignmentMode(CloudFoundationStack? Paid, OperatorStack? Operator)
{
    public string BackendTag => Operator is not null ? "alignment-operator-v1" : Paid is not null ? "alignment-account-v2" : "alignment-v1";
    public bool IsOperator => Operator is not null;
    public bool IsPaid => Paid is not null;
    public bool IsPublic => Paid is null && Operator is null;
    public string AcceptNewJobs => Paid?.Common["ACCEPT_ALIGNMENTS"] ?? (Operator is null ? "true" : "false");
    public IReadOnlyDictionary<string, string> Common => Paid?.Common ?? Operator?.Common ?? new Dictionary<string, string>();
    public Amazon.CDK.AWS.SNS.ITopic? AlarmTopic => Operator?.Alarms;
}

internal static class AlignmentPolicy
{
    public static PolicyStatement Statement(string[] actions, string[] resources, IDictionary<string, object>? conditions = null) =>
        new(new PolicyStatementProps { Actions = actions, Resources = resources, Conditions = conditions });

    public static Dictionary<string, object> TaggedWith(string backendTag) =>
        new() { ["StringEquals"] = new Dictionary<string, object> { ["aws:ResourceTag/Backend"] = backendTag } };
}

/// <summary>Versioned temporary bucket and the single-table job store.</summary>
internal sealed class AlignmentStorage
{
    public Bucket Bucket { get; }
    public Table Table { get; }

    public AlignmentStorage(Stack scope)
    {
        Bucket = new Bucket(scope, "TemporaryBucket", new BucketProps
        {
            BlockPublicAccess = BlockPublicAccess.BLOCK_ALL, ObjectOwnership = ObjectOwnership.BUCKET_OWNER_ENFORCED,
            Encryption = BucketEncryption.S3_MANAGED, EnforceSSL = true, Versioned = true, RemovalPolicy = RemovalPolicy.RETAIN,
            LifecycleRules =
            [
                new LifecycleRule
                {
                    Id = "OrphanFallback", Enabled = true, Expiration = Duration.Days(3), NoncurrentVersionExpiration = Duration.Days(3),
                    AbortIncompleteMultipartUploadAfter = Duration.Days(3),
                },
                new LifecycleRule { Id = "ExpiredDeleteMarkers", Enabled = true, ExpiredObjectDeleteMarker = true },
            ],
        });
        Table = new Table(scope, "JobsTable", new TableProps
        {
            PartitionKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = "pk", Type = AttributeType.STRING },
            SortKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = "sk", Type = AttributeType.STRING },
            BillingMode = BillingMode.PAY_PER_REQUEST, TimeToLiveAttribute = "delete_after", RemovalPolicy = RemovalPolicy.RETAIN,
            PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = true },
        });
    }

    public void GrantReadWrite(IGrantable principal)
    {
        Bucket.GrantReadWrite(principal);
        Table.GrantReadWriteData(principal);
    }
}

/// <summary>NAT-free public VPC, the ECS cluster and the egress-only worker security group.</summary>
internal sealed class AlignmentNetwork
{
    public Ec2.Vpc Vpc { get; }
    public Ecs.Cluster Cluster { get; }
    public Ec2.SecurityGroup SecurityGroup { get; }
    public string[] PublicSubnetIds => Vpc.SelectSubnets(new Ec2.SubnetSelection { SubnetType = Ec2.SubnetType.PUBLIC }).SubnetIds;

    public AlignmentNetwork(Stack scope, string[]? availabilityZones)
    {
        Vpc = new Ec2.Vpc(scope, "WorkerVpc", new Ec2.VpcProps
        {
            NatGateways = 0, MaxAzs = availabilityZones is null ? 2 : null, AvailabilityZones = availabilityZones,
            SubnetConfiguration = [new Ec2.SubnetConfiguration { Name = "Public", SubnetType = Ec2.SubnetType.PUBLIC }],
            GatewayEndpoints = new Dictionary<string, Ec2.IGatewayVpcEndpointOptions>
            {
                ["S3"] = new Ec2.GatewayVpcEndpointOptions { Service = Ec2.GatewayVpcEndpointAwsService.S3 },
            },
        });
        Cluster = new Ecs.Cluster(scope, "WorkerCluster", new Ecs.ClusterProps { Vpc = Vpc });
        SecurityGroup = new Ec2.SecurityGroup(scope, "WorkerSecurityGroup", new Ec2.SecurityGroupProps
        {
            Vpc = Vpc, AllowAllOutbound = false, Description = "No inbound listeners; outbound DNS/HTTPS for AWS APIs and image pulls",
        });
        SecurityGroup.AddEgressRule(Ec2.Peer.AnyIpv4(), Ec2.Port.Tcp(443), "HTTPS to AWS public APIs");
        SecurityGroup.AddEgressRule(Ec2.Peer.Ipv4(Vpc.VpcCidrBlock), Ec2.Port.Udp(53), "VPC DNS UDP");
        SecurityGroup.AddEgressRule(Ec2.Peer.Ipv4(Vpc.VpcCidrBlock), Ec2.Port.Tcp(53), "VPC DNS TCP");
    }
}

internal sealed record AlignmentWorkerTaskProps
{
    public required AlignmentStorage Storage { get; init; }
    public required AlignmentMode Mode { get; init; }
    public required string RepositoryName { get; init; }
    public required string ImageDigest { get; init; }
}

/// <summary>Fargate task definition of the one-shot worker with its roles, log group and pinned image.</summary>
internal sealed class AlignmentWorkerTask
{
    private readonly AlignmentWorkerTaskProps props;
    private readonly LogGroup logGroup;
    private Ecs.ContainerDefinition? container;

    public Role ExecutionRole { get; }
    public Role TaskRole { get; }
    public Ecs.FargateTaskDefinition TaskDefinition { get; }
    public Ecr.IRepository Repository { get; }
    public Ecs.ContainerDefinition Container => container ?? throw new InvalidOperationException("Add the worker container first");

    public AlignmentWorkerTask(Stack scope, AlignmentWorkerTaskProps props)
    {
        this.props = props;
        ExecutionRole = new Role(scope, "WorkerExecutionRole", new RoleProps { AssumedBy = new ServicePrincipal("ecs-tasks.amazonaws.com") });
        ExecutionRole.AddManagedPolicy(ManagedPolicy.FromAwsManagedPolicyName("service-role/AmazonECSTaskExecutionRolePolicy"));
        TaskRole = new Role(scope, "WorkerTaskRole", new RoleProps { AssumedBy = new ServicePrincipal("ecs-tasks.amazonaws.com") });
        props.Storage.GrantReadWrite(TaskRole);
        logGroup = new LogGroup(scope, "WorkerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK, RemovalPolicy = RemovalPolicy.DESTROY });
        TaskDefinition = new Ecs.FargateTaskDefinition(scope, "WorkerTask", new Ecs.FargateTaskDefinitionProps
        {
            Cpu = 2048, MemoryLimitMiB = 8192, ExecutionRole = ExecutionRole, TaskRole = TaskRole,
            RuntimePlatform = new Ecs.RuntimePlatform { CpuArchitecture = Ecs.CpuArchitecture.X86_64, OperatingSystemFamily = Ecs.OperatingSystemFamily.LINUX },
        });
        Amazon.CDK.Tags.Of(TaskDefinition).Add("Backend", props.Mode.BackendTag);
        Repository = Ecr.Repository.FromRepositoryName(scope, "WorkerRepository", props.RepositoryName);
    }

    /// <summary>Adds the worker container. Separate from the constructor so the operator book worker can share the imported
    /// repository before the container is bound to it, as in the original stack.</summary>
    public void AddContainer()
    {
        if (container is not null) throw new InvalidOperationException("The worker container already exists");
        var variables = new Dictionary<string, string>
        {
            ["ALIGNMENT_TABLE"] = props.Storage.Table.TableName, ["ALIGNMENT_BUCKET"] = props.Storage.Bucket.BucketName,
        };
        if (props.Mode.IsOperator) variables["OPERATOR_ALIGNMENT_PILOT"] = "pl-300-v1";
        variables["MODEL_DIR"] = "/opt/models";
        variables["WORKER_IMAGE_DIGEST"] = props.ImageDigest;
        container = TaskDefinition.AddContainer("Worker", new Ecs.ContainerDefinitionOptions
        {
            Image = Ecs.ContainerImage.FromEcrRepository(Repository, props.ImageDigest), Environment = variables,
            Logging = Ecs.LogDrivers.AwsLogs(new Ecs.AwsLogDriverProps { LogGroup = logGroup, StreamPrefix = "safe-worker-events" }),
            StopTimeout = Duration.Seconds(120),
        });
    }
}

/// <summary>Creates the alignment Lambda functions with the shared package and environment.</summary>
internal sealed class AlignmentLambdaFactory(Stack scope, Code code, AlignmentMode mode, AlignmentStorage storage, AlignmentNetwork network)
{
    private readonly Dictionary<string, string> environment = Environment(mode, storage, network);

    public Function Create(string name, string logs, string handler, int seconds, string stateMachineArn) => new(scope, name, new FunctionProps
    {
        Code = code, Runtime = Runtime.PROVIDED_AL2023, Handler = handler, Timeout = Duration.Seconds(seconds), MemorySize = 512,
        LogGroup = new LogGroup(scope, logs, new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
        Environment = new Dictionary<string, string>(environment) { ["STATE_MACHINE_ARN"] = stateMachineArn },
    });

    private static Dictionary<string, string> Environment(AlignmentMode mode, AlignmentStorage storage, AlignmentNetwork network)
    {
        var environment = new Dictionary<string, string>(mode.Common)
        {
            ["ALIGNMENT_TABLE"] = storage.Table.TableName, ["ALIGNMENT_BUCKET"] = storage.Bucket.BucketName,
            ["ECS_CLUSTER_ARN"] = network.Cluster.ClusterArn, ["BACKEND_TAG"] = mode.BackendTag, ["ACCEPT_NEW_JOBS"] = mode.AcceptNewJobs,
        };
        if (mode.IsPaid) environment["PAID_ALIGNMENT"] = "true";
        if (mode.IsOperator) environment["OPERATOR_ALIGNMENT_PILOT"] = "pl-300-v1";
        return environment;
    }
}

/// <summary>The workflow's finalizer Lambda; it exists before the state machine because the workflow invokes it.</summary>
internal sealed class AlignmentFinalizer
{
    public Function Function { get; }

    public AlignmentFinalizer(AlignmentLambdaFactory lambdas, AlignmentStorage storage)
    {
        Function = lambdas.Create("Finalizer", "FinalizerLogs", "Finalize", 30, "PENDING");
        storage.GrantReadWrite(Function);
    }
}

internal sealed record AlignmentWorkflowProps
{
    public required AlignmentNetwork Network { get; init; }
    public required AlignmentWorkerTask Worker { get; init; }
    public required IFunction Finalizer { get; init; }
    public required AlignmentMode Mode { get; init; }
    public required string ImageDigest { get; init; }
}

/// <summary>Step Functions workflow that runs the worker once and always finalizes, with its states, catches, role policies and
/// the published version pinned to the worker image.</summary>
internal sealed class AlignmentWorkflow
{
    public Sfn.StateMachine StateMachine { get; }
    public Sfn.CfnStateMachineVersion Version { get; }
    public string VersionArn => Version.AttrArn;

    public AlignmentWorkflow(Stack scope, AlignmentWorkflowProps props)
    {
        var (network, worker, finalizer, backendTag) = (props.Network, props.Worker, props.Finalizer, props.Mode.BackendTag);
        var prepare = new Sfn.Pass(scope, "CanonicalWorkerInput", new Sfn.PassProps
        {
            Parameters = new Dictionary<string, object> { ["job_id.$"] = "$.job_id", ["input_json.$"] = "States.JsonToString($)" },
        });
        var run = new Sfn.CustomState(scope, "RunWorkerOnce", new Sfn.CustomStateProps
        {
            StateJson = new Dictionary<string, object>
            {
                ["Type"] = "Task", ["Resource"] = "arn:aws:states:::ecs:runTask.sync",
                ["Parameters"] = new Dictionary<string, object>
                {
                    ["Cluster"] = network.Cluster.ClusterArn, ["TaskDefinition"] = worker.TaskDefinition.TaskDefinitionArn,
                    ["LaunchType"] = "FARGATE", ["PlatformVersion"] = "LATEST",
                    ["NetworkConfiguration"] = new Dictionary<string, object>
                    {
                        ["AwsvpcConfiguration"] = new Dictionary<string, object>
                        {
                            ["Subnets"] = network.PublicSubnetIds, ["SecurityGroups"] = new[] { network.SecurityGroup.SecurityGroupId },
                            ["AssignPublicIp"] = "ENABLED",
                        },
                    },
                    ["Overrides"] = new Dictionary<string, object>
                    {
                        ["ContainerOverrides"] = new[]
                        {
                            new Dictionary<string, object>
                            {
                                ["Name"] = worker.Container.ContainerName,
                                ["Environment"] = new[] { new Dictionary<string, object> { ["Name"] = "ALIGNMENT_INPUT", ["Value.$"] = "$.input_json" } },
                            },
                        },
                    },
                    ["PropagateTags"] = "TASK_DEFINITION",
                    ["Tags"] = new[]
                    {
                        new Dictionary<string, object> { ["Key"] = "Backend", ["Value"] = backendTag },
                        new Dictionary<string, object> { ["Key"] = "JobId", ["Value.$"] = "$.job_id" },
                    },
                },
                ["ResultPath"] = "$.task", ["TimeoutSeconds"] = 13500, ["HeartbeatSeconds"] = 600,
            },
        });
        var success = new SfnTasks.LambdaInvoke(scope, "Finalize", new SfnTasks.LambdaInvokeProps
        {
            LambdaFunction = finalizer, PayloadResponseOnly = true,
            Payload = Sfn.TaskInput.FromObject(new Dictionary<string, object> { ["job_id.$"] = "$.job_id", ["task.$"] = "$.task" }),
        });
        var failure = Failure("RemoveUnsafeFailureCause", "TaskFailure");
        var timeout = Failure("RemoveUnsafeTimeoutCause", "States.Timeout");
        failure.Next(FinalizeFailure("FinalizeFailure"));
        timeout.Next(FinalizeFailure("FinalizeTimeout"));
        run.AddCatch(timeout, new Sfn.CatchProps { Errors = ["States.Timeout"], ResultPath = Sfn.JsonPath.DISCARD });
        run.AddCatch(failure, new Sfn.CatchProps { Errors = ["States.ALL"], ResultPath = Sfn.JsonPath.DISCARD });
        StateMachine = new Sfn.StateMachine(scope, "StateMachine", new Sfn.StateMachineProps
        {
            DefinitionBody = Sfn.DefinitionBody.FromChainable(prepare.Next(run).Next(success)),
            Timeout = Duration.Hours(4), TracingEnabled = true,
            Logs = new Sfn.LogOptions
            {
                Destination = new LogGroup(scope, "WorkflowLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK, RemovalPolicy = RemovalPolicy.DESTROY }),
                Level = Sfn.LogLevel.ERROR, IncludeExecutionData = false,
            },
        });
        Amazon.CDK.Tags.Of(StateMachine).Add("Backend", backendTag);
        StateMachine.AddToRolePolicy(AlignmentPolicy.Statement(["ecs:RunTask"], [worker.TaskDefinition.TaskDefinitionArn]));
        StateMachine.AddToRolePolicy(AlignmentPolicy.Statement(["ecs:StopTask", "ecs:DescribeTasks"], ["*"], AlignmentPolicy.TaggedWith(backendTag)));
        StateMachine.AddToRolePolicy(AlignmentPolicy.Statement(["iam:PassRole"], [worker.TaskRole.RoleArn, worker.ExecutionRole.RoleArn]));
        StateMachine.AddToRolePolicy(AlignmentPolicy.Statement(["events:PutTargets", "events:PutRule", "events:DescribeRule"],
            [$"arn:{scope.Partition}:events:{scope.Region}:{scope.Account}:rule/StepFunctionsGetEventsForECSTaskRule"]));
        Version = new Sfn.CfnStateMachineVersion(scope, "StateMachineVersion", new Sfn.CfnStateMachineVersionProps
        {
            StateMachineArn = StateMachine.StateMachineArn, Description = $"Worker image {props.ImageDigest}",
        });

        Sfn.Pass Failure(string passId, string safeError) => new(scope, passId, new Sfn.PassProps
        {
            Parameters = new Dictionary<string, object> { ["job_id.$"] = "$.job_id", ["safe_failure"] = safeError },
        });

        SfnTasks.LambdaInvoke FinalizeFailure(string id) =>
            new(scope, id, new SfnTasks.LambdaInvokeProps { LambdaFunction = finalizer, PayloadResponseOnly = true });
    }

    public string ExecutionArns(Stack scope) =>
        $"arn:{scope.Partition}:states:{scope.Region}:{scope.Account}:execution:{StateMachine.StateMachineName}:*";
}

internal sealed record AlignmentFunctionsProps
{
    public required AlignmentLambdaFactory Lambdas { get; init; }
    public required AlignmentStorage Storage { get; init; }
    public required AlignmentNetwork Network { get; init; }
    public required AlignmentWorkflow Workflow { get; init; }
    public required IFunction Finalizer { get; init; }
    public required AlignmentMode Mode { get; init; }
}

/// <summary>The API and reconciler Lambdas with their permissions, the reconcile schedule and the paid-account grants.</summary>
internal sealed class AlignmentFunctions
{
    public Function Api { get; }
    public IFunction Finalizer { get; }
    public Function Reconciler { get; }

    public AlignmentFunctions(Stack scope, AlignmentFunctionsProps props)
    {
        var (storage, workflow, mode) = (props.Storage, props.Workflow, props.Mode);
        var tagged = AlignmentPolicy.TaggedWith(mode.BackendTag);
        Finalizer = props.Finalizer;

        Api = props.Lambdas.Create("ApiHandler", "ApiLogs", "Api", 28, workflow.VersionArn);
        if (mode.Paid is { } paid) Api.AddToRolePolicy(AlignmentPolicy.Statement(["cognito-idp:AdminGetUser"], [paid.Pool.UserPoolArn]));
        mode.Operator?.Table.GrantReadWriteData(Api);
        storage.GrantReadWrite(Api);
        Api.AddToRolePolicy(AlignmentPolicy.Statement(["states:StartExecution"], [workflow.VersionArn]));
        workflow.StateMachine.GrantRead(Api);
        Api.AddToRolePolicy(AlignmentPolicy.Statement(["states:StopExecution"], [workflow.ExecutionArns(scope)]));
        Api.AddToRolePolicy(AlignmentPolicy.Statement(["ecs:StopTask"], ["*"], tagged));

        Reconciler = props.Lambdas.Create("Reconciler", "ReconcilerLogs", "Reconcile", 120, workflow.VersionArn);
        storage.GrantReadWrite(Reconciler);
        Reconciler.AddToRolePolicy(AlignmentPolicy.Statement(["states:StartExecution"], [workflow.VersionArn]));
        Reconciler.AddToRolePolicy(AlignmentPolicy.Statement(["states:StopExecution", "ecs:StopTask", "ecs:ListTasks", "ecs:ListTagsForResource"], ["*"]));
        Reconciler.AddToRolePolicy(AlignmentPolicy.Statement(["states:DescribeExecution"], [workflow.ExecutionArns(scope)]));
        Reconciler.AddToRolePolicy(AlignmentPolicy.Statement(["ecs:DescribeTasks"],
            [$"arn:{scope.Partition}:ecs:{scope.Region}:{scope.Account}:task/{props.Network.Cluster.ClusterName}/*"]));
        new Rule(scope, "ReconcileSchedule", new RuleProps { Schedule = Schedule.Rate(Duration.Minutes(5)), Targets = [new LambdaTarget(Reconciler)] });

        if (mode.Paid is { } account)
            foreach (var target in All)
            {
                account.Accounts.GrantReadData(target);
                account.Subscriptions.GrantReadData(target);
                account.Usage.GrantReadWriteData(target);
            }
    }

    public IEnumerable<IFunction> All => [Api, Finalizer, Reconciler];
}

/// <summary>HTTP routes of the alignment API: a dedicated throttled API for the public test, JWT-protected <c>/v2</c> routes on
/// the paid account API, and none in operator mode.</summary>
internal sealed class AlignmentHttpRoutes
{
    private static readonly (HttpMethod Method, string Path)[] Routes =
    [
        (HttpMethod.POST, "/v1/alignments"), (HttpMethod.GET, "/v1/alignments/{id}"), (HttpMethod.GET, "/v1/alignments/{id}/upload"),
        (HttpMethod.POST, "/v1/alignments/{id}/upload-urls"), (HttpMethod.POST, "/v1/alignments/{id}/complete-upload"),
        (HttpMethod.POST, "/v1/alignments/{id}/start"), (HttpMethod.GET, "/v1/alignments/{id}/result"),
        (HttpMethod.GET, "/v1/alignments/{id}/diagnostics"), (HttpMethod.POST, "/v1/alignments/{id}/cancel"),
    ];

    public HttpApi Api { get; }

    public AlignmentHttpRoutes(Stack scope, IFunction handler, AlignmentMode mode)
    {
        Api = mode.Operator?.Api ?? mode.Paid?.Api ?? new HttpApi(scope, "HttpApi", new HttpApiProps { CreateDefaultStage = true });
        if (mode.IsPublic && Api.DefaultStage?.Node.DefaultChild is CfnStage stage)
            stage.DefaultRouteSettings = new CfnStage.RouteSettingsProperty { ThrottlingBurstLimit = 20, ThrottlingRateLimit = 10 };
        var integration = new HttpLambdaIntegration("ApiIntegration", handler);
        if (mode.IsOperator) return;
        foreach (var (method, path) in Routes)
        {
            if (mode.Paid is not { } paid) Api.AddRoutes(new AddRoutesOptions { Path = path, Methods = [method], Integration = integration });
            else new HttpRoute(scope, $"{method}{path}", new HttpRouteProps
            {
                HttpApi = Api, RouteKey = HttpRouteKey.With(path.Replace("/v1/", "/v2/", StringComparison.Ordinal), method),
                Authorizer = paid.Authorizer, AuthorizationScopes = [CloudFoundationStack.ScopeName], Integration = integration,
            });
        }
    }
}

/// <summary>Error alarms for the three Lambdas and, for the operator, workflow failure and timeout alarms.</summary>
internal sealed class AlignmentMonitoring
{
    public AlignmentMonitoring(Stack scope, AlignmentFunctions functions, AlignmentWorkflow workflow, AlignmentMode mode)
    {
        foreach (var (name, target) in new[] { ("Api", functions.Api), ("Finalizer", functions.Finalizer), ("Reconciler", (IFunction)functions.Reconciler) })
        {
            var alarm = new Alarm(scope, $"{name}Errors", new AlarmProps
            {
                Metric = target.MetricErrors(new MetricOptions { Period = Duration.Minutes(5) }), Threshold = 1, EvaluationPeriods = 1,
            });
            if (mode.AlarmTopic is { } topic) alarm.AddAlarmAction(new SnsAction(topic));
        }
        if (mode.AlarmTopic is { } alarms)
        {
            CloudResources.Alarm(scope, "WorkflowFailures", workflow.StateMachine.MetricFailed(), alarms);
            CloudResources.Alarm(scope, "WorkflowTimeouts", workflow.StateMachine.MetricTimedOut(), alarms);
        }
    }
}
