using Amazon.CDK;
using Amazon.CDK.AWS.Apigatewayv2;
using Amazon.CDK.AwsApigatewayv2Integrations;
using Amazon.CDK.AWS.CloudWatch;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.Events;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.Lambda.EventSources;
using Amazon.CDK.AWS.Logs;
using Amazon.CDK.AWS.S3;
using Amazon.CDK.AWS.SNS;
using Amazon.CDK.AWS.SQS;
using Constructs;
using Ec2 = Amazon.CDK.AWS.EC2;
using Ecr = Amazon.CDK.AWS.ECR;
using Ecs = Amazon.CDK.AWS.ECS;
using HttpMethod = Amazon.CDK.AWS.Apigatewayv2.HttpMethod;
using LambdaTarget = Amazon.CDK.AWS.Events.Targets.LambdaFunction;

namespace ForeignLanguageLearner.Infrastructure;

// Plain builders creating resources directly in the BookAlignment construct with their original IDs; an extra Construct level
// would change every logical ID and replace the retained request and catalog tables and the artifact bucket.

/// <summary>Artifact bucket, request table with its stream and recovery index, the work queue with dead letters, the catalog table
/// and the imported persistent library bucket.</summary>
internal sealed class BookStorage
{
    public Bucket Bucket { get; }
    public Table Requests { get; }
    public Queue DeadLetters { get; }
    public Queue Queue { get; }
    public Table Catalog { get; }
    public IBucket Library { get; }

    /// <summary>Resource names every book Lambda and the worker receive.</summary>
    public Dictionary<string, string> Variables => new()
    {
        ["BOOK_ALIGNMENT_TABLE"] = Requests.TableName, ["BOOK_ALIGNMENT_BUCKET"] = Bucket.BucketName, ["BOOK_ALIGNMENT_QUEUE"] = Queue.QueueUrl,
        ["BOOK_CATALOG_TABLE"] = Catalog.TableName, ["BOOK_LIBRARY_BUCKET"] = Library.BucketName,
    };

    public BookStorage(Construct scope)
    {
        Bucket = new Bucket(scope, "Artifacts", new BucketProps
        {
            BlockPublicAccess = BlockPublicAccess.BLOCK_ALL, EnforceSSL = true, Versioned = true,
            ObjectOwnership = ObjectOwnership.BUCKET_OWNER_ENFORCED, Encryption = BucketEncryption.S3_MANAGED, RemovalPolicy = RemovalPolicy.RETAIN,
            // No finished file expires: uploads, results and catalog sources stay until the account that owns them is deleted
            // (decision 2026-12-29). Only the parts of an upload that was never completed are dropped.
            LifecycleRules = [new LifecycleRule { Id = "AbortIncompleteMultipartUploads", AbortIncompleteMultipartUploadAfter = Duration.Days(1) }],
        });
        Requests = new Table(scope, "Requests", new TableProps
        {
            PartitionKey = Key("owner"), SortKey = Key("job_id"), BillingMode = BillingMode.PAY_PER_REQUEST, DeletionProtection = true,
            PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = true },
            RemovalPolicy = RemovalPolicy.RETAIN, Stream = StreamViewType.NEW_AND_OLD_IMAGES,
        });
        Requests.AddGlobalSecondaryIndex(new GlobalSecondaryIndexProps
        {
            IndexName = "Recovery", PartitionKey = Key("dispatch_state"), SortKey = Key("ready_at", AttributeType.NUMBER), ProjectionType = ProjectionType.ALL,
        });
        DeadLetters = CloudQueues.DeadLetters(scope);
        Queue = new Queue(scope, "Queue", new QueueProps
        {
            Encryption = QueueEncryption.SQS_MANAGED, EnforceSSL = true, RetentionPeriod = Duration.Days(14), VisibilityTimeout = Duration.Minutes(2),
            DeadLetterQueue = new DeadLetterQueue { Queue = DeadLetters, MaxReceiveCount = 5 },
        });
        Catalog = new Table(scope, "Catalog", new TableProps
        {
            PartitionKey = Key("generation"), SortKey = Key("id"), BillingMode = BillingMode.PAY_PER_REQUEST, DeletionProtection = true,
            PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = true }, RemovalPolicy = RemovalPolicy.RETAIN,
        });
        var stack = Stack.Of(scope);
        Library = Bucket.FromBucketName(scope, "PersistentLibrary", $"fll-book-library-{stack.Account}-{stack.Region}");
    }

    /// <summary>
    /// Only transitions into the queued state wake work: a queued insert, or a modify whose old image was not queued. Every other
    /// table write is noise for both consumers, including the dispatch reservation that rewrites a queued job's <c>ready_at</c>.
    /// </summary>
    public static IDictionary<string, object>[] Queued() =>
    [
        FilterCriteria.Filter(new Dictionary<string, object>
        {
            ["eventName"] = FilterRule.IsEqual("INSERT"),
            ["dynamodb"] = new Dictionary<string, object> { ["NewImage"] = Status(FilterRule.IsEqual("queued")) },
        }),
        FilterCriteria.Filter(new Dictionary<string, object>
        {
            ["eventName"] = FilterRule.IsEqual("MODIFY"),
            ["dynamodb"] = new Dictionary<string, object>
            {
                ["NewImage"] = Status(FilterRule.IsEqual("queued")),
                // FilterRule.NotEquals yields IDictionary<string, string[]>[], which jsii cannot marshal inside a pattern map.
                ["OldImage"] = Status(new object[] { new Dictionary<string, object> { ["anything-but"] = new[] { "queued" } } }),
            },
        }),
    ];

    private static Dictionary<string, object> Status(object rule) =>
        new() { ["status"] = new Dictionary<string, object> { ["S"] = rule } };

    private static Amazon.CDK.AWS.DynamoDB.Attribute Key(string name, AttributeType type = AttributeType.STRING) => new() { Name = name, Type = type };
}

/// <summary>
/// Creates the book Lambdas with the shared package and the operator plus book environment. <c>BOOK_WORKER_LIMIT</c> is the
/// controller's cap on worker tasks and the number of slots the API's queue estimate assumes.
/// </summary>
internal sealed class BookLambdaFactory(Construct scope, Code code, IReadOnlyDictionary<string, string> operatorEnvironment, BookStorage storage,
    int workerLimit)
{
    private readonly Dictionary<string, string> environment = Environment(operatorEnvironment, storage, workerLimit);

    public Function Create(string name, string logs, string handler, int seconds, int? reserved = null, int memory = 256) => new(scope, name, new FunctionProps
    {
        Code = code, Runtime = Runtime.PROVIDED_AL2023, Handler = handler, Environment = new Dictionary<string, string>(environment),
        Timeout = Duration.Seconds(seconds), MemorySize = memory, ReservedConcurrentExecutions = reserved,
        LogGroup = new LogGroup(scope, logs, new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
    });

    private static Dictionary<string, string> Environment(IReadOnlyDictionary<string, string> operatorEnvironment, BookStorage storage,
        int workerLimit)
    {
        var environment = new Dictionary<string, string>(operatorEnvironment);
        foreach (var (key, value) in storage.Variables) environment[key] = value;
        environment["BOOK_WORKER_LIMIT"] = workerLimit.ToString(System.Globalization.CultureInfo.InvariantCulture);
        return environment;
    }
}

internal static class BookApi
{
    /// <summary>The book and catalog API Lambda with catalog, library-result, request, operator-table and artifact access.</summary>
    public static Function Create(BookLambdaFactory lambdas, BookStorage storage, OperatorStack account)
    {
        var api = lambdas.Create("Api", "ApiLogs", "BookApi", 28, memory: OperatorHandler.Memory);
        storage.Catalog.GrantReadData(api);
        storage.Library.GrantRead(api, "library/catalog-results/*");
        storage.Requests.GrantReadWriteData(api);
        account.Table.GrantReadWriteData(api);
        storage.Bucket.GrantRead(api, "books/*");
        storage.Bucket.GrantPut(api, "books/*");
        // Account deletion (DELETE /v1/me): feedback, and every version of the person's files. The shared books/system/ files stay out of
        // reach. The Cognito user is deleted with the person's own token, which needs no permission here.
        api.AddEnvironment("FEEDBACK_TABLE", account.Feedback.TableName);
        api.AddEnvironment("POPULAR_BOOKS", string.Join(',', account.PopularBooks));
        account.Feedback.Grant(api, "dynamodb:Query", "dynamodb:DeleteItem");
        storage.Bucket.GrantDelete(api, "books/user-*");
        api.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["s3:ListBucketVersions"], Resources = [storage.Bucket.BucketArn],
            Conditions = new Dictionary<string, object> { ["StringLike"] = new Dictionary<string, object> { ["s3:prefix"] = "books/user-*" } },
        }));
        return api;
    }
}

/// <summary>Dispatcher Lambda fed by queued request-table changes, the weekly catalog refresh and the one-minute recovery schedule.</summary>
internal sealed class BookDispatcher
{
    public Function Function { get; }
    /// <summary>The one-minute schedule; the capacity controller is added as its second target.</summary>
    public Rule Recovery { get; }

    public BookDispatcher(Construct scope, BookLambdaFactory lambdas, BookStorage storage)
    {
        Function = lambdas.Create("Dispatcher", "DispatchLogs", "BookDispatch", 60);
        storage.Queue.GrantSendMessages(Function);
        storage.Requests.GrantReadData(Function);
        Function.AddEventSource(new DynamoEventSource(storage.Requests, new DynamoEventSourceProps
        {
            StartingPosition = StartingPosition.TRIM_HORIZON, BatchSize = 20, BisectBatchOnError = true,
            ReportBatchItemFailures = true, RetryAttempts = 10, OnFailure = new SqsDlq(storage.DeadLetters), Filters = BookStorage.Queued(),
        }));
        // Weekly catalog refresh through the dispatcher: it only admits the shared refresh job, the worker does the walk.
        // UpdateItem takes and releases the conditional dispatch reservation that lets one sender queue each pointer.
        storage.Requests.Grant(Function, "dynamodb:PutItem", "dynamodb:UpdateItem");
        new Rule(scope, "CatalogRefreshSchedule", new RuleProps
        {
            Schedule = Schedule.Cron(new Amazon.CDK.AWS.Events.CronOptions { WeekDay = "MON", Hour = "3", Minute = "0" }),
            Targets = [new LambdaTarget(Function, new Amazon.CDK.AWS.Events.Targets.LambdaFunctionProps
            {
                Event = RuleTargetInput.FromObject(new Dictionary<string, object> { ["action"] = "catalog_refresh" }),
            })],
        });
        Recovery = new Rule(scope, "RecoverySchedule", new RuleProps { Schedule = Schedule.Rate(Duration.Minutes(1)), Targets = [new LambdaTarget(Function)] });
    }
}

internal sealed record BookWorkerServiceProps
{
    public required BookStorage Storage { get; init; }
    public required Ecs.Cluster Cluster { get; init; }
    public required Ec2.SecurityGroup SecurityGroup { get; init; }
    public required Ecr.IRepository Repository { get; init; }
    public required string ImageDigest { get; init; }
}

/// <summary>The book worker task definition, container, task-role permissions and task protection, and the scale-to-zero service.</summary>
internal sealed class BookWorkerService
{
    public Ecs.FargateTaskDefinition Task { get; }
    public Ecs.FargateService Service { get; }
    public Ecs.Cluster Cluster { get; }

    public BookWorkerService(Construct scope, BookWorkerServiceProps props)
    {
        var storage = props.Storage;
        Cluster = props.Cluster;
        Task = new Ecs.FargateTaskDefinition(scope, "WorkerTask", new Ecs.FargateTaskDefinitionProps
        {
            // 8 vCPU align a book 2.4 times faster than 2 vCPU; one engine process gains nothing past 8 (docs/CLOUD_BOOK_ALIGNMENT.md).
            Cpu = 8192, MemoryLimitMiB = 16384, EphemeralStorageGiB = 40,
            RuntimePlatform = new Ecs.RuntimePlatform { CpuArchitecture = Ecs.CpuArchitecture.X86_64, OperatingSystemFamily = Ecs.OperatingSystemFamily.LINUX },
        });
        Task.AddContainer("Worker", new Ecs.ContainerDefinitionOptions
        {
            Image = Ecs.ContainerImage.FromEcrRepository(props.Repository, props.ImageDigest),
            Environment = new Dictionary<string, string>(storage.Variables) { ["MODEL_DIR"] = "/opt/models" },
            Logging = Ecs.LogDrivers.AwsLogs(new Ecs.AwsLogDriverProps
            {
                StreamPrefix = "book-worker", LogGroup = new LogGroup(scope, "WorkerLogs", new LogGroupProps { Retention = RetentionDays.ONE_WEEK }),
            }),
            StopTimeout = Duration.Seconds(120),
        });
        var role = Task.TaskRole;
        storage.Bucket.GrantRead(role, "books/*");
        storage.Bucket.GrantPut(role, "books/*");
        storage.Requests.GrantReadWriteData(role);
        storage.Catalog.GrantReadWriteData(role);
        storage.Library.GrantPut(role, "library/catalog-results/*");
        storage.Bucket.GrantReadWrite(role, "sources/*");
        storage.Queue.GrantConsumeMessages(role);
        // Scale to zero: the service starts and idles at zero tasks. Only the capacity controller changes the desired count, from 0
        // up to the worker limit (bookWorkerLimit). There is deliberately no Application Auto Scaling target: one actuator, no
        // competing scale-out policy.
        Service = new Ecs.FargateService(scope, "Workers", new Ecs.FargateServiceProps
        {
            Cluster = Cluster, TaskDefinition = Task, DesiredCount = 0, MinHealthyPercent = 0, MaxHealthyPercent = 100, AssignPublicIp = true,
            VpcSubnets = new Ec2.SubnetSelection { SubnetType = Ec2.SubnetType.PUBLIC }, SecurityGroups = [props.SecurityGroup],
            CircuitBreaker = new Ecs.DeploymentCircuitBreaker { Rollback = true },
        });
        var stack = Stack.Of(scope);
        role.AddToPrincipalPolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["ecs:UpdateTaskProtection", "ecs:GetTaskProtection"],
            Resources = [$"arn:{stack.Partition}:ecs:{stack.Region}:{stack.Account}:task/{Cluster.ClusterName}/*"],
        }));
    }
}

/// <summary>The capacity controller Lambda: the only actuator of the worker service's desired count, woken by queued requests and
/// the recovery schedule, publishing its own capacity metrics and, while the worker is down, deleting queue pointers to terminal jobs.</summary>
internal sealed class BookCapacityController
{
    public Function Function { get; }

    public BookCapacityController(Construct scope, BookLambdaFactory lambdas, BookStorage storage, BookWorkerService worker, Rule recovery)
    {
        Function = lambdas.Create("Capacity", "CapacityLogs", "BookScale", 30, reserved: 1);
        Function.AddEnvironment("BOOK_WORKER_CLUSTER", worker.Cluster.ClusterName);
        Function.AddEnvironment("BOOK_WORKER_SERVICE", worker.Service.ServiceName);
        storage.Requests.GrantReadWriteData(Function);
        // Idle sweep of pointers to terminal jobs that no worker will read.
        storage.Queue.GrantConsumeMessages(Function);
        Function.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["ecs:DescribeServices", "ecs:UpdateService"], Resources = [worker.Service.ServiceArn],
        }));
        Function.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["ecs:ListTasks"], Resources = ["*"],
            Conditions = new Dictionary<string, object> { ["ArnEquals"] = new Dictionary<string, object> { ["ecs:cluster"] = worker.Cluster.ClusterArn } },
        }));
        Function.AddEventSource(new DynamoEventSource(storage.Requests, new DynamoEventSourceProps
        {
            StartingPosition = StartingPosition.LATEST, BatchSize = 100, RetryAttempts = 2, MaxRecordAge = Duration.Minutes(5),
            Filters = BookStorage.Queued(),
        }));
        recovery.AddTarget(new LambdaTarget(Function));
        Function.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["cloudwatch:PutMetricData"], Resources = ["*"],
            Conditions = new Dictionary<string, object> { ["StringEquals"] = new Dictionary<string, object> { ["cloudwatch:namespace"] = "FLL/BookWorker" } },
        }));
    }
}

/// <summary>Alarms on the capacity metrics the controller publishes.</summary>
internal static class BookCapacityAlarms
{
    public static void Add(Construct scope, ITopic topic, int workerLimit)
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
        // Concurrency: more worker tasks (service or one-shot) in the cluster at once than the worker limit.
        Watch("ConcurrencyAlarm", Field("WorkerTasks", "Maximum"), 1, ComparisonOperator.GREATER_THAN_THRESHOLD,
            TreatMissingData.NOT_BREACHING, workerLimit);
        // Controller health: reconciliations stopped arriving, so neither wake-up nor scale-in is guaranteed.
        Watch("ControllerSilentAlarm", Field("WorkerTasks", "SampleCount"), 10, ComparisonOperator.LESS_THAN_THRESHOLD,
            TreatMissingData.BREACHING);

        void Watch(string id, Metric metric, int periods, ComparisonOperator comparison, TreatMissingData missing, int threshold = 1) =>
            new Alarm(scope, id, new AlarmProps
            {
                Metric = metric, EvaluationPeriods = periods, DatapointsToAlarm = periods, ComparisonOperator = comparison,
                Threshold = threshold, TreatMissingData = missing,
            }).AddAlarmAction(new Amazon.CDK.AWS.CloudWatch.Actions.SnsAction(topic));
    }
}

/// <summary>Catalog and book-alignment routes on the operator API, all served by the book API Lambda.</summary>
internal static class BookRoutes
{
    private static readonly (HttpMethod Method, string Path)[] Routes =
    [
        (HttpMethod.GET, "/v1/catalog/books"), (HttpMethod.GET, "/v1/catalog/books/{id}"), (HttpMethod.POST, "/v1/catalog/refresh"),
        (HttpMethod.POST, "/v1/catalog/books/{id}/import"), (HttpMethod.GET, "/v1/catalog/books/{id}/import"),
        (HttpMethod.POST, "/v1/catalog/recognize"),
        (HttpMethod.GET, "/v1/book-alignments"), (HttpMethod.POST, "/v1/book-alignments"), (HttpMethod.GET, "/v1/book-alignments/usage"),
        (HttpMethod.GET, "/v1/book-alignments/{id}"), (HttpMethod.DELETE, "/v1/book-alignments/{id}"),
        (HttpMethod.POST, "/v1/book-alignments/{id}/upload"), (HttpMethod.POST, "/v1/book-alignments/{id}/complete"),
        (HttpMethod.POST, "/v1/book-alignments/{id}/start"), (HttpMethod.GET, "/v1/book-alignments/{id}/result"),
        (HttpMethod.DELETE, "/v1/me"),
    ];

    /// <summary>Anonymous routes: the metadata of the prepared books, so a guest sees the catalog.</summary>
    private static readonly (HttpMethod Method, string Path)[] PublicRoutes =
        [(HttpMethod.GET, "/v1/catalog/public-books"), (HttpMethod.GET, "/v1/catalog/public-books/{id}")];

    public static void Add(Construct scope, OperatorStack account, Function api)
    {
        var integration = new HttpLambdaIntegration("BookAlignment", api);
        foreach (var (method, path) in Routes)
            new HttpRoute(scope, $"{method}{path}", new HttpRouteProps
            {
                HttpApi = account.Api, RouteKey = HttpRouteKey.With(path, method), Authorizer = account.Authorizer,
                AuthorizationScopes = [OperatorStack.ScopeName], Integration = integration,
            });
        foreach (var (method, path) in PublicRoutes)
            new HttpRoute(scope, $"{method}{path}", new HttpRouteProps
            {
                HttpApi = account.Api, RouteKey = HttpRouteKey.With(path, method), Integration = integration,
            });
    }
}

/// <summary>Lambda error, dead-letter, queue-age and table-throttle alarms on the operator alarm topic.</summary>
internal static class BookMonitoring
{
    public static void Add(Construct scope, ITopic topic, BookStorage storage, Function api, Function dispatcher, Function capacity)
    {
        CloudResources.Alarm(scope, "ApiErrors", api.MetricErrors(), topic);
        CloudResources.Alarm(scope, "DispatchErrors", dispatcher.MetricErrors(), topic);
        CloudResources.Alarm(scope, "CapacityErrors", capacity.MetricErrors(), topic);
        CloudResources.Alarm(scope, "DeadLettersPresent", storage.DeadLetters.MetricApproximateNumberOfMessagesVisible(), topic);
        CloudResources.Alarm(scope, "QueueAge", storage.Queue.MetricApproximateAgeOfOldestMessage(), topic, 3600);
        CloudResources.Alarm(scope, "TableThrottles", storage.Requests.MetricThrottledRequestsForOperations(new OperationsMetricOptions
        {
            Operations = [Operation.PUT_ITEM, Operation.GET_ITEM],
        }), topic);
        CountCatalogBooks(scope, api);
    }

    /// <summary>How people use their free catalog books: every place taken, first and last places, and refused additions (attempts, not people).
    /// Metrics without alarms, because the log they come from is kept for a week.</summary>
    private static void CountCatalogBooks(Construct scope, Function api)
    {
        var taken = FilterPattern.StringValue("$.event", "=", "catalog_place_taken");
        Count("CatalogPlaceTaken", taken);
        Count("CatalogFirstPlaceTaken", FilterPattern.All(taken, FilterPattern.NumberValue("$.used", "=", 1)));
        Count("CatalogLastPlaceTaken", FilterPattern.All(taken, FilterPattern.BooleanValue("$.last", true)));
        Count("CatalogLimitReached", FilterPattern.StringValue("$.event", "=", "catalog_limit_reached"));

        void Count(string name, IFilterPattern pattern) => _ = new MetricFilter(scope, name, new MetricFilterProps
        {
            LogGroup = api.LogGroup, MetricNamespace = "FLL/Catalog", MetricName = name, MetricValue = "1", FilterPattern = pattern,
        });
    }
}
