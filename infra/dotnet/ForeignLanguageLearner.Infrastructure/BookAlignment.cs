using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Events;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Lambda.EventSources;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using Amazon.CDK.AWS.SQS;
using Constructs;
using Ec2 = Amazon.CDK.AWS.EC2;
using Ecr = Amazon.CDK.AWS.ECR;
using Ecs = Amazon.CDK.AWS.ECS;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;
using LambdaTarget = Amazon.CDK.AWS.Events.Targets.LambdaFunction;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed class BookAlignment : Construct
{
    public BookAlignment(Construct scope, string id, OperatorStack account, Code code, Ecs.Cluster cluster,
        Ec2.SecurityGroup securityGroup, Ecr.IRepository repository, string digest) : base(scope, id)
    {
        var bucket = new Bucket(this, "Artifacts", new BucketProps
        {
            BlockPublicAccess = BlockPublicAccess.BLOCK_ALL, EnforceSSL = true, Versioned = true,
            ObjectOwnership = ObjectOwnership.BUCKET_OWNER_ENFORCED, Encryption = BucketEncryption.S3_MANAGED, RemovalPolicy = RemovalPolicy.RETAIN,
            LifecycleRules = [new LifecycleRule
            {
                Expiration = Duration.Days(30), NoncurrentVersionExpiration = Duration.Days(30), AbortIncompleteMultipartUploadAfter = Duration.Days(1),
            }],
        });
        var table = new Table(this, "Requests", new TableProps
        {
            PartitionKey = Key("owner"), SortKey = Key("job_id"), BillingMode = BillingMode.PAY_PER_REQUEST, DeletionProtection = true,
            PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = true },
            RemovalPolicy = RemovalPolicy.RETAIN, Stream = StreamViewType.NEW_AND_OLD_IMAGES,
        });
        table.AddGlobalSecondaryIndex(new GlobalSecondaryIndexProps
        {
            IndexName = "Recovery", PartitionKey = Key("dispatch_state"), SortKey = Key("ready_at", AttributeType.NUMBER), ProjectionType = ProjectionType.ALL,
        });
        var dead = CloudQueues.DeadLetters(this);
        var queue = new Queue(this, "Queue", new QueueProps
        {
            Encryption = QueueEncryption.SQS_MANAGED, EnforceSSL = true, RetentionPeriod = Duration.Days(14), VisibilityTimeout = Duration.Minutes(2),
            DeadLetterQueue = new DeadLetterQueue { Queue = dead, MaxReceiveCount = 5 },
        });
        var catalog = new Table(this, "Catalog", new TableProps
        {
            PartitionKey = Key("generation"), SortKey = Key("id"), BillingMode = BillingMode.PAY_PER_REQUEST, DeletionProtection = true,
            PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = true }, RemovalPolicy = RemovalPolicy.RETAIN,
        });
        var stack = Stack.Of(this);
        var library = Bucket.FromBucketName(this, "PersistentLibrary", $"fll-book-library-{stack.Account}-{stack.Region}");
        var bookVariables = new Dictionary<string, string>
        {
            ["BOOK_ALIGNMENT_TABLE"] = table.TableName, ["BOOK_ALIGNMENT_BUCKET"] = bucket.BucketName, ["BOOK_ALIGNMENT_QUEUE"] = queue.QueueUrl,
            ["BOOK_CATALOG_TABLE"] = catalog.TableName, ["BOOK_LIBRARY_BUCKET"] = library.BucketName,
        };
        var environment = new Dictionary<string, string>(account.Common);
        foreach (var (key, value) in bookVariables) environment[key] = value;
        var api = Lambda("Api", "ApiLogs", "BookApi", 28);
        catalog.GrantReadData(api);
        library.GrantRead(api, "library/catalog-results/*");
        table.GrantReadWriteData(api);
        account.Table.GrantReadWriteData(api);
        bucket.GrantRead(api, "books/*");
        bucket.GrantPut(api, "books/*");
        var dispatcher = Lambda("Dispatcher", "DispatchLogs", "BookDispatch", 60);
        queue.GrantSendMessages(dispatcher);
        table.GrantReadData(dispatcher);
        dispatcher.AddEventSource(new DynamoEventSource(table, new DynamoEventSourceProps
        {
            StartingPosition = StartingPosition.TRIM_HORIZON, BatchSize = 20, BisectBatchOnError = true,
            ReportBatchItemFailures = true, RetryAttempts = 10, OnFailure = new SqsDlq(dead), Filters = [Queued()],
        }));
        // Weekly catalog refresh through the dispatcher: it only admits the shared refresh job, the worker does the walk.
        table.Grant(dispatcher, "dynamodb:PutItem");
        new Rule(this, "CatalogRefreshSchedule", new RuleProps
        {
            Schedule = Amazon.CDK.AWS.Events.Schedule.Cron(new Amazon.CDK.AWS.Events.CronOptions { WeekDay = "MON", Hour = "3", Minute = "0" }),
            Targets = [new LambdaTarget(dispatcher, new Amazon.CDK.AWS.Events.Targets.LambdaFunctionProps
            {
                Event = RuleTargetInput.FromObject(new Dictionary<string, object> { ["action"] = "catalog_refresh" }),
            })],
        });
        var recovery = new Rule(this, "RecoverySchedule", new RuleProps { Schedule = Amazon.CDK.AWS.Events.Schedule.Rate(Duration.Minutes(1)), Targets = [new LambdaTarget(dispatcher)] });
        var task = new Ecs.FargateTaskDefinition(this, "WorkerTask", new Ecs.FargateTaskDefinitionProps
        {
            Cpu = 2048, MemoryLimitMiB = 8192, EphemeralStorageGiB = 40,
            RuntimePlatform = new Ecs.RuntimePlatform { CpuArchitecture = Ecs.CpuArchitecture.X86_64, OperatingSystemFamily = Ecs.OperatingSystemFamily.LINUX },
        });
        task.AddContainer("Worker", new Ecs.ContainerDefinitionOptions
        {
            Image = Ecs.ContainerImage.FromEcrRepository(repository, digest),
            Environment = new Dictionary<string, string>(bookVariables) { ["MODEL_DIR"] = "/opt/models" },
            Logging = Ecs.LogDrivers.AwsLogs(new Ecs.AwsLogDriverProps
            {
                StreamPrefix = "book-worker", LogGroup = new LogGroup(this, "WorkerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
            }),
            StopTimeout = Duration.Seconds(120),
        });
        bucket.GrantRead(task.TaskRole, "books/*");
        bucket.GrantPut(task.TaskRole, "books/*");
        table.GrantReadWriteData(task.TaskRole);
        catalog.GrantReadWriteData(task.TaskRole);
        library.GrantPut(task.TaskRole, "library/catalog-results/*");
        bucket.GrantReadWrite(task.TaskRole, "sources/*");
        queue.GrantConsumeMessages(task.TaskRole);
        // Scale to zero: the service starts and idles at zero tasks. Only the capacity controller below changes the desired count,
        // and only to 0 or 1. There is deliberately no Application Auto Scaling target: one actuator, no competing scale-out policy.
        var service = new Ecs.FargateService(this, "Workers", new Ecs.FargateServiceProps
        {
            Cluster = cluster, TaskDefinition = task, DesiredCount = 0, MinHealthyPercent = 0, MaxHealthyPercent = 100, AssignPublicIp = true,
            VpcSubnets = new Ec2.SubnetSelection { SubnetType = Ec2.SubnetType.PUBLIC }, SecurityGroups = [securityGroup],
            CircuitBreaker = new Ecs.DeploymentCircuitBreaker { Rollback = true },
        });
        var taskArns = $"arn:{stack.Partition}:ecs:{stack.Region}:{stack.Account}:task/{cluster.ClusterName}/*";
        task.TaskRole.AddToPrincipalPolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["ecs:UpdateTaskProtection", "ecs:GetTaskProtection"], Resources = [taskArns],
        }));
        var capacity = Lambda("Capacity", "CapacityLogs", "BookScale", 30, reserved: 1);
        capacity.AddEnvironment("BOOK_WORKER_CLUSTER", cluster.ClusterName);
        capacity.AddEnvironment("BOOK_WORKER_SERVICE", service.ServiceName);
        table.GrantReadWriteData(capacity);
        capacity.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["ecs:DescribeServices", "ecs:UpdateService"], Resources = [service.ServiceArn],
        }));
        capacity.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["ecs:ListTasks"], Resources = ["*"],
            Conditions = new Dictionary<string, object> { ["ArnEquals"] = new Dictionary<string, object> { ["ecs:cluster"] = cluster.ClusterArn } },
        }));
        capacity.AddEventSource(new DynamoEventSource(table, new DynamoEventSourceProps
        {
            StartingPosition = StartingPosition.LATEST, BatchSize = 100, RetryAttempts = 2, MaxRecordAge = Duration.Minutes(5), Filters = [Queued()],
        }));
        recovery.AddTarget(new LambdaTarget(capacity));
        capacity.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["cloudwatch:PutMetricData"], Resources = ["*"],
            Conditions = new Dictionary<string, object> { ["StringEquals"] = new Dictionary<string, object> { ["cloudwatch:namespace"] = "FLL/BookWorker" } },
        }));
        CapacityAlarms(account.Alarms);
        var integration = new HttpLambdaIntegration("BookAlignment", api);
        (HttpMethod Method, string Path)[] routes =
        [
            (HttpMethod.GET, "/v1/catalog/books"), (HttpMethod.GET, "/v1/catalog/books/{id}"), (HttpMethod.POST, "/v1/catalog/refresh"),
            (HttpMethod.POST, "/v1/catalog/books/{id}/import"), (HttpMethod.GET, "/v1/catalog/books/{id}/import"),
            (HttpMethod.GET, "/v1/book-alignments"), (HttpMethod.POST, "/v1/book-alignments"), (HttpMethod.GET, "/v1/book-alignments/{id}"),
            (HttpMethod.POST, "/v1/book-alignments/{id}/upload"), (HttpMethod.POST, "/v1/book-alignments/{id}/complete"),
            (HttpMethod.POST, "/v1/book-alignments/{id}/start"), (HttpMethod.GET, "/v1/book-alignments/{id}/result"),
        ];
        foreach (var (method, path) in routes)
            new HttpRoute(this, $"{method}{path}", new HttpRouteProps
            {
                HttpApi = account.Api, RouteKey = HttpRouteKey.With(path, method), Authorizer = account.Authorizer,
                AuthorizationScopes = [OperatorStack.ScopeName], Integration = integration,
            });
        CloudResources.Alarm(this, "ApiErrors", api.MetricErrors(), account.Alarms);
        CloudResources.Alarm(this, "DispatchErrors", dispatcher.MetricErrors(), account.Alarms);
        CloudResources.Alarm(this, "CapacityErrors", capacity.MetricErrors(), account.Alarms);
        CloudResources.Alarm(this, "DeadLettersPresent", dead.MetricApproximateNumberOfMessagesVisible(), account.Alarms);
        CloudResources.Alarm(this, "QueueAge", queue.MetricApproximateAgeOfOldestMessage(), account.Alarms, 3600);
        CloudResources.Alarm(this, "TableThrottles", table.MetricThrottledRequestsForOperations(new OperationsMetricOptions
        {
            Operations = [Operation.PUT_ITEM, Operation.GET_ITEM],
        }), account.Alarms);
        new CfnOutput(stack, "BookCatalogTable", new CfnOutputProps { Value = catalog.TableName });
        new CfnOutput(stack, "BookAlignmentBucket", new CfnOutputProps { Value = bucket.BucketName });
        new CfnOutput(stack, "BookAlignmentQueue", new CfnOutputProps { Value = queue.QueueUrl });

        Function Lambda(string name, string logs, string handler, int seconds, int? reserved = null) => new(this, name, new FunctionProps
        {
            Code = code, Runtime = Runtime.PROVIDED_AL2023, Handler = handler, Environment = new Dictionary<string, string>(environment),
            Timeout = Duration.Seconds(seconds), MemorySize = 256, ReservedConcurrentExecutions = reserved,
            LogGroup = new LogGroup(this, logs, new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
        });
    }

    /// <summary>Only transitions into the queued state wake work; every other table write is noise for both consumers.</summary>
    private static IDictionary<string, object> Queued() => FilterCriteria.Filter(new Dictionary<string, object>
    {
        ["dynamodb"] = new Dictionary<string, object>
        {
            ["NewImage"] = new Dictionary<string, object> { ["status"] = new Dictionary<string, object> { ["S"] = FilterRule.IsEqual("queued") } },
        },
    });

    private void CapacityAlarms(Amazon.CDK.AWS.SNS.ITopic topic)
    {
        // The controller publishes these with PutMetricData; JSON metric filters cannot parse Lambda's prefixed text log lines.
        Metric Field(string name, string statistic) => new(new MetricProps
        {
            Namespace = "FLL/BookWorker", MetricName = name, Statistic = statistic, Period = Duration.Minutes(1),
        });

        // Idle compute: a worker task exists while no durable work does. The 2-minute debounce plus a 2-minute stop fit inside five.
        Watch("IdleComputeAlarm", Field("IdleCompute", "Minimum"), 5, ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
            TreatMissingData.NOT_BREACHING);
        // Starved demand: admitted work has had no live lease for 20 minutes, including a blocked or crash-looping launch.
        Watch("StarvedDemandAlarm", Field("StarvedDemand", "Minimum"), 20, ComparisonOperator.GREATER_THAN_OR_EQUAL_TO_THRESHOLD,
            TreatMissingData.NOT_BREACHING);
        // Concurrency: more than one worker task (service or one-shot) in the cluster at once.
        Watch("ConcurrencyAlarm", Field("WorkerTasks", "Maximum"), 1, ComparisonOperator.GREATER_THAN_THRESHOLD,
            TreatMissingData.NOT_BREACHING);
        // Controller health: reconciliations stopped arriving, so neither wake-up nor scale-in is guaranteed.
        Watch("ControllerSilentAlarm", Field("WorkerTasks", "SampleCount"), 10, ComparisonOperator.LESS_THAN_THRESHOLD,
            TreatMissingData.BREACHING);

        void Watch(string id, Metric metric, int periods, ComparisonOperator comparison, TreatMissingData missing) =>
            new Alarm(this, id, new AlarmProps
            {
                Metric = metric, EvaluationPeriods = periods, DatapointsToAlarm = periods, ComparisonOperator = comparison,
                Threshold = 1, TreatMissingData = missing,
            }).AddAlarmAction(new Amazon.CDK.AWS.CloudWatch.Actions.SnsAction(topic));
    }

    private static Amazon.CDK.AWS.DynamoDB.Attribute Key(string name, AttributeType type = AttributeType.STRING) => new() { Name = name, Type = type };
}
