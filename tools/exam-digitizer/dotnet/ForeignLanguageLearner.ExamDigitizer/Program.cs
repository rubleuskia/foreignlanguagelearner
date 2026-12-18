using ForeignLanguageLearner.Exams.Packages;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.ExamDigitizer;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

const string Usage = """
    Exam digitizer commands
      extract --sources-root PATH --output PATH [--profile PATH | --year YEAR --session SESSION --level LEVEL] [--no-render]
      evidence-init --sources-root PATH --batch-root PATH
      evidence-run --sources-root PATH --batch-root PATH [--workers 2] [--no-render]
      evidence-status --batch-root PATH
      validate BUNDLE [--require-native]
      build --profile PATH --sources-root PATH --output PATH [--audio-alignment PATH] [--no-render] [--require-native]
      serve BUNDLE [--port 8773]
      presentation-audit --packages-root PATH --output PATH
      native-gaps PROFILE --output PATH
      audio-transcribe --audio PATH --output PATH --source-url URL [--python PATH] [--model base] [--language pl] [--threads 6]
      audio-batch --batch-root PATH --sources-root PATH [--python PATH] [--model base] [--language pl] [--threads 6] [--retry-invalid]
      audio-markup --reference PATH --audio PATH --transcription PATH --output PATH --aligner PATH [--python PATH] [--model base] [--locate-only]
      audio-verify --alignment-directory PATH
    """;
if (args.Length == 0 || args is ["--help"])
{
    Console.WriteLine(Usage);
    return args.Length == 0 ? 2 : 0;
}
using var cancellation = new CancellationTokenSource();
using var termination = OperatingSystem.IsWindows() ? null : PosixSignalRegistration.Create(PosixSignal.SIGTERM, context =>
{
    context.Cancel = true;
    cancellation.Cancel();
});
Console.CancelKeyPress += (_, signal) => { signal.Cancel = true; cancellation.Cancel(); };
try
{
    var command = args[0];
    if (args is ["audio-verify", "--alignment-directory", var alignmentDirectory])
    {
        Console.WriteLine(AudioVerification.Audit(alignmentDirectory).ToJsonString(JsonOptions));
        return 0;
    }
    if (command == "audio-markup")
    {
        var flags = Parse(args[1..], ["--reference", "--audio", "--transcription", "--output", "--aligner", "--model", "--python", "--locate-only"]);
        var report = await AudioMarkup.Run(Require(flags, "--reference"), Require(flags, "--audio"), Require(flags, "--transcription"),
            Require(flags, "--output"), Require(flags, "--aligner"), flags.GetValueOrDefault("--python", "python3"),
            flags.GetValueOrDefault("--model", "base"), flags.ContainsKey("--locate-only"), cancellation.Token);
        Console.WriteLine(report.ToJsonString(JsonOptions));
        return 0;
    }
    if (args is ["native-gaps", var gapProfile, "--output", var gapOutput])
    {
        Console.WriteLine((await NativeGaps.Convert(gapProfile, gapOutput, cancellation.Token)).ToJsonString(JsonOptions));
        return 0;
    }
    if (args is ["serve", var previewBundle, .. var previewArguments])
    {
        var previewOptions = Parse(previewArguments, ["--port"]);
        if (!int.TryParse(previewOptions.GetValueOrDefault("--port", "8773"), out var previewPort) || previewPort is < 0 or > 65535)
            throw new ArgumentException("Supply a valid preview port");
        await ExamPreview.Serve(previewBundle, previewPort, cancellation.Token);
        return 0;
    }
    if (command == "build")
    {
        var flags = Parse(args[1..], ["--profile", "--sources-root", "--output", "--audio-alignment", "--no-render", "--require-native"]);
        var report = await ExamPackageBuilder.Build(Require(flags, "--profile"), Require(flags, "--sources-root"), Require(flags, "--output"),
            flags.GetValueOrDefault("--audio-alignment"), !flags.ContainsKey("--no-render"), flags.ContainsKey("--require-native"), cancellation.Token);
        Console.WriteLine(report.ToJsonString(JsonOptions));
        return 0;
    }
    if (args is ["validate", var bundle, .. var validationArguments])
    {
        var validation = Parse(validationArguments, ["--require-native"]);
        var root = RealPath(bundle);
        var exam = Read<JsonObject>(Inside(root, "exam.json"));
        var report = ExamPackageValidation.Validate(exam, root);
        report["presentation"] = PresentationAudit.Examine(exam);
        if (validation.ContainsKey("--require-native") && report["presentation"]!["tasks_requiring_curation"]!.GetValue<int>() > 0)
            throw new InvalidDataException("Native presentation still requires curation");
        var audioPath = Inside(root, "audio.json");
        if (File.Exists(audioPath)) report["audio"] = ExamPackageValidation.ValidateAudio(Read<JsonObject>(audioPath), exam);
        Console.WriteLine(report.ToJsonString(JsonOptions));
        return 0;
    }
    if (command == "presentation-audit")
    {
        var flags = Parse(args[1..], ["--packages-root", "--output"]);
        var reportPath = Path.GetFullPath(Require(flags, "--output"));
        var audit = PresentationAudit.Inventory(RealPath(Require(flags, "--packages-root")));
        WriteJson(reportPath, audit);
        var minimum = audit["exams"]!.AsArray().Select(exam => exam!["minimum_remaining_tasks"]!.GetValue<int>()).ToArray();
        Console.WriteLine(Node(new
        {
            exams = audit["exam_count"]!.GetValue<int>(), packages = audit["package_count"]!.GetValue<int>(),
            exams_requiring_curation = minimum.Count(count => count > 0), minimum_remaining_tasks = minimum.Sum(), report = reportPath,
        }).ToJsonString());
        return 0;
    }
    if (command is "evidence-init" or "evidence-run" or "evidence-status")
    {
        var flags = command == "evidence-status" ? ["--batch-root"] : command == "evidence-init"
            ? new[] { "--batch-root", "--sources-root" } : ["--batch-root", "--sources-root", "--workers", "--no-render"];
        var evidence = Parse(args[1..], [.. flags]);
        var batch = new EvidenceBatch(Require(evidence, "--batch-root"), command == "evidence-status" ? "" : Require(evidence, "--sources-root"));
        if (command == "evidence-run")
        {
            if (!int.TryParse(evidence.GetValueOrDefault("--workers", "2"), out var workers) || workers is < 1 or > 4)
                throw new ArgumentException("--workers must be between 1 and 4");
            return await batch.Run(workers, render: !evidence.ContainsKey("--no-render"), cancellation.Token);
        }
        var status = command == "evidence-init" ? batch.Initialize() : batch.Status();
        Console.WriteLine(status.ToJsonString(JsonOptions));
        return 0;
    }
    if (command == "extract")
    {
        var extract = Parse(args[1..], ["--sources-root", "--output", "--profile", "--year", "--session", "--level", "--no-render"]);
        var selection = extract.TryGetValue("--profile", out var profile)
            ? Read<JsonObject>(profile)["source_selection"]?.AsObject() ?? throw new InvalidDataException("Missing source_selection")
            : new JsonObject { ["year"] = Require(extract, "--year"), ["session"] = Require(extract, "--session"), ["level"] = Require(extract, "--level") };
        var result = await PdfEvidence.Extract(Require(extract, "--sources-root"), selection, Require(extract, "--output"),
            render: !extract.ContainsKey("--no-render"), cancellation.Token);
        Console.WriteLine(result.ToJsonString());
        return 0;
    }
    var allowed = command switch
    {
        "audio-transcribe" => new[] { "--audio", "--output", "--source-url" },
        "audio-batch" => new[] { "--batch-root", "--sources-root", "--retry-invalid" },
        _ => throw new ArgumentException($"Unknown command {command}\n{Usage}"),
    };
    var options = Parse(args[1..], [.. allowed, "--model", "--language", "--threads", "--python"]);
    if (!int.TryParse(options.GetValueOrDefault("--threads", "6"), out var threads) || threads < 1)
        throw new ArgumentException("--threads must be positive");
    var model = options.GetValueOrDefault("--model", "base");
    if (command == "audio-transcribe" && File.Exists(model))
        model = Path.GetFullPath(model);
    else if (model.Length == 0 || model != Path.GetFileName(model) || model is "." or "..")
        throw new ArgumentException("--model must be a Whisper model name or an existing checkpoint for audio-transcribe");
    var settings = new Settings(model, options.GetValueOrDefault("--language", "pl"), threads);
    var python = options.GetValueOrDefault("--python", "python3");
    if (command == "audio-batch")
    {
        var batch = new AudioBatch(RealPath(Require(options, "--batch-root")), RealPath(Require(options, "--sources-root")),
            settings, options.ContainsKey("--retry-invalid"),
            token => StableTs.Start(python, model, threads, cachedOnly: true, token), Probe);
        return await batch.Execute(cancellation.Token);
    }

    var audio = RealPath(Require(options, "--audio"));
    var output = Path.GetFullPath(Require(options, "--output"));
    var provenanceFile = Path.ChangeExtension(output, ".provenance.json");
    var url = Require(options, "--source-url");
    if (File.Exists(output) || File.Exists(provenanceFile))
        throw new IOException("Output already exists; choose a new file");
    var hash = Digest(audio);
    var start = Stopwatch.GetTimestamp();
    await using var engine = await StableTs.Start(python, model, threads, cachedOnly: false, cancellation.Token);
    var recognition = new Recognition(await engine.Transcribe(audio, settings.Language, cancellation.Token));
    if (recognition.Result["segments"] is not JsonArray { Count: > 0 })
        throw new InvalidDataException("Recognition returned no segments");
    if (Digest(audio) != hash) throw new InvalidDataException("Original audio changed during recognition");

    var directory = Path.GetDirectoryName(output)!;
    Directory.CreateDirectory(directory);
    // Use the output directory so each final rename stays on the same filesystem.
    var attempt = Guid.NewGuid().ToString("N");
    var resultTemp = Path.Combine(directory, $".{attempt}.json");
    var provenanceTemp = Path.Combine(directory, $".{attempt}.provenance.json");
    try
    {
        WriteJson(resultTemp, recognition.Result);
        var provenance = recognition.Provenance(settings, engine, audio, url, hash, Digest(resultTemp), Stopwatch.GetElapsedTime(start));
        WriteJson(provenanceTemp, provenance);
        cancellation.Token.ThrowIfCancellationRequested();
        File.Move(resultTemp, output);
        try { File.Move(provenanceTemp, provenanceFile); }
        catch { File.Delete(output); throw; }
        Console.WriteLine(provenance.ToJsonString(JsonOptions));
        return 0;
    }
    finally
    {
        File.Delete(resultTemp);
        File.Delete(provenanceTemp);
    }
}
catch (OperationCanceledException) { return 130; }
catch (Exception error) when (error is ArgumentException or ForeignLanguageLearner.Exams.InvalidAssessmentException || AudioBatch.IsJobFailure(error))
{
    Console.Error.WriteLine($"error: {error.Message}");
    return 1;
}

static Dictionary<string, string> Parse(string[] args, HashSet<string> allowed)
{
    var options = new Dictionary<string, string>();
    for (var index = 0; index < args.Length; index++)
    {
        var option = args[index];
        if (!allowed.Contains(option) || options.ContainsKey(option)) throw new ArgumentException($"Unknown or repeated option {option}");
        if (option is "--retry-invalid" or "--no-render" or "--require-native" or "--locate-only") { options.Add(option, ""); continue; }
        if (++index == args.Length || args[index].StartsWith("--", StringComparison.Ordinal))
            throw new ArgumentException($"Supply a value for {option}");
        options.Add(option, args[index]);
    }
    return options;
}

static string Require(Dictionary<string, string> options, string key) =>
    options.TryGetValue(key, out var value) && !string.IsNullOrWhiteSpace(value)
        ? value : throw new ArgumentException($"Supply {key}");
