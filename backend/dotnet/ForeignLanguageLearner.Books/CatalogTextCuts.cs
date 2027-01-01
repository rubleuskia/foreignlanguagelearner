using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json;
using ForeignLanguageLearner.Alignment;

namespace ForeignLanguageLearner.Books;

/// <summary>A piece of a chapter's text its recording does not hold: from the first phrase up to, not including, the second one.</summary>
internal sealed record TextCut(string Book, string Chapter, string From, string Until);

/// <summary>
/// One-time repair of finished books whose recording lacks a piece of the text (docs/BOOK_TIMINGS_2026-12-31.md): cuts the piece and
/// aligns that chapter again with its own audio. The other chapters, the audio and the published book stay as they are; the repaired
/// archive goes to a directory of its own.
/// </summary>
internal static class CatalogTextCuts
{
    /// <summary>Checked by listening on 2026-12-31. A phrase that is missing or repeated in the chapter fails the repair.</summary>
    internal static readonly IReadOnlyList<TextCut> Known =
    [
        // The provider's file of chapter XII breaks off after 8 seconds; its text fell into the next chapter.
        new("wl-alcott-male-kobietki-540184fa", "chapter-013", "siedząc w domu, mogła ją regularnie", "Rozdział XIII. Zamki na lodzie"),
        new("wl-podroze-beniamina-trzeciego-297a64e7", "chapter-001", "Przedmowa Mendelego Mojcher-Sforima", "Rozdział pierwszy. Kto to jest"),
        new("wl-podroze-beniamina-trzeciego-297a64e7", "chapter-001", "Rozdział dziesiąty. Hura!", "Rozdział jedenasty. Dziwy"),
        new("wl-homer-iliada-7cefd515", "chapter-003", "Mówcie Muzy, niebieskie co trzymacie", "Księga III Gdy się"),
        new("wl-makuszynski-awantura-o-basie-97c9b495", "chapter-002", "Człowiek-koszmar milczał przez chwilę, a potem rzekł", "— Ha, ha! — zawył nagle. — Ładny"),
    ];

    /// <summary>The text without the piece. Both phrases must be there, the first one once, and the piece must not be the whole text.</summary>
    internal static string Apply(string text, TextCut cut)
    {
        var from = text.IndexOf(cut.From, StringComparison.Ordinal);
        if (from < 0 || text.IndexOf(cut.From, from + 1, StringComparison.Ordinal) >= 0)
            throw new InvalidDataException($"{cut.Book}: \"{cut.From}\" is not in the text exactly once");
        var until = text.IndexOf(cut.Until, from, StringComparison.Ordinal);
        if (until < 0) throw new InvalidDataException($"{cut.Book}: \"{cut.Until}\" does not follow \"{cut.From}\"");
        return text[..from] + text[until..];
    }

    /// <summary>Repairs every known book of <paramref name="results"/> that has no archive in <paramref name="output"/> yet.</summary>
    /// <param name="align">Test hook replacing the engine: transcript, audio, output directory and language.</param>
    public static async Task<int> Run(string results, string output, string modelDirectory, Func<string, string, string, string, Task>? align = null)
    {
        if (Path.GetFullPath(results) == Path.GetFullPath(output)) throw new ArgumentException("--output must not be the results directory");
        var failed = 0;
        foreach (var cuts in Known.GroupBy(cut => cut.Book))
        {
            if (File.Exists(Path.Combine(output, cuts.Key, "book.book.zip"))) continue;
            try { await Repair(Path.Combine(results, cuts.Key), Path.Combine(output, cuts.Key), [.. cuts], modelDirectory, align); }
            catch (Exception error)
            {
                Console.WriteLine($"failed {cuts.Key}: {error.Message}");
                failed++;
            }
        }
        return failed == 0 ? 0 : 1;
    }

    private static async Task Repair(string source, string target, IReadOnlyList<TextCut> cuts, string modelDirectory,
        Func<string, string, string, string, Task>? align)
    {
        var result = JsonSerializer.Deserialize<LocalCatalogAlignment.LocalResult>(await File.ReadAllTextAsync(Path.Combine(source, "result.json")))
            ?? throw new InvalidDataException($"Empty result in {source}");
        var scratch = Directory.CreateTempSubdirectory("text-cut-");
        try
        {
            var package = Path.Combine(scratch.FullName, "book");
            await ZipFile.ExtractToDirectoryAsync(Path.Combine(source, "book.book.zip"), package);
            using var manifest = JsonDocument.Parse(await File.ReadAllTextAsync(Path.Combine(package, "manifest.json")));
            var language = manifest.RootElement.GetProperty("sourceLanguage").GetString()!;
            var transcript = Path.Combine(package, "transcript.txt");
            await File.WriteAllTextAsync(transcript, cuts.Aggregate(await File.ReadAllTextAsync(transcript), Apply));
            foreach (var chapter in cuts.GroupBy(cut => cut.Chapter))
            {
                var directory = Path.Combine(package, chapter.Key);
                var timings = Path.Combine(directory, "words.json");
                string text;
                using (var old = JsonDocument.Parse(await File.ReadAllTextAsync(timings)))
                    text = string.Join(' ', old.RootElement.GetProperty("words").EnumerateArray().Select(word => word.GetProperty("text").GetString()));
                var narrated = Path.Combine(scratch.FullName, $"{chapter.Key}.txt");
                await File.WriteAllTextAsync(narrated, chapter.Aggregate(text, Apply));
                var audio = Path.Combine(directory, "audio.m4a");
                var aligned = Path.Combine(scratch.FullName, $"{chapter.Key}-alignment");
                if (align is not null) await align(narrated, audio, aligned, language);
                else
                    await AlignmentPipeline.Align(narrated, audio, aligned,
                        new AlignmentSettings(language, "base", ModelDirectory: modelDirectory, Guided: true, AllowUntimed: true, Format: "srt"), default);
                using var report = JsonDocument.Parse(await File.ReadAllTextAsync(Path.Combine(aligned, "alignment.json")));
                var duration = await BookMedia.Probe(audio, default);
                var words = BookTimings.Read(report.RootElement).Select(word =>
                {
                    var start = Math.Min(word.Start, duration);
                    return word with { Start = start, End = Math.Clamp(word.End, start, duration) };
                }).ToArray();
                var cues = BookTimings.Cues(words);
                BookTimings.Validate(cues, duration);
                await File.WriteAllTextAsync(Path.Combine(directory, "subtitles.srt"), BookTimings.Subtitle(cues));
                await BookTimings.WriteWords(timings, words, cues, chapter.Key, audio, duration, default);
            }
            var archive = Path.Combine(scratch.FullName, "book.book.zip");
            await ZipFile.CreateFromDirectoryAsync(package, archive);
            foreach (var chapter in (await BookTimingCheck.Read(archive)).Where(chapter => cuts.Any(cut => cut.Chapter == chapter.Id)))
                Console.WriteLine($"{(chapter.Failed ? "still bad" : "repaired")} {result.Id} {chapter.Id}: {chapter.Words} words, " +
                    $"longest instant run {chapter.LongestRun}, instant share {chapter.InstantShare}");
            string sha;
            await using (var stream = File.OpenRead(archive)) sha = Convert.ToHexStringLower(await SHA256.HashDataAsync(stream));
            Directory.CreateDirectory(target);
            await File.WriteAllTextAsync(Path.Combine(target, "result.json"), JsonSerializer.Serialize(result with
            {
                Bytes = new FileInfo(archive).Length, Sha256 = sha, FinishedAt = DateTimeOffset.UtcNow.ToUnixTimeSeconds(),
            }));
            File.Move(archive, Path.Combine(target, "book.book.zip"), overwrite: true);
        }
        finally { scratch.Delete(recursive: true); }
    }
}
