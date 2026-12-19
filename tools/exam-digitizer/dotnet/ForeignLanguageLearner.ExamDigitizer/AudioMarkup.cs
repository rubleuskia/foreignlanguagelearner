using ForeignLanguageLearner.Alignment;
using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.ExamDigitizer.AudioAnchors;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static class AudioMarkup
{
    private static readonly string[] Limits =
    [
        "ASR/forced-alignment timing is a machine-generated proposal.", "Published text omits spoken instructions and repeat announcements.",
        "Occurrence ranges include examples and embedded pauses.", "Original full MP3 remains the exam-mode source of truth.",
    ];

    public static async Task<AudioReport> Run(string referencePath, string audio, string transcriptionPath, string output,
        string alignerPath, string python, string model, bool locateOnly, CancellationToken cancellation)
    {
        output = RealPath(output);
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Alignment output already exists");
        var aligner = RealPath(alignerPath);
        if (!File.Exists(aligner)) throw new IOException($"Missing existing aligner: {aligner}");
        var reference = ListeningReference.Load(referencePath);
        var original = reference.Audio is { ValueKind: JsonValueKind.Object } audioIdentity ? audioIdentity : throw new InvalidDataException("Missing exam field audio");
        var hash = Digest(audio);
        if (reference.AudioSha256 != hash) throw new InvalidDataException("Original audio hash differs from reference");
        var provenancePath = Path.ChangeExtension(transcriptionPath, ".provenance.json");
        // The transcription and its provenance are copied verbatim into the evidence; only their binding fields are read.
        var provenance = Read<JsonElement>(provenancePath);
        var binding = provenance.Deserialize<ProvenanceBinding>(JsonOptions)!;
        var transcriptHash = Digest(transcriptionPath);
        if (ReferenceTask.Required(binding.AudioSha256, "audio_sha256") != hash ||
            ReferenceTask.Required(binding.TranscriptionSha256, "transcription_sha256") != transcriptHash)
            throw new InvalidDataException("Cached transcription is not bound to this original MP3");
        var transcription = Read<JsonElement>(transcriptionPath);
        var duration = Milliseconds(await Probe(audio, cancellation));
        var tasks = Locate(reference, transcription.Deserialize<WordSegments>(JsonOptions)!, duration);
        var parent = Path.GetDirectoryName(output)!;
        var stage = Path.Combine(parent, $".audio-markup-{Guid.NewGuid():N}");
        var evidence = Directory.CreateDirectory(Path.Combine(stage, "evidence")).FullName;
        try
        {
            if (!locateOnly) tasks = await Align(reference, tasks, audio, evidence, aligner, python, model, duration, cancellation);
            if (Digest(audio) != hash || Digest(transcriptionPath) != transcriptHash)
                throw new InvalidDataException("An input changed during audio evidence extraction");
            var details = new AudioReport
            {
                TaskCount = tasks.Count, OccurrenceCount = tasks.Sum(task => task.Occurrences.Count),
                Aligner = alignerPath, AlignerSha256 = Digest(aligner), ForcedAlignmentExecuted = !locateOnly,
                RoughTranscriptionSha256 = transcriptHash, ReferenceSha256 = Digest(referencePath),
                HumanListeningReviewPerformed = false, Limits = Limits,
            };
            ExamJson.Write(Path.Combine(stage, "audio.json"), new AudioDocument
            {
                ExamId = ExamJson.OrNull(reference.ExamId), Source = WithDuration(original, duration),
                ReferenceSource = ExamJson.OrNull(reference.Transcript), Tasks = tasks, Report = details,
            });
            ExamJson.Write(Path.Combine(evidence, "reference.json"), reference.Raw);
            ExamJson.Write(Path.Combine(evidence, "transcription.provenance.json"), provenance);
            ExamJson.Write(Path.Combine(evidence, "rough-transcription.json"), transcription);
            cancellation.ThrowIfCancellationRequested();
            Directory.Move(stage, output);
            return details;
        }
        finally { if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true); }
    }

    /// <summary>The reference's audio identity is an open, curator-written object that <c>audio.json</c> carries unchanged;
    /// the only field the digitizer adds is the measured duration.</summary>
    private static JsonElement WithDuration(JsonElement identity, int duration)
    {
        var source = JsonObject.Create(identity)!.DeepClone().AsObject();
        source["duration_ms"] = duration;
        return JsonSerializer.SerializeToElement(source, JsonOptions);
    }

    private static async Task<IReadOnlyList<AudioTask>> Align(ListeningReference reference, IReadOnlyList<AudioTask> tasks, string audio,
        string evidence, string aligner, string python, string model, int duration, CancellationToken cancellation)
    {
        var settings = new AlignmentSettings("pl", model, Guided: true, AllowUntimed: true);
        await using var inference = await AlignmentInference.Start(settings, false, cancellation, pythonExecutable: python, scriptPath: aligner);
        var work = Directory.CreateDirectory(Path.Combine(Path.GetDirectoryName(evidence)!, "work")).FullName;
        var aligned = new List<AudioTask>();
        foreach (var (task, specification) in tasks.Zip(reference.TaskList))
        {
            var text = ReferenceTask.Required(specification.Text, "text");
            var textPath = Inside(evidence, $"task-{task.TaskLabel}.txt");
            await File.WriteAllTextAsync(textPath, text + "\n", cancellation);
            var occurrences = new List<AudioOccurrence>();
            foreach (var occurrence in task.Occurrences)
            {
                var name = occurrence.Id;
                var start = occurrence.StartMs;
                var end = occurrence.EndMs;
                var clip = Inside(work, $"{name}.wav");
                await PdfEvidence.Run("ffmpeg", ["-hide_banner", "-loglevel", "error", "-nostdin", "-ss", Seconds(start),
                    "-i", audio, "-t", Seconds(end - start), "-ac", "1", "-ar", "16000", clip], cancellation);
                var result = Inside(evidence, name);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellation);
                timeout.CancelAfter(TimeSpan.FromMinutes(60));
                var normalized = BookTimings.Clean(text);
                var raw = await inference.Align(clip, normalized, settings, timeout.Token);
                AlignmentPipeline.Write(result, normalized, raw, settings);
                var path = Inside(result, "alignment.json");
                var data = Read<AlignmentReport>(path);
                var words = data.Alignment.Words.ToArray();
                if (words.Length == 0) throw new InvalidDataException("Alignment contains no words");
                var timed = words.Where(word => word.Time("end") > word.Time("start")).ToArray();
                if (timed.Length == 0) throw new InvalidDataException($"No positive word durations for {name}");
                var equal = Collapse(string.Concat(words.Select(word => word.Text))) == Collapse(text);
                if (!equal) throw new InvalidDataException($"Aligned reference text mismatch: {name}");
                occurrences.Add(occurrence with
                {
                    Evidence = occurrence.Evidence with
                    {
                        AlignmentPath = $"alignment/{name}/alignment.json", AlignmentSha256 = Digest(path),
                        Clip = new ClipEvidence
                        {
                            DerivedClipSha256 = Digest(clip), OriginalSourceId = "audio", OriginalSourceSha256 = reference.AudioSha256,
                            OriginalStartMs = start, OriginalEndMs = end,
                        },
                        Quality = new OccurrenceQuality(words.Length, data.UntimedWords?.Count ?? 0, data.RequiresReview ?? false, true,
                            timed.Length / (double)words.Length),
                    },
                    AlignedSpeechStartMs = start + Milliseconds(timed[0].Time("start")),
                    AlignedSpeechEndMs = Math.Min(duration, start + Milliseconds(timed[^1].Time("end"))),
                });
                ExamJson.Write(Inside(result, "provenance.json"), new OccurrenceProvenance
                {
                    OriginalSource = reference.Audio!.Value, SourceRefs = task.SourceRefs, OriginalIntervalMs = [start, end],
                    ReferenceSha256 = Digest(textPath),
                    TimestampCoordinates = "alignment word times are clip-relative seconds; add original_interval_ms[0] for original MP3 milliseconds",
                });
            }
            aligned.Add(task with { Occurrences = occurrences });
        }
        return aligned;
    }

    internal static RecognitionWord[] AlignedWords(string alignment) => Read<AlignmentReport>(alignment).Alignment.Words.ToArray();

    internal static string Collapse(string value) =>
        string.Join(' ', value.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries));

    private static string Seconds(int milliseconds) => (milliseconds / 1000d).ToString("F3", CultureInfo.InvariantCulture);
}
