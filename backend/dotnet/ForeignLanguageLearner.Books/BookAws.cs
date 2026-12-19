using Amazon;
using Amazon.DynamoDBv2;
using Amazon.S3;

namespace ForeignLanguageLearner.Books;

/// <summary>AWS clients and environment settings of the book worker process.</summary>
internal static class BookAws
{
    private static readonly RegionEndpoint Region = RegionEndpoint.EUNorth1;
    internal static readonly TimeProvider Clock = TimeProvider.System;
    internal static readonly IAmazonDynamoDB Dynamo = new AmazonDynamoDBClient(new AmazonDynamoDBConfig { RegionEndpoint = Region, MaxErrorRetry = 0 });
    internal static readonly IAmazonS3 S3 = new AmazonS3Client(Region);

    internal static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value : throw new InvalidOperationException($"Missing {name}");
}
