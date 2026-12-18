using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.PrivateCloud;

if (args is ["worker"])
    return Environment.GetEnvironmentVariable("BOOK_ALIGNMENT_QUEUE") is { Length: > 0 }
        ? await new BookWorker().Run() : await AlignmentWorker.Run();
if (args is ["benchmark-local"]) return await AlignmentMeasurement.RunLocal();
if (args is ["benchmark-aws"]) return await AlignmentMeasurement.RunCloud();
if (args is ["worker-contract"])
{
    Console.WriteLine("""{"schema_version":1,"contracts":["alignment-input-v1","book-queue-v1","catalog-chapters-v1","book-worker-dotnet-v1","alignment-worker-dotnet-v1"]}""");
    return 0;
}

await (CloudLambda.Handler switch
{
    nameof(OperatorFunctions.Operator) => CloudLambda.Run(OperatorFunctions.Operator),
    nameof(BookFunctions.BookApi) => CloudLambda.Run(BookFunctions.BookApi),
    nameof(BookFunctions.BookDispatch) => CloudLambda.Run(BookFunctions.BookDispatch),
    nameof(BookFunctions.BookScale) => CloudLambda.Run(BookFunctions.BookScale),
    _ => throw new InvalidOperationException("Unknown Private Cloud Lambda handler"),
});
return 0;
