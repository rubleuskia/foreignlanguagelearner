using ForeignLanguageLearner.Alignment;
using System.Globalization;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.ExamDigitizer.AudioAnchors;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static class AudioMarkup
{
    public static async Task<JsonObject> Run(string referencePath, string audio, string transcriptionPath, string output,
        string alignerPath, string python, string model, bool locateOnly, CancellationToken cancellation)
    {
        output = RealPath(output);
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Alignment output already exists");
        var aligner = RealPath(alignerPath);
        if (!File.Exists(aligner)) throw new IOException($"Missing existing aligner: {aligner}");
        var reference = Read<JsonObject>(referencePath);
        var original = reference["audio"]!.AsObject();
        var hash = Digest(audio);
        if (Text(original, "sha256") != hash) throw new InvalidDataException("Original audio hash differs from reference");
        var provenancePath = Path.ChangeExtension(transcriptionPath, ".provenance.json");
        var provenance = Read<JsonObject>(provenancePath);
        var transcriptHash = Digest(transcriptionPath);
        if (Text(provenance, "audio_sha256") != hash || Text(provenance, "transcription_sha256") != transcriptHash)
            throw new InvalidDataException("Cached transcription is not bound to this original MP3");
        var transcription = Read<JsonObject>(transcriptionPath);
        var duration = Milliseconds(await Probe(audio, cancellation));
        var tasks = Locate(reference, transcription, duration);
        var parent = Path.GetDirectoryName(output)!;
        var stage = Path.Combine(parent, $".audio-markup-{Guid.NewGuid():N}");
        var evidence = Directory.CreateDirectory(Path.Combine(stage, "evidence")).FullName;
        try
        {
            if (!locateOnly) await Align(reference, tasks, audio, evidence, aligner, python, model, duration, cancellation);
            if (Digest(audio) != hash || Digest(transcriptionPath) != transcriptHash)
                throw new InvalidDataException("An input changed during audio evidence extraction");
            var source = original.DeepClone().AsObject();
            source["duration_ms"] = duration;
            var details = new JsonObject
            {
                ["task_count"] = tasks.Count, ["occurrence_count"] = tasks.Sum(task => task!["occurrences"]!.AsArray().Count),
                ["aligner"] = alignerPath, ["aligner_sha256"] = Digest(aligner), ["forced_alignment_executed"] = !locateOnly,
                ["rough_transcription_sha256"] = transcriptHash, ["reference_sha256"] = Digest(referencePath),
                ["human_listening_review_performed"] = false,
                ["limits"] = new JsonArray("ASR/forced-alignment timing is a machine-generated proposal.",
                    "Published text omits spoken instructions and repeat announcements.", "Occurrence ranges include examples and embedded pauses.",
                    "Original full MP3 remains the exam-mode source of truth."),
            };
            WriteJson(Path.Combine(stage, "audio.json"), new JsonObject
            {
                ["schema_version"] = 1, ["exam_id"] = reference["exam_id"]?.DeepClone(),
                ["source"] = source, ["reference_source"] = reference["transcript"]?.DeepClone(),
                ["timestamp_unit"] = "milliseconds_relative_to_original_audio", ["review_status"] = "requires_listening_review",
                ["tasks"] = tasks, ["report"] = details,
            });
            WriteJson(Path.Combine(evidence, "reference.json"), reference);
            WriteJson(Path.Combine(evidence, "transcription.provenance.json"), provenance);
            WriteJson(Path.Combine(evidence, "rough-transcription.json"), transcription);
            cancellation.ThrowIfCancellationRequested();
            Directory.Move(stage, output);
            return details;
        }
        finally { if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true); }
    }

    private static async Task Align(JsonObject reference, JsonArray tasks, string audio, string evidence, string aligner, string python,
        string model, int duration, CancellationToken cancellation)
    {
        var settings = new AlignmentSettings("pl", model, Guided: true, AllowUntimed: true);
        await using var inference = await AlignmentInference.Start(settings, false, cancellation, pythonExecutable: python, scriptPath: aligner);
        var work = Directory.CreateDirectory(Path.Combine(Path.GetDirectoryName(evidence)!, "work")).FullName;
        foreach (var (task, specification) in tasks.Select(task => task!.AsObject()).Zip(Objects(reference, "tasks")))
        {
            var text = Text(specification, "text");
            var textPath = Inside(evidence, $"task-{Text(task, "task_label")}.txt");
            await File.WriteAllTextAsync(textPath, text + "\n", cancellation);
            foreach (var occurrence in Objects(task, "occurrences"))
            {
                var name = Text(occurrence, "id");
                var start = Number(occurrence, "start_ms");
                var end = Number(occurrence, "end_ms");
                var clip = Inside(work, $"{name}.wav");
                await PdfEvidence.Run("ffmpeg", ["-hide_banner", "-loglevel", "error", "-nostdin", "-ss", Seconds(start),
                    "-i", audio, "-t", Seconds(end - start), "-ac", "1", "-ar", "16000", clip], cancellation);
                var result = Inside(evidence, name);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                timeout.CancelAfter(TimeSpan.FromMinutes(60));
                var normalized = BookTimings.Clean(text);
                var raw = await inference.Align(clip, normalized, settings, timeout.Token);
                AlignmentPipeline.WriteOutput(result, normalized, raw, settings);
                var path = Inside(result, "alignment.json");
                var data = Read<JsonObject>(path);
                var words = AlignedWords(data);
                if (words.Length == 0) throw new InvalidDataException("Alignment contains no words");
                var timed = words.Where(word => ReadTime(word, "end") > ReadTime(word, "start")).ToArray();
                if (timed.Length == 0) throw new InvalidDataException($"No positive word durations for {name}");
                var equal = Collapse(string.Concat(words.Select(word => Text(word, "word")))) == Collapse(text);
                if (!equal) throw new InvalidDataException($"Aligned reference text mismatch: {name}");
                var proof = occurrence["evidence"]!.AsObject();
                proof["alignment_path"] = $"alignment/{name}/alignment.json";
                proof["alignment_sha256"] = Digest(path);
                proof["clip"] = new JsonObject
                {
                    ["derived_clip_sha256"] = Digest(clip), ["original_source_id"] = "audio",
                    ["original_source_sha256"] = reference["audio"]!["sha256"]!.DeepClone(), ["original_start_ms"] = start, ["original_end_ms"] = end,
                };
                proof["quality"] = new JsonObject
                {
                    ["word_count"] = words.Length, ["untimed_word_count"] = data["untimed_words"]?.AsArray().Count ?? 0,
                    ["requires_review"] = data["requires_review"]?.GetValue<bool>() ?? false, ["text_matches_reference"] = true,
                    ["positive_word_fraction"] = timed.Length / (double)words.Length,
                };
                occurrence["aligned_speech_start_ms"] = start + Milliseconds(ReadTime(timed[0], "start"));
                occurrence["aligned_speech_end_ms"] = Math.Min(duration, start + Milliseconds(ReadTime(timed[^1], "end")));
                WriteJson(Inside(result, "provenance.json"), new JsonObject
                {
                    ["original_source"] = reference["audio"]!.DeepClone(), ["source_refs"] = task["source_refs"]?.DeepClone(),
                    ["original_interval_ms"] = new JsonArray(start, end), ["reference_sha256"] = Digest(textPath),
                    ["timestamp_coordinates"] = "alignment word times are clip-relative seconds; add original_interval_ms[0] for original MP3 milliseconds",
                });
            }
        }
    }

    internal static JsonObject[] AlignedWords(JsonObject alignment) =>
        Objects(alignment["alignment"]!.AsObject(), "segments").SelectMany(segment => Objects(segment, "words")).ToArray();

    internal static string Collapse(string value) =>
        string.Join(' ', value.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));

    private static string Seconds(int milliseconds) => (milliseconds / 1000d).ToString("F3", CultureInfo.InvariantCulture);
}
