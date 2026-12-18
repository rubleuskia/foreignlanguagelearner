using System.Numerics;
using System.Text;
using System.Text.Json.Nodes;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static class AudioVerification
{
    private const int Rate = 8000;
    private const int Width = 8 * Rate;

    public static JsonObject Audit(string folder)
    {
        folder = RealPath(folder);
        var audioPath = Inside(folder, "audio.json");
        var evidence = Inside(folder, "evidence");
        var audio = Read<JsonObject>(audioPath);
        var reference = Read<JsonObject>(Inside(evidence, "reference.json"));
        var tasks = Objects(audio, "tasks").ToArray();
        var specifications = Objects(reference, "tasks").ToArray();
        if (tasks.Length != specifications.Length) throw new InvalidDataException("Missing listening task");
        var taskResults = new JsonArray();
        var staged = new List<(string Path, JsonObject Value)>();
        var totalWords = 0;
        var untimed = 0;
        var count = 0;
        var repeats = 0;
        var passed = 0;
        var previousEnd = 0;
        var duration = Number(audio["source"]!.AsObject(), "duration_ms");
        foreach (var (task, specification) in tasks.Zip(specifications))
        {
            var label = Text(task, "task_label");
            if (label != Text(specification, "task_label")) throw new InvalidDataException("Listening task order differs from reference");
            var expected = Number(specification, "expected_occurrences");
            var occurrences = Objects(task, "occurrences").ToArray();
            if (expected < 1 || occurrences.Length != expected) throw new InvalidDataException("Missing repeated passage");
            var taskOccurrences = new JsonArray();
            double[]? primary = null;
            foreach (var occurrence in occurrences)
            {
                var name = Text(occurrence, "id");
                var start = Number(occurrence, "start_ms");
                var end = Number(occurrence, "end_ms");
                if (start < previousEnd || end <= start || end > duration) throw new InvalidDataException("Occurrence bounds are invalid or overlap");
                previousEnd = end;
                var occurrenceDir = Inside(evidence, name);
                var alignment = Inside(occurrenceDir, "alignment.json");
                var evidenceRow = occurrence["evidence"]!.AsObject();
                if (Digest(alignment) != Text(evidenceRow, "alignment_sha256")) throw new InvalidDataException($"Changed alignment data for {name}");
                var quality = evidenceRow["quality"]!.AsObject();
                var words = Number(quality, "word_count");
                var untimedWords = Number(quality, "untimed_word_count");
                if (words <= 0 || untimedWords < 0 || untimedWords > words || quality["text_matches_reference"]?.GetValue<bool>() != true ||
                    AudioMarkup.Collapse(string.Concat(AudioMarkup.AlignedWords(Read<JsonObject>(alignment)).Select(word => Text(word, "word"))))
                    != AudioMarkup.Collapse(Text(specification, "text")))
                    throw new InvalidDataException($"Official text or validation evidence differs for {name}");
                totalWords += words;
                untimed += untimedWords;
                count++;
                var report = new JsonObject
                {
                    ["id"] = name, ["start_ms"] = start, ["end_ms"] = end, ["official_text_matches"] = true, ["word_count"] = words,
                    ["untimed_word_count"] = untimedWords, ["untimed_percentage"] = Percentage(untimedWords, words),
                    ["start_anchor_score"] = evidenceRow["start_anchor"]?["score"]?.DeepClone(),
                    ["end_anchor_score"] = evidenceRow["end_anchor"]?["score"]?.DeepClone(),
                };
                var provenancePath = Inside(occurrenceDir, "provenance.json");
                var proof = Read<JsonObject>(provenancePath);
                proof["reference_source"] = audio["reference_source"]?.DeepClone();
                proof["generated_artifacts"] = new JsonArray(Directory.EnumerateFiles(occurrenceDir).Order(StringComparer.Ordinal)
                    .Where(file => file != provenancePath).Select(file => new JsonObject
                    {
                        ["path"] = $"alignment/{name}/{Path.GetFileName(file)}", ["sha256"] = Digest(file),
                    }).ToArray());
                staged.Add((provenancePath, proof));
                if (occurrences.Length > 1)
                {
                    var clip = Inside(folder, $"work/{name}.wav");
                    if (Digest(clip) != evidenceRow["clip"]?["derived_clip_sha256"]?.ToString()) throw new InvalidDataException($"Changed repeat clip for {name}");
                    var wave = ReadWave(clip);
                    if (primary is null) primary = wave;
                    else
                    {
                        var compared = Compare(primary, wave);
                        repeats++;
                        if (Text(compared, "status") == "passed") passed++;
                        var first = Number(occurrences[0], "start_ms");
                        foreach (var probe in Objects(compared, "probes"))
                        {
                            var primaryTime = first + Number(probe, "primary_local_start_ms");
                            var repeatTime = start + Number(probe, "repeat_local_start_ms");
                            probe["primary_original_start_ms"] = primaryTime;
                            probe["repeat_original_start_ms"] = repeatTime;
                            probe["repeat_offset_ms"] = repeatTime - primaryTime;
                        }
                        report["repeat_waveform"] = compared;
                        evidenceRow["repeat_waveform"] = compared.DeepClone();
                    }
                }
                taskOccurrences.Add(report);
            }
            taskResults.Add(new JsonObject
            {
                ["task_label"] = label, ["source_refs"] = task["source_refs"]?.DeepClone(), ["expected_occurrences"] = expected,
                ["observed_occurrences"] = occurrences.Length, ["occurrences"] = taskOccurrences,
            });
            var text = Inside(evidence, $"task-{label}.txt");
            staged.Add((Path.ChangeExtension(text, ".provenance.json"), new JsonObject
            {
                ["source"] = audio["reference_source"]?.DeepClone(), ["source_refs"] = task["source_refs"]?.DeepClone(),
                ["artifact_path"] = $"alignment/{Path.GetFileName(text)}", ["artifact_sha256"] = Digest(text),
                ["text_corrections"] = specification["text_corrections"]?.DeepClone() ?? new JsonArray(),
                ["note"] = "Speaker labels, item numbers and PDF decoration are excluded from forced-alignment input.",
            }));
        }
        if (totalWords == 0) throw new InvalidDataException("No aligned words to verify");
        var summary = new JsonObject
        {
            ["task_count"] = tasks.Length, ["occurrence_count"] = count, ["all_official_text_matches"] = true, ["all_bounds_valid"] = true,
            ["no_overlaps"] = true, ["word_count"] = totalWords, ["untimed_word_count"] = untimed, ["untimed_percentage"] = Percentage(untimed, totalWords),
            ["repeated_passages_checked"] = repeats, ["repeated_passages_waveform_passed"] = passed,
        };
        var reportPath = Inside(evidence, "verification.json");
        foreach (var (path, value) in staged) WriteJson(path, value);
        WriteJson(reportPath, new JsonObject
        {
            ["schema_version"] = 1, ["source"] = audio["source"]?.DeepClone(), ["reference_source"] = audio["reference_source"]?.DeepClone(),
            ["review_status"] = "requires_listening_review", ["human_listening_review_performed"] = false,
            ["summary"] = summary, ["tasks"] = taskResults,
            ["method"] = new JsonObject
            {
                ["repeat_probes_per_passage"] = 2, ["probe_duration_ms"] = 8000, ["minimum_waveform_correlation"] = 0.98,
                ["maximum_repeat_offset_drift_ms"] = 25,
                ["search_normalization"] = "ASR anchors only: lowercase and diacritic folding; official text retained.",
            },
        });
        var metadata = audio["report"]!.AsObject();
        metadata["verification_path"] = "alignment/verification.json";
        metadata["verification_sha256"] = Digest(reportPath);
        metadata["quality_summary"] = summary.DeepClone();
        WriteJson(audioPath, audio);
        return summary;
    }

    internal static JsonObject Compare(double[] primary, double[] repeated)
    {
        var duration = Math.Min(primary.Length, repeated.Length) / (double)Rate;
        if (duration < 23)
            return new JsonObject
            {
                ["status"] = "requires_review", ["probes"] = new JsonArray(), ["offset_consistent_within_25ms"] = false,
                ["reason"] = "insufficient_common_duration_for_two_independent_probes",
            };
        var first = WaveformProbe(primary, repeated, 3);
        var last = WaveformProbe(primary, repeated, duration - 12);
        var agrees = Math.Abs(Offset(first) - Offset(last)) <= 25;
        var good = agrees && Math.Min(first["correlation"]!.GetValue<double>(), last["correlation"]!.GetValue<double>()) >= 0.98;
        return new JsonObject
        {
            ["status"] = good ? "passed" : "requires_review", ["probes"] = new JsonArray(first, last), ["offset_consistent_within_25ms"] = agrees,
        };
    }

    private static JsonObject WaveformProbe(double[] primary, double[] repeated, double position)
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
        return new JsonObject
        {
            ["correlation"] = denominator > 0 ? Math.Round(product / denominator, 8) : 0,
            ["primary_local_start_ms"] = AudioAnchors.Milliseconds(start / (double)Rate),
            ["repeat_local_start_ms"] = AudioAnchors.Milliseconds((searchStart + best) / (double)Rate), ["duration_ms"] = 8000,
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

    private static int Offset(JsonObject probe) => Number(probe, "repeat_local_start_ms") - Number(probe, "primary_local_start_ms");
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
}
