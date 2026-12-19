using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.Books;

return args switch
{
    ["worker"] => Environment.GetEnvironmentVariable("BOOK_ALIGNMENT_QUEUE") is { Length: > 0 }
        ? await new BookWorker().Run() : await AlignmentWorker.Run(),
    ["benchmark-local"] => await AlignmentMeasurement.RunLocal(),
    ["benchmark-aws"] => await AlignmentMeasurement.RunCloud(),
    ["worker-contract"] => Contract(),
    _ => throw new ArgumentException("Usage: worker | worker-contract | benchmark-local | benchmark-aws"),
};

static int Contract()
{
    Console.WriteLine("""{"schema_version":1,"contracts":["alignment-input-v1","book-queue-v1","catalog-chapters-v1","book-worker-dotnet-v1","alignment-worker-dotnet-v1"]}""");
    return 0;
}
