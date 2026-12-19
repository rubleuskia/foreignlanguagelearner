using System.Text.RegularExpressions;
using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;
using Constructs;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>
/// Alignment backend: temporary storage, a one-shot Fargate worker behind a Step Functions workflow, the HTTP API, the
/// reconciler and alarms. The stack only wires the entity groups together; each group is built by its own builder in
/// <c>AlignmentStackParts.cs</c>.
/// </summary>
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
        var mode = new AlignmentMode(paid, operatorStack);

        var storage = new AlignmentStorage(this);
        var network = new AlignmentNetwork(this, availabilityZones);
        var worker = new AlignmentWorkerTask(this, new AlignmentWorkerTaskProps
        {
            Storage = storage, Mode = mode, RepositoryName = repositoryName, ImageDigest = digest,
        });
        if (operatorStack is not null)
            new BookAlignment(this, "Books", new BookAlignmentProps
            {
                Operator = operatorStack, Code = bookCode ?? throw new ArgumentException("Supply the book Lambda package"),
                Cluster = network.Cluster, SecurityGroup = network.SecurityGroup, Repository = worker.Repository, ImageDigest = digest,
            });
        worker.AddContainer();

        // In operator mode the one-shot workflow shares its cluster with the scale-to-zero book worker. It stays closed to new jobs, so no
        // second route can start a parallel Fargate task beside the single book worker.
        var lambdas = new AlignmentLambdaFactory(this, alignmentCode, mode, storage, network);
        var finalizer = new AlignmentFinalizer(lambdas, storage);
        var workflow = new AlignmentWorkflow(this, new AlignmentWorkflowProps
        {
            Network = network, Worker = worker, Finalizer = finalizer.Function, Mode = mode, ImageDigest = digest,
        });
        var functions = new AlignmentFunctions(this, new AlignmentFunctionsProps
        {
            Lambdas = lambdas, Storage = storage, Network = network, Workflow = workflow, Finalizer = finalizer.Function, Mode = mode,
        });
        var routes = new AlignmentHttpRoutes(this, functions.Api, mode);
        new AlignmentMonitoring(this, functions, workflow, mode);

        new CfnOutput(this, "ApiUrl", new CfnOutputProps { Value = routes.Api.Url ?? "" });
        new CfnOutput(this, "BucketName", new CfnOutputProps { Value = storage.Bucket.BucketName });
        new CfnOutput(this, "TableName", new CfnOutputProps { Value = storage.Table.TableName });
    }
}
