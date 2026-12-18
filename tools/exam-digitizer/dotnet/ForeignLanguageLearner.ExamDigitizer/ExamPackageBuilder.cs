using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static class ExamPackageBuilder
{
    public static async Task<JsonObject> Build(string profilePath, string sourceRoot, string output,
        string? audioPath, bool render, bool requireNative, CancellationToken cancellation)
    {
        output = RealPath(output);
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Output already exists; choose a new directory");
        var exam = Read<JsonObject>(profilePath);
        if (new[] { "schema_version", "revision", "sources", "provenance" }.Any(exam.ContainsKey))
            throw new InvalidDataException("Reviewed profiles must not contain generated package identity fields");
        var selection = exam["source_selection"] as JsonObject ?? throw new InvalidDataException("Missing source_selection");
        var originals = PdfEvidence.Select(sourceRoot, selection);
        var files = new Dictionary<string, JsonObject>(StringComparer.Ordinal);
        foreach (var (role, source) in originals)
        {
            var row = new JsonObject
            {
                ["id"] = role, ["url"] = source.Url, ["path"] = $"sources/{Path.GetFileName(source.Path)}",
                ["sha256"] = source.Sha256, ["bytes"] = source.Bytes, ["media_type"] = role == "audio" ? "audio/mpeg" : "application/pdf",
            };
            if (role != "audio") row["page_count"] = await PdfEvidence.Count(source.Path, cancellation);
            files.Add(role, row);
        }
        exam.Remove("source_selection");
        exam["schema_version"] = "1.1";
        exam["sources"] = new JsonArray(files.Values.ToArray());
        exam["provenance"] = new JsonObject
        {
            ["profile_sha256"] = Digest(profilePath), ["archive_url"] = PdfEvidence.Archive, ["generator"] = PdfEvidence.Generator,
        };
        exam["interactive_section_ids"] = Node(Objects(exam, "sections").Where(section => Optional(section, "status") != "source_missing")
            .Select(section => Text(section, "id")).Where(id => id is "listening" or "reading" or "grammar").ToArray());
        var examId = Text(exam, "id");
        var tasks = Objects(exam, "sections").SelectMany(section => Objects(section, "tasks")).Where(AssessmentContract.IsAssessmentTask).ToArray();
        foreach (var task in tasks) task["ai_assessment"] = AssessmentContract.Compile(task, examId);
        var audio = audioPath is null ? null : Read<JsonObject>(audioPath);
        if (audio is not null)
        {
            var binding = audio["source"]!.AsObject();
            binding["source_id"] = "audio";
            Bind(binding, files["audio"]);
            if (audio["reference_source"] is JsonObject reference && reference.Count != 0) Bind(reference, files["keys"]);
        }
        var revision = Revision(exam, audio);
        exam["revision"] = revision;
        var structure = Validate(exam);
        var presentation = PresentationAudit.Examine(exam);
        if (requireNative && Number(presentation, "tasks_requiring_curation") > 0)
            throw new InvalidDataException("Native presentation still requires curation: " + string.Join(", ",
                Objects(presentation, "tasks").Where(task => task["requires_curation"]!.GetValue<bool>()).Select(task => Text(task, "task_id"))));
        var audioSummary = audio is null ? null : ValidateAudio(audio, exam);

        var parent = Path.GetDirectoryName(output)!;
        Directory.CreateDirectory(parent);
        var stage = Path.Combine(parent, $".{Path.GetFileName(output)}-{Guid.NewGuid():N}");
        Directory.CreateDirectory(stage);
        try
        {
            foreach (var (role, original) in originals) Copy(original.Path, Inside(stage, Text(files[role], "path")));
            var evidence = Path.Combine(stage, "evidence");
            var documents = await PdfEvidence.Write(originals, evidence, render, cancellation);
            var review = CopyReview(profilePath, stage, files);
            var refs = new JsonArray(files.Values.Select(row => new JsonObject
            {
                ["source_id"] = row["id"]?.DeepClone(), ["url"] = row["url"]?.DeepClone(), ["sha256"] = row["sha256"]?.DeepClone(),
            }).ToArray());
            WriteJson(Path.Combine(stage, "exam.json"), exam);
            WriteJson(Path.Combine(stage, "ai-assessment.json"), new JsonObject
            {
                ["schema_version"] = "1.0", ["exam_id"] = examId, ["revision"] = revision, ["source_refs"] = refs.DeepClone(),
                ["contracts"] = new JsonArray(tasks.Select(task => task["ai_assessment"]!.DeepClone()).ToArray()),
                ["empty_answer_request_templates"] = new JsonArray(tasks.Select(task =>
                    AssessmentContract.BuildRequest(exam, Text(task, "id"), new JsonObject())).ToArray()),
                ["network_requests_performed"] = false,
            });
            Copy(profilePath, Path.Combine(stage, "profile.json"));
            Copy(SchemaPath, Path.Combine(stage, "exam.schema.json"));
            CopyTree(Path.Combine(AppContext.BaseDirectory, "web"), Path.Combine(stage, "web"));
            if (audioPath is not null && audio is not null)
            {
                WriteJson(Path.Combine(stage, "audio.json"), audio);
                var alignment = Path.Combine(Path.GetDirectoryName(Path.GetFullPath(audioPath))!, "evidence");
                if (Directory.Exists(alignment)) CopyTree(alignment, Path.Combine(stage, "alignment"));
            }
            var quality = new JsonObject
            {
                ["generator"] = PdfEvidence.Generator, ["exam_id"] = examId, ["revision"] = revision,
                ["status"] = audio is null ? "audio_alignment_missing" : "ready_for_local_simulation",
                ["source_archive"] = PdfEvidence.Archive, ["source_refs"] = refs.DeepClone(), ["structure"] = structure,
                ["audio"] = audioSummary, ["presentation"] = presentation,
                ["ai_contracts"] = new JsonObject { ["task_ids"] = Node(tasks.Select(task => Text(task, "id")).ToArray()), ["network_requests_performed"] = false },
                ["content_review"] = review is null ? null : new JsonObject
                {
                    ["path"] = "evidence/content-review.json", ["checks"] = review["visual_checks"]?.DeepClone() ?? new JsonArray(),
                },
                ["pdf_pages"] = documents.Sum(document => document!["pages"]!.AsArray().Count),
                ["limits"] = new JsonArray(
                    "AI grading is a stub; pending answers receive no invented score.",
                    "Audio acoustic/repetition quality is described in audio.json, not certified by positive timestamps.",
                    "Source-missing modules remain explicitly unavailable.",
                    "New exams require reviewed structure/key profiles after evidence extraction."),
            };
            WriteJson(Path.Combine(stage, "quality-report.json"), quality);
            Copy(Path.Combine(AppContext.BaseDirectory, "IMPLEMENTATION_PLAN.md"), Path.Combine(stage, "IMPLEMENTATION_PLAN.md"));
            var sourceLines = string.Join('\n', files.Values.Select(row => $"- {Text(row, "id")}: {Text(row, "url")} (SHA-256 {Text(row, "sha256")})"));
            var readme = $$"""
                # {{Text(exam, "title")}}

                Exam ID {{examId}}, schema 1.1, revision {{revision}}.
                Import exam.json and the referenced source files. artifact-manifest.json
                records sizes and SHA-256 digests, and quality-report.json records review status.
                audio.json records occurrences, and ai-assessment.json contains the source-bound
                scoring contracts. The local preview shows listening, reading and grammar.

                ## Original sources

                {{sourceLines}}

                ## Local preview

                    dotnet run --project tools/exam-digitizer/dotnet/ForeignLanguageLearner.ExamDigitizer -- serve "{{output}}" --port 8773

                Open http://127.0.0.1:8773/ and choose training or exam.
                """;
            await File.WriteAllTextAsync(Path.Combine(stage, "README.md"), readme + "\n", cancellation);
            var png = Objects(Read<JsonObject>(Path.Combine(evidence, "page-index.json")), "pages").ToDictionary(page => Text(page, "path"), page => page["source_refs"]);
            var artifacts = new JsonArray();
            foreach (var file in Directory.EnumerateFiles(stage, "*", SearchOption.AllDirectories).Order(StringComparer.Ordinal))
            {
                var relative = Path.GetRelativePath(stage, file).Replace(Path.DirectorySeparatorChar, '/');
                artifacts.Add(new JsonObject
                {
                    ["path"] = relative, ["bytes"] = new FileInfo(file).Length, ["sha256"] = Digest(file),
                    ["source_refs"] = (png.GetValueOrDefault(relative) ?? refs).DeepClone(),
                });
            }
            WriteJson(Path.Combine(stage, "artifact-manifest.json"),
                new JsonObject { ["exam_id"] = examId, ["revision"] = revision, ["source_refs"] = refs, ["artifacts"] = artifacts });
            Validate(exam, stage);
            cancellation.ThrowIfCancellationRequested();
            Directory.Move(stage, output);
            return quality;
        }
        finally
        {
            if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true);
        }
    }

    private static void Bind(JsonObject target, JsonObject source)
    {
        target["path"] = source["path"]?.DeepClone();
        target["url"] = source["url"]?.DeepClone();
    }

    private static JsonObject? CopyReview(string profile, string stage, IReadOnlyDictionary<string, JsonObject> originals)
    {
        var path = Path.ChangeExtension(profile, ".content-review.json");
        if (!File.Exists(path)) return null;
        var review = Read<JsonObject>(path);
        var reviewRoot = RealPath(Text(review, "rendered_evidence_directory"));
        foreach (var row in Objects(review, "rendered_pages"))
        {
            var name = Text(row, "path");
            var file = Inside(reviewRoot, Path.IsPathRooted(name) ? Path.GetRelativePath(reviewRoot, RealPath(name)) : name);
            var hash = Text(row, "sha256");
            if (File.Exists(file))
            {
                if (Digest(file) != hash) throw new InvalidDataException($"Content-review evidence differs: {file}");
                var target = Inside(stage, $"evidence/content-review/{Path.GetRelativePath(reviewRoot, file)}");
                if (!File.Exists(target)) Copy(file, target);
                else if (Digest(target) != hash) throw new InvalidDataException($"Content-review images collide: {target}");
                row["path"] = Path.GetRelativePath(stage, target).Replace(Path.DirectorySeparatorChar, '/');
                continue;
            }
            var reference = Objects(row, "source_refs").First();
            var relative = $"evidence/{Text(reference, "source_id")}/page-{Number(reference, "page"):000}.png";
            var regenerated = Inside(stage, relative);
            row.Remove("sha256");
            row.Remove("path");
            row["original_review_image_sha256"] = hash;
            row["historical_image_name"] = name;
            row["image_status"] = File.Exists(regenerated) ? "regenerated_from_original" : "see_original_pdf_page";
            if (File.Exists(regenerated))
            {
                row["sha256"] = Digest(regenerated);
                row["path"] = relative;
            }
        }
        review["original_review_sha256"] = Digest(path);
        review["rendered_evidence_directory"] = "evidence/content-review";
        review["full_page_index"] = "evidence/page-index.json";
        foreach (var item in Objects(review, "originals"))
        {
            var original = originals[Text(item, "source_id")];
            if (Text(original, "sha256") != Text(item, "sha256")) throw new InvalidDataException("Content review refers to a different original");
            item["original_path"] = original["path"]!.DeepClone();
            item["url"] = original["url"]!.DeepClone();
        }
        WriteJson(Path.Combine(stage, "evidence", "content-review.json"), review);
        return review;
    }

    private static void Copy(string from, string to)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(to)!);
        File.Copy(from, to);
    }

    private static void CopyTree(string from, string to)
    {
        from = RealPath(from);
        Directory.CreateDirectory(to);
        var options = new EnumerationOptions { RecurseSubdirectories = true, AttributesToSkip = FileAttributes.ReparsePoint };
        foreach (var file in Directory.EnumerateFiles(from, "*", options))
        {
            var relative = Path.GetRelativePath(from, file);
            Copy(Inside(from, relative), Inside(RealPath(to), relative));
        }
    }
}
