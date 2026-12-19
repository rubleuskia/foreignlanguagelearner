using System.Numerics;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static class AudioVerification
{
    private const int Rate = 8000;
    private const int Width = 8 * Rate;

    public static VerificationSummary Audit(string folder)
    {
        folder = RealPath(folder);
        var audioPath = Inside(folder, "audio.json");
        var evidence = Inside(folder, "evidence");
        var audio = Read<AudioDocumentView>(audioPath);
        // audio.json and the occurrence provenance files may carry reviewer edits (extra fields, another field order). Verification
        // only adds its results to them, so they are rewritten as open documents: every other field stays as and where it was.
        var document = Read<JsonObject>(audioPath);
        var documentTasks = Members(document, "tasks");
        var reference = Read<ListeningReference>(Inside(evidence, "reference.json"));
        var tasks = audio.Tasks;
        var specifications = reference.TaskList;
        if (tasks.Count != specifications.Count) throw new InvalidDataException("Missing listening task");
        var taskResults = new List<VerifiedTask>();
        var staged = new List<(string Path, object Value)>();
        var totalWords = 0;
        var untimed = 0;
        var count = 0;
        var repeats = 0;
        var passed = 0;
        var previousEnd = 0;
        var duration = audio.DurationMs;
        var referenceSource = ExamJson.OrNull(audio.ReferenceSource);
        foreach (var ((task, specification), taskIndex) in tasks.Zip(specifications).Select((pair, index) => (pair, index)))
        {
            var documentOccurrences = Members(documentTasks[taskIndex], "occurrences");
            var label = task.TaskLabel;
            if (label != specification.Label) throw new InvalidDataException("Listening task order differs from reference");
            var expected = specification.Expected;
            var occurrences = task.Occurrences;
            if (expected < 1 || occurrences.Count != expected) throw new InvalidDataException("Missing repeated passage");
            var taskOccurrences = new List<VerifiedOccurrence>();
            double[]? primary = null;
            foreach (var (occurrence, occurrenceIndex) in occurrences.Select((value, index) => (value, index)))
            {
                var name = occurrence.Id;
                var start = occurrence.StartMs;
                var end = occurrence.EndMs;
                if (start < previousEnd || end <= start || end > duration) throw new InvalidDataException("Occurrence bounds are invalid or overlap");
                previousEnd = end;
                var occurrenceDir = Inside(evidence, name);
                var alignment = Inside(occurrenceDir, "alignment.json");
                var evidenceRow = occurrence.Evidence;
                if (Digest(alignment) != ReferenceTask.Required(evidenceRow.AlignmentSha256, "alignment_sha256"))
                    throw new InvalidDataException($"Changed alignment data for {name}");
                var quality = evidenceRow.Quality ?? throw new InvalidDataException("Missing exam field quality");
                var words = quality.WordCount;
                var untimedWords = quality.UntimedWordCount;
                if (words <= 0 || untimedWords < 0 || untimedWords > words || !quality.TextMatchesReference ||
                    AudioMarkup.Collapse(string.Concat(AudioMarkup.AlignedWords(alignment).Select(word => word.Text)))
                    != AudioMarkup.Collapse(ReferenceTask.Required(specification.Text, "text")))
                    throw new InvalidDataException($"Official text or validation evidence differs for {name}");
                totalWords += words;
                untimed += untimedWords;
                count++;
                var report = new VerifiedOccurrence
                {
                    Id = name, StartMs = start, EndMs = end, WordCount = words, UntimedWordCount = untimedWords,
                    UntimedPercentage = Percentage(untimedWords, words),
                    StartAnchorScore = evidenceRow.StartAnchor?.Score, EndAnchorScore = evidenceRow.EndAnchor?.Score,
                };
                var provenancePath = Inside(occurrenceDir, "provenance.json");
                var proof = Read<JsonObject>(provenancePath);
                proof["reference_source"] = Node(referenceSource);
                proof["generated_artifacts"] = Node(Directory.EnumerateFiles(occurrenceDir).Order(StringComparer.Ordinal)
                    .Where(file => file != provenancePath)
                    .Select(file => new GeneratedArtifact($"alignment/{name}/{Path.GetFileName(file)}", Digest(file))).ToArray());
                staged.Add((provenancePath, proof));
                if (occurrences.Count > 1)
                {
                    var clip = Inside(folder, $"work/{name}.wav");
                    if (Digest(clip) != evidenceRow.Clip?.DerivedClipSha256) throw new InvalidDataException($"Changed repeat clip for {name}");
                    var wave = ReadWave(clip);
                    if (primary is null) primary = wave;
                    else
                    {
                        var compared = Compare(primary, wave);
                        repeats++;
                        if (compared.Status == "passed") passed++;
                        var first = occurrences[0].StartMs;
                        compared = compared with
                        {
                            Probes = compared.Probes.Select(probe =>
                            {
                                var primaryTime = first + probe.PrimaryLocalStartMs;
                                var repeatTime = start + probe.RepeatLocalStartMs;
                                return probe with
                                {
                                    PrimaryOriginalStartMs = primaryTime, RepeatOriginalStartMs = repeatTime, RepeatOffsetMs = repeatTime - primaryTime,
                                };
                            }).ToArray(),
                        };
                        report = report with { RepeatWaveform = compared };
                        documentOccurrences[occurrenceIndex]["evidence"]!.AsObject()["repeat_waveform"] = Node(compared);
                    }
                }
                taskOccurrences.Add(report);
            }
            taskResults.Add(new VerifiedTask(label, ExamJson.OrNull(Present(task.SourceRefs)), expected, occurrences.Count, taskOccurrences));
            var text = Inside(evidence, $"task-{label}.txt");
            staged.Add((Path.ChangeExtension(text, ".provenance.json"), new TaskTextProvenance(
                referenceSource, ExamJson.OrNull(Present(task.SourceRefs)), $"alignment/{Path.GetFileName(text)}", Digest(text),
                specification.TextCorrections ?? EmptyArray)));
        }
        if (totalWords == 0) throw new InvalidDataException("No aligned words to verify");
        var summary = new VerificationSummary
        {
            TaskCount = tasks.Count, OccurrenceCount = count, WordCount = totalWords, UntimedWordCount = untimed,
            UntimedPercentage = Percentage(untimed, totalWords), RepeatedPassagesChecked = repeats, RepeatedPassagesWaveformPassed = passed,
        };
        var reportPath = Inside(evidence, "verification.json");
        foreach (var (path, value) in staged) ExamJson.Write(path, value);
        ExamJson.Write(reportPath, new VerificationReport
        {
            Source = ExamJson.OrNull(audio.Source), ReferenceSource = referenceSource, Summary = summary, Tasks = taskResults,
        });
        var details = document["report"]!.AsObject();
        details["verification_path"] = "alignment/verification.json";
        details["verification_sha256"] = Digest(reportPath);
        details["quality_summary"] = Node(summary);
        WriteJson(audioPath, document);
        return summary;
    }

    private static readonly JsonElement EmptyArray = JsonSerializer.SerializeToElement(Array.Empty<object>());

    private static JsonElement? Present(JsonElement value) => value.ValueKind == JsonValueKind.Undefined ? null : value;

    internal static WaveformComparison Compare(double[] primary, double[] repeated)
    {
        var duration = Math.Min(primary.Length, repeated.Length) / (double)Rate;
        if (duration < 23)
            return new WaveformComparison
            {
                Status = "requires_review", Probes = [], OffsetConsistentWithin25ms = false,
                Reason = "insufficient_common_duration_for_two_independent_probes",
            };
        var first = WaveformProbe(primary, repeated, 3);
        var last = WaveformProbe(primary, repeated, duration - 12);
        var agrees = Math.Abs(Offset(first) - Offset(last)) <= 25;
        var good = agrees && Math.Min(first.Correlation, last.Correlation) >= 0.98;
        return new WaveformComparison { Status = good ? "passed" : "requires_review", Probes = [first, last], OffsetConsistentWithin25ms = agrees };
    }

    private static WaveformProbe WaveformProbe(double[] primary, double[] repeated, double position)
    {
        var start = (int)Math.Round(position * Rate);
        var searchStart = Math.Max(0, start - 2 * Rate);
        var searchEnd = Math.Min(repeated.Length, start + Width + 2 * Rate);
        var search = repeated[searchStart..searchEnd];
        var template = primary.AsSpan(start, Width).ToArray();
        var best = BestOffset(search, template);
        var observed = search.AsSpan(best, Width).ToArray();
        var leftMean = template.Average();
        var rightMean = observed.Average();
        double product = 0, leftEnergy = 0, rightEnergy = 0;
        for (var index = 0; index < template.Length; index++)
        {
            var left = template[index] - leftMean;
            var right = observed[index] - rightMean;
            product += left * right;
            leftEnergy += left * left;
            rightEnergy += right * right;
        }
        var denominator = Math.Sqrt(leftEnergy * rightEnergy);
        return new WaveformProbe
        {
            Correlation = denominator > 0 ? Math.Round(product / denominator, 8) : 0,
            PrimaryLocalStartMs = AudioAnchors.Milliseconds(start / (double)Rate),
            RepeatLocalStartMs = AudioAnchors.Milliseconds((searchStart + best) / (double)Rate), DurationMs = 8000,
        };
    }

    private static int BestOffset(double[] search, double[] template)
    {
        var size = 1;
        while (size < search.Length + template.Length - 1) size *= 2;
        var left = new Complex[size];
        var right = new Complex[size];
        for (var index = 0; index < search.Length; index++) left[index] = search[index];
        for (var index = 0; index < template.Length; index++) right[index] = template[template.Length - 1 - index];
        Transform(left, inverse: false);
        Transform(right, inverse: false);
        for (var index = 0; index < size; index++) left[index] *= right[index];
        Transform(left, inverse: true);
        var strongest = template.Length - 1;
        for (var index = strongest + 1; index < search.Length; index++)
            if (left[index].Real > left[strongest].Real) strongest = index;
        return strongest - template.Length + 1;
    }

    private static void Transform(Complex[] data, bool inverse)
    {
        for (int index = 1, reversed = 0; index < data.Length; index++)
        {
            var bit = data.Length >> 1;
            while ((reversed & bit) != 0) { reversed ^= bit; bit >>= 1; }
            reversed ^= bit;
            if (index < reversed) (data[index], data[reversed]) = (data[reversed], data[index]);
        }
        for (var width = 2; width <= data.Length; width *= 2)
        {
            var half = width / 2;
            var rotation = Complex.FromPolarCoordinates(1, (inverse ? 2 : -2) * Math.PI / width);
            for (var start = 0; start < data.Length; start += width)
            {
                var factor = Complex.One;
                for (var index = 0; index < half; index++)
                {
                    var left = data[start + index];
                    var right = data[start + index + half] * factor;
                    data[start + index] = left + right;
                    data[start + index + half] = left - right;
                    factor *= rotation;
                }
            }
        }
    }

    private static int Offset(WaveformProbe probe) => probe.RepeatLocalStartMs - probe.PrimaryLocalStartMs;
    private static double Percentage(int count, int total) => Math.Round(100d * count / total, 3);

    private static double[] ReadWave(string path)
    {
        using var file = File.OpenRead(path);
        using var stream = new BinaryReader(file, Encoding.ASCII);
        if (Name() != "RIFF") throw new InvalidDataException("Expected a RIFF wave");
        _ = stream.ReadUInt32();
        if (Name() != "WAVE") throw new InvalidDataException("Expected WAVE audio");
        var format = false;
        while (file.Position <= file.Length - 8)
        {
            var name = Name();
            var size = stream.ReadUInt32();
            var end = file.Position + size;
            if (end > file.Length) throw new InvalidDataException("Invalid WAVE chunk size");
            if (name == "fmt " && size >= 16)
            {
                var encoding = stream.ReadUInt16();
                var channels = stream.ReadUInt16();
                var rate = stream.ReadUInt32();
                _ = stream.ReadUInt32();
                _ = stream.ReadUInt16();
                var bits = stream.ReadUInt16();
                format = encoding == 1 && channels == 1 && rate == 16000 && bits == 16;
            }
            if (name == "data")
            {
                if (!format) throw new InvalidDataException("Expected mono PCM16 at 16 kHz");
                var samples = new double[(size + 2) / 4];
                for (var index = 0; index < samples.Length; index++)
                {
                    samples[index] = stream.ReadInt16();
                    if (file.Position <= end - 2) _ = stream.ReadInt16();
                }
                return samples;
            }
            file.Position = end + (size & 1);
        }
        throw new InvalidDataException("No WAVE audio samples");

        string Name() => Encoding.ASCII.GetString(stream.ReadBytes(4));
    }

    /// <summary>The objects of a list in the open document that verification extends in place; anything but a list is empty.</summary>
    private static JsonObject[] Members(JsonObject document, string field) => (document[field] as JsonArray ?? []).Select(value => value!.AsObject()).ToArray();
}
