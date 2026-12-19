using System.Text.Json;
using System.Globalization;
using Amazon;
using Amazon.CognitoIdentityProvider;
using Amazon.DynamoDBv2;
using Amazon.ECS;
using Amazon.Lambda.Core;
using Amazon.S3;
using Amazon.StepFunctions;
using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.Cloud;

var region = RegionEndpoint.EUNorth1;
using var dynamo = new AmazonDynamoDBClient(region);
using var s3 = new AmazonS3Client(region);
var paid = Environment.GetEnvironmentVariable("PAID_ALIGNMENT") == "true";
var repository = new AlignmentRepository(dynamo, Required("ALIGNMENT_TABLE"), paid ? Required("ACCOUNTS_TABLE") : null, paid ? Required("USAGE_TABLE") : null);
var storage = new AlignmentArtifacts(s3, Required("ALIGNMENT_BUCKET"));
var completion = new AlignmentCompletion(repository, storage, TimeProvider.System);
switch (CloudLambda.Handler)
{
    case "Finalize":
        await CloudLambda.Run(WithDeadline((source, token) =>
            completion.Complete(source.Deserialize<AlignmentCompletionInput>() ?? throw new InvalidDataException("Missing finalizer input"), token)));
        break;
    case "Reconcile":
        using (var workflows = new AmazonStepFunctionsClient(region))
        using (var containers = new AmazonECSClient(region))
        {
            var workflow = new AlignmentWorkflow(workflows, containers, Required("STATE_MACHINE_ARN"), Required("ECS_CLUSTER_ARN"));
            await CloudLambda.Run(WithDeadline((_, token) => completion.Reconcile(workflow, Required("BACKEND_TAG"), token)));
        }
        break;
    case "Api":
        using (var workflows = new AmazonStepFunctionsClient(region))
        using (var containers = new AmazonECSClient(region))
        using (var cognito = new AmazonCognitoIdentityProviderClient(region))
        {
            var machine = Required("STATE_MACHINE_ARN");
            var workflow = new AlignmentWorkflow(workflows, containers, machine, Required("ECS_CLUSTER_ARN"));
            var pilot = Environment.GetEnvironmentVariable("OPERATOR_ALIGNMENT_PILOT") == "pl-300-v1";
            var api = new AlignmentApi(repository, storage, workflow, machine,
                string.Equals(Environment.GetEnvironmentVariable("ACCEPT_NEW_JOBS"), "true", StringComparison.OrdinalIgnoreCase), pilot, TimeProvider.System);
            await CloudLambda.Run(WithDeadline(async (source, token) =>
            {
                var request = new CloudRequest(source);
                var id = request.Path("id");
                try
                {
                    string? owner = null;
                    PaidAlignmentAccess? access = null;
                    if (paid)
                    {
                        var accounts = Required("ACCOUNTS_TABLE");
                        var identity = new CognitoIdentity(cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), Required("JWT_SCOPE"),
                            Required("USER_POOL_ID"), async (subject, ct) =>
                            {
                                var row = await dynamo.GetItemAsync(new Amazon.DynamoDBv2.Model.GetItemRequest
                                {
                                    TableName = accounts, ConsistentRead = true,
                                    Key = new() { ["user_id"] = new Amazon.DynamoDBv2.Model.AttributeValue { S = subject } },
                                }, ct);
                                return long.TryParse(row.Item?.GetValueOrDefault("valid_after")?.N, NumberStyles.Integer, CultureInfo.InvariantCulture, out var value)
                                    ? value : null;
                            });
                        owner = (await identity.Authenticate(request, token)).UserId;
                        var policy = CloudPolicy.Load(Required("CLOUD_POLICY"), enabled: false, alignmentEnabled: true);
                        access = new PaidAlignmentAccess(dynamo, accounts, Required("SUBSCRIPTIONS_TABLE"), Required("USAGE_TABLE"),
                            Required("APPLE_ENVIRONMENT"), policy, owner);
                    }
                    else if (pilot)
                    {
                        var identity = new CognitoIdentity(cognito, Required("JWT_ISSUER"), Required("JWT_CLIENT_ID"), CognitoOperator.Scope);
                        owner = await identity.AuthenticateOperator(request, Required("OPERATOR_USERNAME"), token);
                        await CognitoOperator.Pin(dynamo, Required("OPERATOR_TABLE"), owner, token);
                    }
                    var method = request.Method;
                    var path = request.RawPath;
                    var route = request.Route ?? (path is not null && id is not null
                        ? method + " " + path.Replace($"/alignments/{id}", "/alignments/{id}", StringComparison.Ordinal) : method + " " + path);
                    var prefix = paid ? "/v2/alignments" : "/v1/alignments";
                    var target = route.Split(' ', 2).Last();
                    if (!(target == prefix || target == prefix + "/{id}" || target.StartsWith(prefix + "/{id}/", StringComparison.Ordinal)))
                        throw AlignmentRequest.NotFound();
                    var (status, body) = await api.Handle(request, route, owner, access, token);
                    return Response(status, body);
                }
                catch (AlignmentError error) { return Error(error.Code, error.Status, error.Explanation, error.RetryAfter); }
                catch (CloudException error) { return Error(error.Code, error.Status, error.Code == "INVALID_JSON" ? "Request body must be valid JSON." : null); }
                catch (Exception) when (!token.IsCancellationRequested)
                {
                    return Error(paid ? "BILLING_TEMPORARILY_UNAVAILABLE" : "INFRASTRUCTURE_FAILURE", paid ? 503 : 500, "Alignment service failed.");
                }

                GatewayResponse Error(string code, int status, string? explanation, int? retry = null) =>
                    AlignmentGateway.Error(paid, id, code, status, explanation, retry);

                GatewayResponse Response(int status, AlignmentResponse body) => AlignmentGateway.Response(paid, status, body);
            }));
        }
        break;
    default:
        throw new InvalidOperationException("Unknown Alignment Lambda handler");
}

// Lambda results are typed records; the runtime's serializer writes them by their [JsonPropertyName] names.
static Func<JsonElement, ILambdaContext, Task<T>> WithDeadline<T>(Func<JsonElement, CancellationToken, Task<T>> action) =>
    async (source, context) =>
    {
        using var cancel = new CancellationTokenSource(context.RemainingTime > TimeSpan.FromMilliseconds(300)
            ? context.RemainingTime - TimeSpan.FromMilliseconds(300) : TimeSpan.Zero);
        return await action(source, cancel.Token);
    };

static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
    ? value : throw new InvalidOperationException($"Missing {name}");
