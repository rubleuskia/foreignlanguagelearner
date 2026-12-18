using System.Diagnostics;
using System.Globalization;
using System.Text;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

internal sealed record ExamSource(string Kind, string Path, string Url, string Sha256, long Bytes);

internal static partial class PdfEvidence
{
    public const string Archive = "https://certyfikatpolski.pl/o-egzaminie/testy-egzaminacyjne-z-poprzednich-lat/";
    public const string Generator = "exam-digitizer/1.1";
    private static readonly Dictionary<string, string> Roles = new()
    {
        ["exam_paper"] = "paper", ["transcript_and_answer_keys"] = "keys", ["audio"] = "audio",
    };

    internal static string? Role(string kind) => Roles.GetValueOrDefault(kind);

    public static async Task<JsonObject> Extract(string root, JsonObject selection, string output, bool render, CancellationToken cancellation)
    {
        output = Path.GetFullPath(output);
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Extraction output already exists");
        var sources = Select(root, selection);
        var parent = Path.GetDirectoryName(output)!;
        Directory.CreateDirectory(parent);
        var stage = Path.Combine(parent, $".pdf-evidence-{Guid.NewGuid():N}");
        try
        {
            var documents = await Write(sources, stage, render, cancellation);
            cancellation.ThrowIfCancellationRequested();
            Directory.Move(stage, output);
            return new JsonObject
            {
                ["documents"] = documents.Count, ["pages"] = documents.Sum(doc => doc!["pages"]!.AsArray().Count),
            };
        }
        finally
        {
            if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true);
        }
    }

    public static IReadOnlyDictionary<string, ExamSource> Select(string root, JsonObject selection)
    {
        root = RealPath(root);
        var manifest = Read<JsonObject>(Path.Combine(root, "manifest.json"));
        var selected = new Dictionary<string, ExamSource>();
        foreach (var item in manifest["entries"]!.AsArray())
        {
            if (item?["year"]?.ToString() != Field(selection, "year") ||
                item?["session"]?.ToString() != Field(selection, "session") ||
                item?["level"]?.ToString() != Field(selection, "level")) continue;
            var kind = Field(item!.AsObject(), "kind");
            if (!Roles.TryGetValue(kind, out var role) || selected.ContainsKey(role))
                throw new InvalidDataException("Expected exactly one paper, transcript/key PDF and audio");
            var path = Inside(root, Field(item.AsObject(), "path"));
            var digest = Field(item.AsObject(), "sha256");
            var bytes = item["bytes"]!.GetValue<long>();
            if (!File.Exists(path) || new FileInfo(path).Length != bytes || Digest(path) != digest)
                throw new InvalidDataException($"Source differs from download manifest: {path}");
            selected.Add(role, new ExamSource(kind, path, Field(item.AsObject(), "url"), digest, bytes));
        }
        if (selected.Count != Roles.Count) throw new InvalidDataException($"Incomplete source selection: {selection}");
        return selected;
    }

    public static async Task<JsonArray> Write(IReadOnlyDictionary<string, ExamSource> sources, string output, bool render, CancellationToken cancellation)
    {
        var documents = new JsonArray();
        var images = new JsonArray();
        Directory.CreateDirectory(output);
        foreach (var (role, source) in sources)
        {
            if (role == "audio") continue;
            var count = await Count(source.Path, cancellation);
            var info = await Run("pdfinfo", ["-box", "-f", "1", "-l", count.ToString(CultureInfo.InvariantCulture), source.Path], cancellation);
            var bounds = MediaBox().Matches(info).ToDictionary(match => Number(match.Groups[1].Value),
                match => (Width: Decimal(match.Groups[4].Value) - Decimal(match.Groups[2].Value),
                    Height: Decimal(match.Groups[5].Value) - Decimal(match.Groups[3].Value)));
            var full = await Run("pdftotext", ["-enc", "UTF-8", "-eol", "unix", "-layout", source.Path, "-"], cancellation);
            var text = full.Split('\f');
            if (bounds.Count != count || text.Length != count + 1 || text[^1].Length > 0)
                throw new InvalidDataException($"PDF evidence has inconsistent page counts: {source.Path}");
            var pdfPages = new JsonArray();
            if (render)
            {
                var renderDir = Directory.CreateDirectory(Path.Combine(output, role)).FullName;
                await Run("pdftoppm", ["-cropbox", "-r", "108", "-png", source.Path, Path.Combine(renderDir, "source")], cancellation);
            }
            for (var index = 1; index <= count; index++)
            {
                var size = bounds[index];
                var refs = new JsonArray(new JsonObject { ["source_id"] = role, ["page"] = index });
                pdfPages.Add(new JsonObject
                {
                    ["page"] = index, ["width_pt"] = size.Width, ["height_pt"] = size.Height, ["text"] = text[index - 1],
                    ["source_refs"] = refs,
                });
                if (!render) continue;
                var sourceFile = Path.Combine(output, role, $"source-{index.ToString($"D{count.ToString(CultureInfo.InvariantCulture).Length}", CultureInfo.InvariantCulture)}.png");
                var target = $"page-{index:000}.png";
                File.Move(sourceFile, Path.Combine(output, role, target), overwrite: false);
                images.Add(new JsonObject
                {
                    ["path"] = $"evidence/{role}/{target}", ["sha256"] = Digest(Path.Combine(output, role, target)),
                    ["source_refs"] = refs.DeepClone(),
                });
            }
            documents.Add(new JsonObject
            {
                ["source_id"] = role, ["url"] = source.Url, ["sha256"] = source.Sha256, ["pages"] = pdfPages,
            });
        }
        WriteJson(Path.Combine(output, "extracted.json"), new JsonObject { ["generator"] = Generator, ["source_archive"] = Archive, ["documents"] = documents.DeepClone() });
        WriteJson(Path.Combine(output, "page-index.json"), new JsonObject { ["source_archive"] = Archive, ["pages"] = images });
        return documents;
    }

    public static async Task<int> Count(string path, CancellationToken cancellation)
    {
        var info = await Run("pdfinfo", [path], cancellation);
        var pages = CountLine().Match(info);
        if (!pages.Success || Number(pages.Groups[1].Value) <= 0) throw new InvalidDataException($"PDF has no pages: {path}");
        return Number(pages.Groups[1].Value);
    }

    private static string Field(JsonObject json, string key) =>
        json[key]?.ToString() ?? throw new InvalidDataException($"Missing manifest field {key}");

    internal static async Task<string> Run(string executable, string[] arguments, CancellationToken cancellation, TimeSpan? wait = null)
    {
        var start = new ProcessStartInfo(executable)
        {
            RedirectStandardOutput = true, RedirectStandardError = true, StandardOutputEncoding = Encoding.UTF8, UseShellExecute = false,
        };
        start.Environment["LC_ALL"] = "C";
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        using var process = Process.Start(start) ?? throw new IOException($"Could not start {executable}");
        var text = process.StandardOutput.ReadToEndAsync();
        var errors = process.StandardError.ReadToEndAsync();
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
        timeout.CancelAfter(wait ?? TimeSpan.FromMinutes(3));
        try { await process.WaitForExitAsync(timeout.Token); }
        catch (OperationCanceledException)
        {
            if (!process.HasExited) process.Kill(entireProcessTree: true);
            if (cancellation.IsCancellationRequested) throw;
            throw new IOException($"{executable} exceeded the allowed processing time");
        }
        return process.ExitCode == 0 ? await text : throw new InvalidDataException($"{executable} failed: {(await errors).Trim()}");
    }

    private static int Number(string value) => int.Parse(value, CultureInfo.InvariantCulture);
    private static double Decimal(string value) => double.Parse(value, CultureInfo.InvariantCulture);

    [GeneratedRegex(@"(?m)^Pages:\s*([0-9]+)\s*$", RegexOptions.CultureInvariant)]
    private static partial Regex CountLine();

    [GeneratedRegex(@"(?m)^Page\s+([0-9]+)\s+MediaBox:\s*(-?[0-9.]+)\s+(-?[0-9.]+)\s+(-?[0-9.]+)\s+(-?[0-9.]+)\s*$", RegexOptions.CultureInvariant)]
    private static partial Regex MediaBox();
}
