using Amazon.CDK;
using Amazon.CDK.AWS.DynamoDB;
using Amazon.CDK.AWS.IAM;
using Amazon.CDK.AWS.Lambda;
using Amazon.CDK.AWS.S3;
using Constructs;
using CorsRule = Amazon.CDK.AWS.S3.CorsRule;
using DynamoAttribute = Amazon.CDK.AWS.DynamoDB.Attribute;

namespace ForeignLanguageLearner.Infrastructure;

/// <summary>Retained exam state table and versioned package bucket, bound to the Lambdas that serve exams.</summary>
internal sealed class ExamStorage : Construct
{
    public Table Table { get; }
    public Bucket Bucket { get; }

    public ExamStorage(Construct scope, string id) : base(scope, id)
    {
        Table = new Table(this, "State", new TableProps
        {
            PartitionKey = new DynamoAttribute { Name = "pk", Type = AttributeType.STRING },
            SortKey = new DynamoAttribute { Name = "sk", Type = AttributeType.STRING },
            BillingMode = BillingMode.PAY_PER_REQUEST,
            Encryption = TableEncryption.AWS_MANAGED,
            DeletionProtection = true,
            RemovalPolicy = RemovalPolicy.RETAIN,
            PointInTimeRecoverySpecification = new PointInTimeRecoverySpecification { PointInTimeRecoveryEnabled = true },
        });
        Bucket = new Bucket(this, "Packages", new BucketProps
        {
            BlockPublicAccess = BlockPublicAccess.BLOCK_ALL,
            ObjectOwnership = ObjectOwnership.BUCKET_OWNER_ENFORCED,
            Encryption = BucketEncryption.S3_MANAGED,
            EnforceSSL = true,
            Versioned = true,
            RemovalPolicy = RemovalPolicy.RETAIN,
        });
        _ = new CfnOutput(this, "TableName", new CfnOutputProps { Value = Table.TableName });
        _ = new CfnOutput(this, "BucketName", new CfnOutputProps { Value = Bucket.BucketName });
    }

    /// <summary>Lets the exam website fetch package sources directly from the bucket with ranged GETs.</summary>
    public void AllowBrowserDownloads(string siteOrigin) => Bucket.AddCorsRule(new CorsRule
    {
        AllowedOrigins = [siteOrigin], AllowedMethods = [HttpMethods.GET], AllowedHeaders = ["Range"],
        ExposedHeaders = ["Accept-Ranges", "Content-Range", "Content-Length", "ETag"], MaxAge = 300,
    });

    public void Bind(Function target)
    {
        target.AddEnvironment("EXAMS_TABLE", Table.TableName);
        target.AddEnvironment("EXAMS_BUCKET", Bucket.BucketName);
        Table.GrantReadWriteData(target);
        Bucket.GrantRead(target, "exams/*");
    }

    // The exam website Lambda also publishes admin revisions: server-side copies of unchanged artifacts plus new
    // exam.json/audio.json/manifest under exams/*. Admin data and drafts live in the table (grant comes from Bind).
    public void GrantAdminWrites(Function target)
    {
        target.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["s3:GetObject", "s3:GetObjectVersion", "s3:PutObject"],
            Resources = [Bucket.ArnForObjects("exams/*")],
        }));
        // Unconditioned ListBucket lets missing keys return 404 instead of 403; the bucket only holds exam data.
        target.AddToRolePolicy(new PolicyStatement(new PolicyStatementProps
        {
            Actions = ["s3:ListBucket"], Resources = [Bucket.BucketArn],
        }));
    }
}
