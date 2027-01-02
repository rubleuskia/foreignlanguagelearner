using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Amazon.DynamoDBv2;
using Amazon.Lambda.Serialization.SystemTextJson;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

/// <summary>Byte-exact documents the app, API Gateway and Lambda event sources depend on.</summary>
public sealed class WireFormatTests
{
    [Theory]
    [InlineData("\"[operator]\"", new[] { "operator" })]
    [InlineData("\"[readers operator]\"", new[] { "readers", "operator" })]
    [InlineData("[\"operator\"]", new[] { "operator" })]
    [InlineData("\"\"", new string[0])]
    [InlineData("7", new string[0])]
    public void GatewayReadsCognitoGroupsInEveryAuthorizerShape(string groups, string[] expected)
    {
        var request = new CloudRequest(JsonDocument.Parse(
            """{"requestContext":{"authorizer":{"jwt":{"claims":{"sub":"s","cognito:groups":""" + groups + "}}}}}").RootElement);
        Assert.Equal(expected, request.JwtClaims!.Groups);
    }

    [Fact]
    public void GatewayReadsNoGroupsWhenTheClaimIsMissing() =>
        Assert.Empty(new CloudRequest(JsonDocument.Parse("""{"requestContext":{"authorizer":{"jwt":{"claims":{"sub":"s"}}}}}""").RootElement).JwtClaims!.Groups);

    [Fact]
    public void GatewayErrorsCarryDetailsOnlyWhenThereAreAny()
    {
        Assert.Equal("""{"statusCode":400,"headers":{"content-type":"application/json","cache-control":"no-store"},"body":"{\"error\":{\"code\":\"CODE\",\"details\":{\"path\":\"x\"}}}"}""",
            Lambda(OperatorFunctions.Error("CODE", 400, new ArtifactErrorDetails("x"))));
        Assert.Equal("""{"statusCode":400,"headers":{"content-type":"application/json","cache-control":"no-store"},"body":"{\"error\":{\"code\":\"CODE\"}}"}""",
            Lambda(OperatorFunctions.Error("CODE", 400)));
    }

    [Fact]
    public void AnUnexpectedErrorIsLoggedByItsKindsAndAwsCodeWithoutMessages()
    {
        var error = new HttpRequestException("tekst z książki", new AmazonDynamoDBException("tekst z książki") { ErrorCode = "ThrottlingException" });
        Assert.Equal("""{"event":"operator_api_error","route":"POST /v1/context-analyses","errors":["HttpRequestException","AmazonDynamoDBException:ThrottlingException"]}""",
            PrivateCloudJson.Serialize(ApiErrorLog.Of("operator_api_error", "POST /v1/context-analyses", error)));
    }

    [Fact]
    public void DispatchKeepsUnknownStreamSequenceNumbersAndAnswersSchedulesWithAnEmptyObject()
    {
        Assert.Equal("""{"batchItemFailures":[{"itemIdentifier":"1"},{"itemIdentifier":null}]}""",
            Lambda(new BatchResponse { Failures = [new BatchItemFailure("1"), new BatchItemFailure(null)] }));
        Assert.Equal("""{"batchItemFailures":[]}""", Lambda(new BatchResponse { Failures = [] }));
        Assert.Equal("{}", Lambda(new BatchResponse()));
    }

    [Fact]
    public void SucceededRequestsReturnTheStoredResultVerbatim()
    {
        var record = new OperatorRequest
        {
            Id = "id", RequestId = "id", Owner = "owner", Fingerprint = "f", State = OperatorRequestState.Succeeded, CreatedAt = 0, DeleteAfter = 10,
            ResultJson = """{"result":"Łódź <&>","n":[1.0,2]}""",
        };
        Assert.Equal("""{"schema_version":1,"request_id":"id","state":"succeeded","result":{"result":"\u0141\u00F3d\u017A \u003C\u0026\u003E","n":[1.0,2]}}""",
            PrivateCloudJson.Serialize(OperatorRepository.Public(record, 1)));
    }

    [Fact]
    public void SentenceQuestionsCarryTheDailyQuotaAfterTheResult()
    {
        var record = new OperatorRequest
        {
            Id = "id", RequestId = "id", Owner = "owner", Fingerprint = "f", State = OperatorRequestState.Succeeded, CreatedAt = 0, DeleteAfter = 10,
            ResultJson = """{"answer":"Форма прошедшего времени."}""", AllowanceCounter = "trial:person", QuestionCounter = "askday:20758:person",
        };
        var view = OperatorRepository.Public(record, 1) with { QuestionQuota = new QuestionQuota(30, 12, 18) };
        Assert.Equal("""{"schema_version":1,"request_id":"id","state":"succeeded","result":{"answer":"\u0424\u043E\u0440\u043C\u0430 \u043F\u0440\u043E\u0448\u0435\u0434\u0448\u0435\u0433\u043E \u0432\u0440\u0435\u043C\u0435\u043D\u0438."},"question_quota":{"limit":30,"used":12,"remaining":18}}""",
            PrivateCloudJson.Serialize(view));
        // A question that did not succeed still reports the quota, after its unit was given back; other kinds omit the field.
        Assert.Equal("""{"schema_version":1,"request_id":"id","state":"failed","question_quota":{"limit":30,"used":11,"remaining":19}}""",
            PrivateCloudJson.Serialize(OperatorRepository.Public(record with { State = OperatorRequestState.Failed, ResultJson = "null" }, 1)
                with { QuestionQuota = new QuestionQuota(30, 11, 19) }));
        Assert.Equal("""{"schema_version":1,"request_id":"id","state":"running"}""",
            PrivateCloudJson.Serialize(OperatorRepository.Public(record with { State = OperatorRequestState.Running, QuestionCounter = null }, 1)));
        // The stored record keeps the counter id next to the trial key and omits it for other kinds.
        var item = CloudDynamo.Item(record, PrivateCloudJson.Storage);
        Assert.Equal("askday:20758:person", item["question_counter"].S);
        Assert.False(CloudDynamo.Item(record with { QuestionCounter = null }, PrivateCloudJson.Storage).ContainsKey("question_counter"));
    }

    [Fact]
    public void BookJobsPublishOnlyTheirPublicFields()
    {
        var job = new BookJob
        {
            Owner = "system", JobId = "j", Status = BookJobStatus.SucceededWithReview, Progress = 100, Revision = 5, CreatedAt = 1, UpdatedAt = 2,
            Attempts = 1, History = [], Title = "Łódź", Language = "pl", Sha256 = "s", InputVersion = "v", RequiresReview = true,
        };
        Assert.Equal("""{"job_id":"j","title":"\u0141\u00F3d\u017A","language":"pl","status":"succeeded_with_review","progress":100,"created_at":1,"updated_at":2,"attempts":1,"requires_review":true}""",
            BookJson.Serialize(BookJobView.From(job)));
    }

    [Fact]
    public void CatalogBooksStoreAndPublishAbsentProviderValuesAsNull()
    {
        var book = new CatalogBook
        {
            Id = "wl-e", Title = "E", Language = "pl", Author = "", Genres = [], Shelves = ["other"], ChapterCount = 1, SourceUrl = "u", Excerpt = "",
            SourceVersion = "v", Source = new CatalogSource
            {
                Slug = "e", Text = "t", TextFormat = "epub", Tracks = [new CatalogTrack { Url = "a", Title = "1", Artist = "", Director = null }], Validators = [],
            },
        };
        var item = CloudDynamo.Item(book with { Generation = "g" }, BookJson.Storage);
        Assert.True(item["coverURL"].NULL);
        Assert.True(item["parentID"].NULL);
        Assert.True(item["source"].M["tracks"].L[0].M["director"].NULL);
        Assert.Equal("""{"id":"wl-e","title":"E","language":"pl","author":"","genres":[],"shelves":["other"],"coverURL":null,"duration":null,"excerpt":"","chapterCount":1,"parentID":null,"parentTitle":null,"sourceURL":"u","sourceVersion":"v","takesPlace":true}""",
            BookJson.Serialize(CatalogBookView.From(book, new CatalogPlan(3, 10))));
        Assert.False(CatalogBookView.From(book with { Duration = "9:59" }, new CatalogPlan(3, 10)).TakesPlace);
    }

    [Fact]
    public void TheFirstCatalogPageBringsThePopularBooksAndThePlan()
    {
        Assert.Equal("""{"books":[],"cursor":"c","popular":["wl-b","wl-a"],"plan":{"freeBooks":3,"shortWorkMinutes":10}}""",
            PrivateCloudJson.Serialize(new CatalogPage([], "c") { Popular = ["wl-b", "wl-a"], Plan = new CatalogPlan(3, 10) }));
        Assert.Equal("""{"books":[],"cursor":null,"popular":null,"plan":null}""", PrivateCloudJson.Serialize(new CatalogPage([], null)));
    }

    [Fact]
    public void DownloadsNameTheHeadersToSend()
    {
        Assert.Equal("""{"key":"k","version_id":"v","bytes":1,"sha256":"s","url":"u","headers":{"x-download-key":"secret"}}""",
            PrivateCloudJson.Serialize(new BookResultResponse
            {
                Key = "k", VersionId = "v", Bytes = 1, Sha256 = "s", Url = "u", Headers = new DownloadHeaders("secret"),
            }));
        Assert.Equal("""{"schema_version":1,"url":"u","headers":{"x-download-key":"secret"},"expires_in":900,"bytes":1,"sha256":"s"}""",
            PrivateCloudJson.Serialize(new LibraryDownload { Url = "u", Headers = new DownloadHeaders("secret"), ExpiresIn = 900, Bytes = 1, Sha256 = "s" }));
    }

    [Fact]
    public void PackageManifestsKeepTheTrackFieldOrderTheAppReceives()
    {
        var manifest = new BookPackageManifest
        {
            Title = "Book", SourceLanguage = "en",
            Tracks =
            [
                new ChapterTrack { Id = "chapter-001", Title = "One", Audio = "chapter-001/audio.m4a", AlignmentStatus = "untimed" },
                new WholeBookTrack { Title = null, AlignmentStatus = "aligned" },
            ],
        };
        Assert.Equal("""{"format":"foreign-language-learner.book","schemaVersion":1,"title":"Book","sourceLanguage":"en","transcript":"transcript.txt","tracks":[{"id":"chapter-001","title":"One","audio":"chapter-001/audio.m4a","alignmentStatus":"untimed"},{"id":"book","title":null,"audio":"audio.m4a","subtitle":"subtitles.srt","wordTimings":"words.json","alignmentStatus":"aligned"}]}""",
            BookJson.Serialize(manifest));
    }

    private static string Lambda<T>(T value)
    {
        using var stream = new MemoryStream();
        new DefaultLambdaJsonSerializer().Serialize(value, stream);
        return Encoding.UTF8.GetString(stream.ToArray());
    }
}
