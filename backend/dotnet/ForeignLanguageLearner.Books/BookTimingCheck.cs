using System.IO.Compression;
using System.Text.Json;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Books;

/// <summary>
/// Finds chapters whose word timings cannot follow the audio, from <c>words.json</c> alone (docs/EVALS.md, "Book timings"). When the
/// narrator does not read a piece of the text, the engine still has to place its words and gives them no time at all: a long run of
/// such "instant" words is text nobody reads, or a chapter that got the text of another one. <c>requires_review</c> says nothing
/// here: the engine sets it on almost every book.
/// </summary>
internal static class BookTimingCheck
{
    /// <summary>A word shorter than this, in seconds, has no place in the audio.</summary>
    private const double Instant = 0.03;
    /// <summary>A run of this many instant words fails the chapter: 99 % of the chapters of the local catalog stay below 70.</summary>
    public const int RunLimit = 100;
    /// <summary>A chapter fails when this share of its words is instant, which catches short texts (carols) no run of 100 fits into.</summary>
    public const double ShareLimit = 0.4;
    /// <summary>Chapters with fewer spoken words are not judged by the share.</summary>
    private const int ShareWords = 40;
    private const int ExcerptWords = 14;

    public static ChapterTimings Measure(string id, string? title, IReadOnlyList<TimedWord> words)
    {
        var spoken = words.Where(word => word.Text.Any(char.IsLetterOrDigit)).ToArray();
        int run = 0, longest = 0, end = 0, instant = 0;
        for (var index = 0; index < spoken.Length; index++)
        {
            if (spoken[index].End - spoken[index].Start >= Instant)
            {
                run = 0;
                continue;
            }
            instant++;
            if (++run <= longest) continue;
            longest = run;
            end = index + 1;
        }
        var share = spoken.Length == 0 ? 0 : (double)instant / spoken.Length;
        var start = end - longest;
        return new ChapterTimings
        {
            Id = id, Title = title, Words = spoken.Length, InstantShare = Math.Round(share, 3), LongestRun = longest, RunStart = start,
            RunAt = longest == 0 ? 0 : Math.Round(spoken[start].Start, 1), Seconds = spoken.Length == 0 ? 0 : Math.Round(spoken[^1].End, 1),
            Excerpt = string.Join(' ', spoken.Skip(start).Take(Math.Min(longest, ExcerptWords)).Select(word => word.Text.Trim())),
            Failed = longest >= RunLimit || spoken.Length >= ShareWords && share >= ShareLimit,
        };
    }

    /// <summary>Every chapter of a <c>.book</c> archive that has word timings.</summary>
    public static async Task<IReadOnlyList<ChapterTimings>> Read(string archive)
    {
        await using var book = await ZipFile.OpenReadAsync(archive);
        var manifest = await Entry<ManifestView>(book, "manifest.json");
        var chapters = new List<ChapterTimings>();
        foreach (var track in manifest.Tracks ?? [])
            if (track.WordTimings is { } file)
                chapters.Add(Measure(track.Id ?? file, track.Title, (await Entry<WordsView>(book, file)).Words
                    ?? throw new InvalidDataException($"{file} has no words")));
        return chapters;
    }

    private static async Task<T> Entry<T>(ZipArchive book, string name)
    {
        var entry = book.GetEntry(name) ?? throw new InvalidDataException($"{name} is missing from the archive");
        await using var stream = await entry.OpenAsync();
        try { return await JsonSerializer.DeserializeAsync<T>(stream) ?? throw new InvalidDataException($"{name} is empty"); }
        catch (JsonException) { throw new InvalidDataException($"{name} is not valid"); }
    }

    /// <summary>
    /// Checks every finished book of a local alignment run. Unreadable archives are reported and do not stop the check.
    /// </summary>
    public static async Task<TimingReport> CheckAll(string results, Action<int, int>? progress = null, CancellationToken cancellation = default)
    {
        var archives = Directory.EnumerateDirectories(results).Order(StringComparer.Ordinal)
            .Select(directory => Path.Combine(directory, "book.book.zip")).Where(File.Exists).ToArray();
        var rows = new FailedBook?[archives.Length];
        int done = 0, chapters = 0;
        await Parallel.ForAsync(0, archives.Length, new ParallelOptions { MaxDegreeOfParallelism = 4, CancellationToken = cancellation }, async (index, _) =>
        {
            var directory = Path.GetDirectoryName(archives[index])!;
            var id = Path.GetFileName(directory);
            var published = File.Exists(Path.Combine(directory, "published.json"));
            try
            {
                var measured = await Read(archives[index]);
                Interlocked.Add(ref chapters, measured.Count);
                var failed = measured.Where(chapter => chapter.Failed).ToArray();
                if (failed.Length > 0) rows[index] = new FailedBook(id, published, failed, null);
            }
            catch (Exception error) when (error is InvalidDataException or IOException)
            {
                rows[index] = new FailedBook(id, published, [], error.Message);
            }
            progress?.Invoke(Interlocked.Increment(ref done), archives.Length);
        });
        return new TimingReport(archives.Length, chapters, rows.OfType<FailedBook>()
            .OrderByDescending(book => book.Chapters.Select(chapter => chapter.LongestRun).DefaultIfEmpty().Max()).ToArray());
    }

    public static async Task<int> Run(string results, string? output)
    {
        var report = await CheckAll(results);
        foreach (var book in report.Books)
        {
            Console.WriteLine($"{book.Id}{(book.Published ? " (published)" : "")}{(book.Error is null ? "" : ": " + book.Error)}");
            foreach (var chapter in book.Chapters) Console.WriteLine("  " + chapter.Describe());
        }
        Console.WriteLine($"{report.Books.Count} of {report.Checked} books failed, {report.Books.Count(book => book.Published)} of them published");
        if (output is not null) await File.WriteAllTextAsync(output, JsonSerializer.Serialize(report, BookJson.Storage));
        return report.Books.Count == 0 ? 0 : 1;
    }

    private sealed record ManifestView([property: JsonPropertyName("tracks")] IReadOnlyList<TrackView>? Tracks);

    private sealed record TrackView(
        [property: JsonPropertyName("id")] string? Id,
        [property: JsonPropertyName("title")] string? Title,
        [property: JsonPropertyName("wordTimings")] string? WordTimings);

    private sealed record WordsView([property: JsonPropertyName("words")] IReadOnlyList<TimedWord>? Words);
}

/// <summary>A word of <c>words.json</c>; times are in seconds from the start of the chapter's audio.</summary>
internal sealed record TimedWord(
    [property: JsonPropertyName("text")] string Text,
    [property: JsonPropertyName("start")] double Start,
    [property: JsonPropertyName("end")] double End);

/// <summary>What the check measured in one chapter. The run fields describe its longest run of words without time.</summary>
internal sealed record ChapterTimings
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("title")] public string? Title { get; init; }
    [JsonPropertyName("words")] public required int Words { get; init; }
    [JsonPropertyName("seconds")] public required double Seconds { get; init; }
    [JsonPropertyName("instant_share")] public required double InstantShare { get; init; }
    [JsonPropertyName("longest_run")] public required int LongestRun { get; init; }
    /// <summary>The index of the run's first word among the spoken words: 0 is a chapter that starts with text nobody reads.</summary>
    [JsonPropertyName("run_start")] public required int RunStart { get; init; }
    [JsonPropertyName("run_at")] public required double RunAt { get; init; }
    [JsonPropertyName("excerpt")] public required string Excerpt { get; init; }
    [JsonIgnore] public bool Failed { get; init; }

    public string Describe() => FormattableString.Invariant(
        $"{Id}: {LongestRun} words in a row without time from word {RunStart + 1} of {Words} at {RunAt} s, {InstantShare:P0} of all words: {Excerpt}…");
}

/// <summary>A book that failed the check, or could not be read (<paramref name="Error"/>).</summary>
internal sealed record FailedBook(
    [property: JsonPropertyName("id")] string Id,
    [property: JsonPropertyName("published")] bool Published,
    [property: JsonPropertyName("chapters")] IReadOnlyList<ChapterTimings> Chapters,
    [property: JsonPropertyName("error")] string? Error);

internal sealed record TimingReport(
    [property: JsonPropertyName("checked")] int Checked,
    [property: JsonPropertyName("chapters")] int Chapters,
    [property: JsonPropertyName("books")] IReadOnlyList<FailedBook> Books);
