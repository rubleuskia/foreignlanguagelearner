using System.Text.RegularExpressions;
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
using Constructs;
using Ec2 = Amazon.CDK.AWS.EC2;
using Ecr = Amazon.CDK.AWS.ECR;
using Ecs = Amazon.CDK.AWS.ECS;
using Sfn = Amazon.CDK.AWS.StepFunctions;
using SfnTasks = Amazon.CDK.AWS.StepFunctions.Tasks;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;
using LambdaTarget = Amazon.CDK.AWS.Events.Targets.LambdaFunction;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed class AlignmentStack : Stack
{
    public AlignmentStack(Construct scope, string id, StackProps props, Code alignmentCode, CloudFoundationStack? paid = null,
        OperatorStack? operatorStack = null, string[]? availabilityZones = null, Code? bookCode = null) : base(scope, id, props)
    {
        if (props.Env?.Region != ExamWebStack.DeploymentRegion) throw new ArgumentException("Alignment requires eu-north-1");
        var repositoryName = Node.TryGetContext("workerRepositoryName") as string;
        var digest = Node.TryGetContext("workerImageDigest") as string;
        if (string.IsNullOrWhiteSpace(repositoryName) || digest is null || !Regex.IsMatch(digest, @"\Asha256:[0-9a-f]{64}\z"))
            throw new ArgumentException("Supply workerRepositoryName and a SHA-256 workerImageDigest");
        if (paid is not null && operatorStack is not null) throw new ArgumentException("Select one alignment authentication mode");
        var backendTag = operatorStack is not null ? "alignment-operator-v1" : paid is not null ? "alignment-account-v2" : "alignment-v1";

        var bucket = new Bucket(this, "TemporaryBucket", new BucketProps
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
        var table = new Table(this, "JobsTable", new TableProps
        {
            PartitionKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = "pk", Type = AttributeType.STRING },
            SortKey = new Amazon.CDK.AWS.DynamoDB.Attribute { Name = "sk", Type = AttributeType.STRING },
            BillingMode = BillingMode.PAY_PER_REQUEST, TimeToLiveAttribute = "delete_after", RemovalPolicy = RemovalPolicy.RETAIN,
            PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = true },
        });
        var vpc = new Ec2.Vpc(this, "WorkerVpc", new Ec2.VpcProps
        {
            NatGateways = 0, MaxAzs = availabilityZones is null ? 2 : null, AvailabilityZones = availabilityZones,
            SubnetConfiguration = [new Ec2.SubnetConfiguration { Name = "Public", SubnetType = Ec2.SubnetType.PUBLIC }],
            GatewayEndpoints = new Dictionary<string, Ec2.IGatewayVpcEndpointOptions>
            {
                ["S3"] = new Ec2.GatewayVpcEndpointOptions { Service = Ec2.GatewayVpcEndpointAwsService.S3 },
            },
        });
        var cluster = new Ecs.Cluster(this, "WorkerCluster", new Ecs.ClusterProps { Vpc = vpc });
        var securityGroup = new Ec2.SecurityGroup(this, "WorkerSecurityGroup", new Ec2.SecurityGroupProps
        {
            Vpc = vpc, AllowAllOutbound = false, Description = "No inbound listeners; outbound DNS/HTTPS for AWS APIs and image pulls",
        });
        securityGroup.AddEgressRule(Ec2.Peer.AnyIpv4(), Ec2.Port.Tcp(443), "HTTPS to AWS public APIs");
        securityGroup.AddEgressRule(Ec2.Peer.Ipv4(vpc.VpcCidrBlock), Ec2.Port.Udp(53), "VPC DNS UDP");
        securityGroup.AddEgressRule(Ec2.Peer.Ipv4(vpc.VpcCidrBlock), Ec2.Port.Tcp(53), "VPC DNS TCP");
        var executionRole = new Role(this, "WorkerExecutionRole", new RoleProps { AssumedBy = new ServicePrincipal("ecs-tasks.amazonaws.com") });
        executionRole.AddManagedPolicy(ManagedPolicy.FromAwsManagedPolicyName("service-role/AmazonECSTaskExecutionRolePolicy"));
        var taskRole = new Role(this, "WorkerTaskRole", new RoleProps { AssumedBy = new ServicePrincipal("ecs-tasks.amazonaws.com") });
        bucket.GrantReadWrite(taskRole);
        table.GrantReadWriteData(taskRole);
        var logGroup = new LogGroup(this, "WorkerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK, RemovalPolicy = RemovalPolicy.DESTROY });
        var task = new Ecs.FargateTaskDefinition(this, "WorkerTask", new Ecs.FargateTaskDefinitionProps
        {
            Cpu = 2048, MemoryLimitMiB = 8192, ExecutionRole = executionRole, TaskRole = taskRole,
            RuntimePlatform = new Ecs.RuntimePlatform { CpuArchitecture = Ecs.CpuArchitecture.X86_64, OperatingSystemFamily = Ecs.OperatingSystemFamily.LINUX },
        });
        Amazon.CDK.Tags.Of(task).Add("Backend", backendTag);
        var repository = Ecr.Repository.FromRepositoryName(this, "WorkerRepository", repositoryName);
        if (operatorStack is not null)
            new BookAlignment(this, "Books", operatorStack, bookCode ?? throw new ArgumentException("Supply the book Lambda package"), cluster, securityGroup, repository, digest);
        var workerVariables = new Dictionary<string, string>
        {
            ["ALIGNMENT_TABLE"] = table.TableName, ["ALIGNMENT_BUCKET"] = bucket.BucketName,
        };
        if (operatorStack is not null) workerVariables["OPERATOR_ALIGNMENT_PILOT"] = "pl-300-v1";
        workerVariables["MODEL_DIR"] = "/opt/models";
        workerVariables["WORKER_IMAGE_DIGEST"] = digest;
        var container = task.AddContainer("Worker", new Ecs.ContainerDefinitionOptions
        {
            Image = Ecs.ContainerImage.FromEcrRepository(repository, digest), Environment = workerVariables,
            Logging = Ecs.LogDrivers.AwsLogs(new Ecs.AwsLogDriverProps { LogGroup = logGroup, StreamPrefix = "safe-worker-events" }),
            StopTimeout = Duration.Seconds(120),
        });
        // In operator mode the one-shot workflow shares its cluster with the scale-to-zero book worker. It stays closed to new jobs, so no
        // second route can start a parallel Fargate task beside the single book worker.
        var environment = new Dictionary<string, string>(paid?.Common ?? operatorStack?.Common ?? new Dictionary<string, string>())
        {
            ["ALIGNMENT_TABLE"] = table.TableName, ["ALIGNMENT_BUCKET"] = bucket.BucketName, ["ECS_CLUSTER_ARN"] = cluster.ClusterArn,
            ["BACKEND_TAG"] = backendTag, ["ACCEPT_NEW_JOBS"] = paid?.Common["ACCEPT_ALIGNMENTS"] ?? (operatorStack is null ? "true" : "false"),
        };
        if (paid is not null) environment["PAID_ALIGNMENT"] = "true";
        if (operatorStack is not null) environment["OPERATOR_ALIGNMENT_PILOT"] = "pl-300-v1";
        var finalizer = Lambda("Finalizer", "FinalizerLogs", "Finalize", 30, "PENDING");
        bucket.GrantReadWrite(finalizer);
        table.GrantReadWriteData(finalizer);

        var prepare = new Sfn.Pass(this, "CanonicalWorkerInput", new Sfn.PassProps
        {
            Parameters = new Dictionary<string, object> { ["job_id.$"] = "$.job_id", ["input_json.$"] = "States.JsonToString($)" },
        });
        var subnets = vpc.SelectSubnets(new Ec2.SubnetSelection { SubnetType = Ec2.SubnetType.PUBLIC }).SubnetIds;
        var worker = new Sfn.CustomState(this, "RunWorkerOnce", new Sfn.CustomStateProps
        {
            StateJson = new Dictionary<string, object>
            {
                ["Type"] = "Task", ["Resource"] = "arn:aws:states:::ecs:runTask.sync",
                ["Parameters"] = new Dictionary<string, object>
                {
                    ["Cluster"] = cluster.ClusterArn, ["TaskDefinition"] = task.TaskDefinitionArn, ["LaunchType"] = "FARGATE", ["PlatformVersion"] = "LATEST",
                    ["NetworkConfiguration"] = new Dictionary<string, object>
                    {
                        ["AwsvpcConfiguration"] = new Dictionary<string, object>
                        {
                            ["Subnets"] = subnets, ["SecurityGroups"] = new[] { securityGroup.SecurityGroupId }, ["AssignPublicIp"] = "ENABLED",
                        },
                    },
                    ["Overrides"] = new Dictionary<string, object>
                    {
                        ["ContainerOverrides"] = new[]
                        {
                            new Dictionary<string, object>
                            {
                                ["Name"] = container.ContainerName,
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
        var success = new SfnTasks.LambdaInvoke(this, "Finalize", new SfnTasks.LambdaInvokeProps
        {
            LambdaFunction = finalizer, PayloadResponseOnly = true,
            Payload = Sfn.TaskInput.FromObject(new Dictionary<string, object> { ["job_id.$"] = "$.job_id", ["task.$"] = "$.task" }),
        });
        var failure = Failure("RemoveUnsafeFailureCause", "TaskFailure");
        var timeout = Failure("RemoveUnsafeTimeoutCause", "States.Timeout");
        failure.Next(FinalizeFailure("FinalizeFailure"));
        timeout.Next(FinalizeFailure("FinalizeTimeout"));
        worker.AddCatch(timeout, new Sfn.CatchProps { Errors = ["States.Timeout"], ResultPath = Sfn.JsonPath.DISCARD });
        worker.AddCatch(failure, new Sfn.CatchProps { Errors = ["States.ALL"], ResultPath = Sfn.JsonPath.DISCARD });
        var stateMachine = new Sfn.StateMachine(this, "StateMachine", new Sfn.StateMachineProps
        {
            DefinitionBody = Sfn.DefinitionBody.FromChainable(prepare.Next(worker).Next(success)),
            Timeout = Duration.Hours(4), TracingEnabled = true,
            Logs = new Sfn.LogOptions
            {
                Destination = new LogGroup(this, "WorkflowLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK, RemovalPolicy = RemovalPolicy.DESTROY }),
                Level = Sfn.LogLevel.ERROR, IncludeExecutionData = false,
            },
        });
        Amazon.CDK.Tags.Of(stateMachine).Add("Backend", backendTag);
        var tagged = new Dictionary<string, object> { ["StringEquals"] = new Dictionary<string, object> { ["aws:ResourceTag/Backend"] = backendTag } };
        stateMachine.AddToRolePolicy(Policy(["ecs:RunTask"], [task.TaskDefinitionArn]));
        stateMachine.AddToRolePolicy(Policy(["ecs:StopTask", "ecs:DescribeTasks"], ["*"], tagged));
        stateMachine.AddToRolePolicy(Policy(["iam:PassRole"], [taskRole.RoleArn, executionRole.RoleArn]));
        stateMachine.AddToRolePolicy(Policy(["events:PutTargets", "events:PutRule", "events:DescribeRule"],
            [$"arn:{Partition}:events:{Region}:{Account}:rule/StepFunctionsGetEventsForECSTaskRule"]));
        var version = new Sfn.CfnStateMachineVersion(this, "StateMachineVersion", new Sfn.CfnStateMachineVersionProps
        {
            StateMachineArn = stateMachine.StateMachineArn, Description = $"Worker image {digest}",
        });

        var api = Lambda("ApiHandler", "ApiLogs", "Api", 28, version.AttrArn);
        if (paid is not null) api.AddToRolePolicy(Policy(["cognito-idp:AdminGetUser"], [paid.Pool.UserPoolArn]));
        operatorStack?.Table.GrantReadWriteData(api);
        bucket.GrantReadWrite(api);
        table.GrantReadWriteData(api);
        api.AddToRolePolicy(Policy(["states:StartExecution"], [version.AttrArn]));
        stateMachine.GrantRead(api);
        api.AddToRolePolicy(Policy(["states:StopExecution"], [$"arn:{Partition}:states:{Region}:{Account}:execution:{stateMachine.StateMachineName}:*"]));
        api.AddToRolePolicy(Policy(["ecs:StopTask"], ["*"], tagged));
        var httpApi = operatorStack?.Api ?? paid?.Api ?? new HttpApi(this, "HttpApi", new HttpApiProps { CreateDefaultStage = true });
        if (paid is null && operatorStack is null && httpApi.DefaultStage?.Node.DefaultChild is CfnStage stage)
            stage.DefaultRouteSettings = new CfnStage.RouteSettingsProperty { ThrottlingBurstLimit = 20, ThrottlingRateLimit = 10 };
        var integration = new HttpLambdaIntegration("ApiIntegration", api);
        (HttpMethod Method, string Path)[] routes =
        [
            (HttpMethod.POST, "/v1/alignments"), (HttpMethod.GET, "/v1/alignments/{id}"), (HttpMethod.GET, "/v1/alignments/{id}/upload"),
            (HttpMethod.POST, "/v1/alignments/{id}/upload-urls"), (HttpMethod.POST, "/v1/alignments/{id}/complete-upload"),
            (HttpMethod.POST, "/v1/alignments/{id}/start"), (HttpMethod.GET, "/v1/alignments/{id}/result"),
            (HttpMethod.GET, "/v1/alignments/{id}/diagnostics"), (HttpMethod.POST, "/v1/alignments/{id}/cancel"),
        ];
        if (operatorStack is null)
            foreach (var (method, path) in routes)
            {
                if (paid is null) httpApi.AddRoutes(new AddRoutesOptions { Path = path, Methods = [method], Integration = integration });
                else new HttpRoute(this, $"{method}{path}", new HttpRouteProps
                {
                    HttpApi = httpApi, RouteKey = HttpRouteKey.With(path.Replace("/v1/", "/v2/", StringComparison.Ordinal), method),
                    Authorizer = paid.Authorizer, AuthorizationScopes = [CloudFoundationStack.ScopeName], Integration = integration,
                });
            }

        var reconciler = Lambda("Reconciler", "ReconcilerLogs", "Reconcile", 120, version.AttrArn);
        bucket.GrantReadWrite(reconciler);
        table.GrantReadWriteData(reconciler);
        reconciler.AddToRolePolicy(Policy(["states:StartExecution"], [version.AttrArn]));
        reconciler.AddToRolePolicy(Policy(["states:StopExecution", "ecs:StopTask", "ecs:ListTasks", "ecs:ListTagsForResource"], ["*"]));
        reconciler.AddToRolePolicy(Policy(["states:DescribeExecution"], [$"arn:{Partition}:states:{Region}:{Account}:execution:{stateMachine.StateMachineName}:*"]));
        reconciler.AddToRolePolicy(Policy(["ecs:DescribeTasks"], [$"arn:{Partition}:ecs:{Region}:{Account}:task/{cluster.ClusterName}/*"]));
        new Rule(this, "ReconcileSchedule", new RuleProps { Schedule = Schedule.Rate(Duration.Minutes(5)), Targets = [new LambdaTarget(reconciler)] });
        if (paid is not null)
            foreach (var target in new[] { api, finalizer, reconciler })
            {
                paid.Accounts.GrantReadData(target);
                paid.Subscriptions.GrantReadData(target);
                paid.Usage.GrantReadWriteData(target);
            }
        foreach (var (name, target) in new[] { ("Api", api), ("Finalizer", finalizer), ("Reconciler", reconciler) })
        {
            var alarm = new Alarm(this, $"{name}Errors", new AlarmProps
            {
                Metric = target.MetricErrors(new MetricOptions { Period = Duration.Minutes(5) }), Threshold = 1, EvaluationPeriods = 1,
            });
            if (operatorStack is not null) alarm.AddAlarmAction(new SnsAction(operatorStack.Alarms));
        }
        if (operatorStack is not null)
        {
            CloudResources.Alarm(this, "WorkflowFailures", stateMachine.MetricFailed(), operatorStack.Alarms);
            CloudResources.Alarm(this, "WorkflowTimeouts", stateMachine.MetricTimedOut(), operatorStack.Alarms);
        }
        new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = httpApi.Url ?? "" });
        new CfnOutput(this, "BucketName", new CfnOutputProps { Value = bucket.BucketName });
        new CfnOutput(this, "TableName", new CfnOutputProps { Value = table.TableName });

        Function Lambda(string name, string logs, string handler, int seconds, string stateMachineArn) => new(this, name, new FunctionProps
        {
            Code = alignmentCode, Runtime = Runtime.PROVIDED_AL2023, Handler = handler, Timeout = Duration.Seconds(seconds), MemorySize = 512,
            LogGroup = new LogGroup(this, logs, new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
            Environment = new Dictionary<string, string>(environment) { ["STATE_MACHINE_ARN"] = stateMachineArn },
        });

        Sfn.Pass Failure(string passId, string safeError) => new(this, passId, new Sfn.PassProps
        {
            Parameters = new Dictionary<string, object> { ["job_id.$"] = "$.job_id", ["safe_failure"] = safeError },
        });

        SfnTasks.LambdaInvoke FinalizeFailure(string id) =>
            new(this, id, new SfnTasks.LambdaInvokeProps { LambdaFunction = finalizer, PayloadResponseOnly = true });
    }

    private static PolicyStatement Policy(string[] actions, string[] resources, IDictionary<string, object>? conditions = null) =>
        new(new PolicyStatementProps { Actions = actions, Resources = resources, Conditions = conditions });
}
