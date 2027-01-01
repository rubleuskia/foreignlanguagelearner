using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.Books;

return args switch
{
    ["worker"] => Environment.GetEnvironmentVariable("BOOK_ALIGNMENT_QUEUE") is { Length: > 0 }
        ? await new BookWorker().Run() : await AlignmentWorker.Run(),
    ["benchmark-local"] => await AlignmentMeasurement.RunLocal(),
    ["benchmark-aws"] => await AlignmentMeasurement.RunCloud(),
    ["worker-contract"] => Contract(),
    ["catalog-export", "--table", var table, "--output", var output] => await LocalCatalogAlignment.Export(table, output),
    ["catalog-align", .. var options] => await CatalogAlign(options),
    ["catalog-publish", "--catalog", var catalog, "--results", var results, "--jobs-table", var jobs, "--library-bucket", var library] =>
        await LocalCatalogAlignment.Publish(catalog, results, jobs, library, []),
    ["catalog-publish", "--catalog", var catalog, "--results", var results, "--jobs-table", var jobs, "--library-bucket", var library,
        "--accept-timings", var accepted] =>
        await LocalCatalogAlignment.Publish(catalog, results, jobs, library, accepted.Split(',', StringSplitOptions.TrimEntries)),
    ["catalog-check", "--results", var results] => await BookTimingCheck.Run(results, null),
    ["catalog-check", "--results", var results, "--output", var output] => await BookTimingCheck.Run(results, output),
    ["catalog-cut-text", "--results", var results, "--output", var output] => await CatalogTextCuts.Run(results, output, ModelDirectory()),
    ["catalog-index", "--table", var table, "--jobs-table", var jobs, "--library-bucket", var library] =>
        await CatalogRecognition.Index(table, jobs, library),
    _ => throw new ArgumentException(
        "Usage: worker | worker-contract | benchmark-local | benchmark-aws | catalog-export --table T --output FILE | " +
        "catalog-align --catalog FILE [--ids FILE] --output DIR [--model-dir DIR] [--parallel N] | " +
        "catalog-publish --catalog FILE --results DIR --jobs-table T --library-bucket B [--accept-timings ID,ID] | " +
        "catalog-check --results DIR [--output FILE] | " +
        "catalog-cut-text --results DIR --output DIR | " +
        "catalog-index --table T --jobs-table T --library-bucket B"),
};

static int Contract()
{
    Console.WriteLine("""{"schema_version":1,"contracts":["alignment-input-v1","book-queue-v1","catalog-chapters-v1","book-worker-dotnet-v1","alignment-worker-dotnet-v1"]}""");
    return 0;
}

static string ModelDirectory() => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".cache", "whisper");

static async Task<int> CatalogAlign(string[] options)
{
    var values = new Dictionary<string, string>(StringComparer.Ordinal);
    for (var index = 0; index < options.Length; index += 2)
    {
        if (index + 1 >= options.Length || options[index] is not ("--catalog" or "--ids" or "--output" or "--model-dir" or "--parallel"))
            throw new ArgumentException($"Unexpected catalog-align option {options[index]}");
        values[options[index]] = options[index + 1];
    }
    var model = values.GetValueOrDefault("--model-dir") ?? ModelDirectory();
    return await LocalCatalogAlignment.Align(
        values.GetValueOrDefault("--catalog") ?? throw new ArgumentException("--catalog is required"), values.GetValueOrDefault("--ids"),
        values.GetValueOrDefault("--output") ?? throw new ArgumentException("--output is required"), model,
        int.Parse(values.GetValueOrDefault("--parallel") ?? "1", System.Globalization.CultureInfo.InvariantCulture));
}
