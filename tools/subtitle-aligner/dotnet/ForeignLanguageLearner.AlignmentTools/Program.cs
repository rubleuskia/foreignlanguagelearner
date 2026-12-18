using ForeignLanguageLearner.Alignment;
using ForeignLanguageLearner.AlignmentTools;
using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.PrivateCloud;
using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.AlignmentTools.BookFiles;

if (args.Length == 0 || args.Contains("--help"))
{
    Console.WriteLine("""
        align --text FILE --audio FILE --output DIRECTORY [--alignment-json FILE] [alignment options]
        batch-align --manifest FILE --output DIRECTORY [--previous-output DIR --track-id ID] [alignment options]
        epub-text --epub FILE --output DIRECTORY [--profile generic|wolne-lektury]
        word-timings --book DIRECTORY --alignment-directory DIR --output ZIP [--timings-only]
        alignment options: --language pl --model small --token-step 100 --device cpu --model-dir DIRECTORY
                           --guided --allow-untimed-words --format srt|vtt|both --max-chars 42 --max-duration 6 --max-gap 0.8 --offset 0
        Set FLL_ALIGNMENT_PYTHON to the Python interpreter containing the alignment ML dependencies.
        """);
    return 0;
}
using var cancellation = new CancellationTokenSource();
Console.CancelKeyPress += (_, e) => { e.Cancel = true; cancellation.Cancel(); };
try
{
    var cli = new Options(args[1..]);
    var output = Path.GetFullPath(cli.Required("--output"));
    switch (args[0])
    {
        case "align":
            var text = cli.Required("--text");
            var audio = cli.Required("--audio");
            var cached = cli.Get("--alignment-json");
            var settings = Settings(cli, "pl", "both");
            cli.Complete();
            var report = await AlignmentPipeline.Run(text, audio, output, settings, cancellation.Token, cached, Console.OpenStandardError());
            Console.WriteLine($"Wrote {report["cues"]!.AsArray().Count} cues to {output}");
            return 0;
        case "batch-align":
            var manifest = cli.Required("--manifest");
            var previous = cli.Get("--previous-output");
            var selected = cli.Get("--track-id");
            var batchSettings = Settings(cli, Text(Read(manifest), "sourceLanguage"), "srt");
            cli.Complete();
            return await BatchAlignment.Run(manifest, output, batchSettings, previous, selected, cancellation.Token);
        case "epub-text":
            var epub = cli.Required("--epub");
            var profile = cli.Get("--profile") ?? "generic";
            cli.Complete();
            if (profile is not ("generic" or "wolne-lektury")) throw new ArgumentException("Unknown EPUB profile");
            var extraction = EpubReadingText.Extract(epub, profile == "wolne-lektury");
            NewDirectory(output);
            Directory.CreateDirectory(Path.Combine(output, "sections"));
            var sections = new JsonArray();
            for (var index = 0; index < extraction.Sections.Count; index++)
            {
                var section = extraction.Sections[index];
                var file = $"sections/{index + 1:000}.txt";
                File.WriteAllText(Path.Combine(output, file), section.Text + "\n");
                sections.Add(JsonSerializer.SerializeToNode(new { href = section.Href, headings = section.Headings,
                    word_count = BookTimings.Clean(section.Text).Split(' ').Length, file }, JsonOptions));
            }
            File.WriteAllText(Path.Combine(output, "transcript.txt"), string.Join("\n\n", extraction.Sections.Select(section => section.Text)) + "\n");
            Write(Path.Combine(output, "epub-index.json"), new JsonObject
            {
                ["title"] = extraction.Title, ["language"] = extraction.Language,
                ["creators"] = JsonSerializer.SerializeToNode(extraction.Creators), ["profile"] = profile, ["epub_sha256"] = Hash(epub),
                ["sections"] = sections, ["skipped"] = JsonSerializer.SerializeToNode(extraction.Skipped, JsonOptions),
            });
            Console.WriteLine($"Extracted {sections.Count} spine sections");
            return 0;
        case "word-timings":
            var book = cli.Required("--book");
            var alignments = cli.Required("--alignment-directory");
            var only = cli.Flag("--timings-only");
            cli.Complete();
            Console.WriteLine(await Upgrade(book, alignments, output, only, cancellation.Token));
            return 0;
        default: throw new ArgumentException("Unknown alignment command");
    }
}
catch (Exception error) when (error is CloudException or IOException or ArgumentException or InvalidOperationException or JsonException)
{
    Console.Error.WriteLine(error.Message);
    return 1;
}

static AlignmentSettings Settings(Options cli, string language, string format) => new(
    cli.Get("--language") ?? language, cli.Get("--model") ?? "small", cli.Get("--device") ?? "cpu", cli.Get("--model-dir"),
    cli.Integer("--token-step", 100), cli.Flag("--guided"), cli.Flag("--allow-untimed-words"), cli.Get("--format") ?? format,
    cli.Integer("--max-chars", 42), cli.Double("--max-duration", 6), cli.Double("--max-gap", .8), cli.Double("--offset", 0));

internal sealed class Options
{
    private readonly Dictionary<string, string?> values = new(StringComparer.Ordinal);
    public Options(string[] arguments)
    {
        for (var index = 0; index < arguments.Length; index++)
        {
            var name = arguments[index];
            if (!name.StartsWith("--", StringComparison.Ordinal)) throw new ArgumentException("Expected an option");
            string? value = null;
            if (name is not ("--guided" or "--allow-untimed-words" or "--timings-only"))
                value = ++index < arguments.Length && !arguments[index].StartsWith("--", StringComparison.Ordinal) ? arguments[index] : throw new ArgumentException($"Missing {name} value");
            if (!values.TryAdd(name, value)) throw new ArgumentException($"Repeated option {name}");
        }
    }
    public string? Get(string name) => values.Remove(name, out var value) ? value : null;
    public string Required(string name) => Get(name) ?? throw new ArgumentException($"Supply {name}");
    public bool Flag(string name) => values.Remove(name);
    public int Integer(string name, int fallback) => Get(name) is { } value ? int.Parse(value, CultureInfo.InvariantCulture) : fallback;
    public double Double(string name, double fallback) => Get(name) is { } value ? double.Parse(value, CultureInfo.InvariantCulture) : fallback;
    public void Complete() { if (values.Count > 0) throw new ArgumentException($"Unknown option {values.Keys.First()}"); }
}
