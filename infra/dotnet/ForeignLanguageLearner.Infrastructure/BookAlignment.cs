using Amazon.CDK;
using Amazon.CDK.AWS.Lambda;
using Constructs;
using Ec2 = Amazon.CDK.AWS.EC2;
using Ecr = Amazon.CDK.AWS.ECR;
using Ecs = Amazon.CDK.AWS.ECS;

namespace ForeignLanguageLearner.Infrastructure;

internal sealed record BookAlignmentProps
{
    public required OperatorStack Operator { get; init; }
    public required Code Code { get; init; }
    public required Ecs.Cluster Cluster { get; init; }
    public required Ec2.SecurityGroup SecurityGroup { get; init; }
    public required Ecr.IRepository Repository { get; init; }
    public required string ImageDigest { get; init; }
}

/// <summary>
/// Operator book alignment and catalog: storage, the API, dispatcher and capacity-controller Lambdas, the scale-to-zero Fargate
/// worker service, routes on the operator API and alarms. The construct only wires the entity groups together; each group is built
/// by its own builder in <c>BookAlignmentParts.cs</c> with this construct as scope, so construct paths and logical IDs are unchanged.
/// </summary>
internal sealed class BookAlignment : Construct
{
    public BookAlignment(Construct scope, string id, BookAlignmentProps props) : base(scope, id)
    {
        var storage = new BookStorage(this);
        var lambdas = new BookLambdaFactory(this, props.Code, props.Operator.Common, storage, props.Operator.BookWorkerLimit);
        var api = BookApi.Create(lambdas, storage, props.Operator);
        var dispatcher = new BookDispatcher(this, lambdas, storage);
        var worker = new BookWorkerService(this, new BookWorkerServiceProps
        {
            Storage = storage, Cluster = props.Cluster, SecurityGroup = props.SecurityGroup, Repository = props.Repository,
            ImageDigest = props.ImageDigest,
        });
        var capacity = new BookCapacityController(this, lambdas, storage, worker, dispatcher.Recovery);
        BookCapacityAlarms.Add(this, props.Operator.Alarms, props.Operator.BookWorkerLimit);
        BookRoutes.Add(this, props.Operator, api);
        BookMonitoring.Add(this, props.Operator.Alarms, storage, api, dispatcher.Function, capacity.Function);

        var stack = Stack.Of(this);
        new CfnOutput(stack, "BookCatalogTable", new CfnOutputProps { Value = storage.Catalog.TableName });
        new CfnOutput(stack, "BookAlignmentBucket", new CfnOutputProps { Value = storage.Bucket.BucketName });
        new CfnOutput(stack, "BookAlignmentQueue", new CfnOutputProps { Value = storage.Queue.QueueUrl });
    }
}
