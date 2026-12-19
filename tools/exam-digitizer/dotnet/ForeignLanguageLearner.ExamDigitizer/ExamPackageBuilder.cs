using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Packages;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.Exams.Packages.PackageField;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;

namespace ForeignLanguageLearner.ExamDigitizer;

/// <summary>
/// The completed package documents of a reviewed profile. <see cref="Exam"/> and <see cref="Audio"/> are the profile's and the
/// alignment's own JSON documents, completed in place (their schemas belong to <c>ForeignLanguageLearner.Exams.Packages</c> and
/// every field this tool does not set is kept as authored); the revision is the fingerprint of their canonical JSON.
/// </summary>
internal sealed record PackageDocuments(
    JsonObject Exam, JsonObject? Audio, string ExamId, string Revision, IReadOnlyDictionary<string, ExamSource> Originals,
    IReadOnlyDictionary<string, ExamSourceFile> Files, IReadOnlyList<AssessedTask> AssessedTasks);

/// <summary>An AI-assessed task and its compiled contract (embedded in the task as <c>ai_assessment</c>).</summary>
internal sealed record AssessedTask(string TaskId, AssessmentContractDocument Contract);

/// <summary>What the package's checks found: structure, presentation and (with audio) the alignment summary.</summary>
internal sealed record PackageChecks(ExamValidationReport Structure, PresentationReport Presentation, AudioValidationReport? Audio);

internal static class ExamPackageBuilder
{
    /// <summary>Builds a package from a reviewed profile: completes its documents, checks them and writes the package.</summary>
    public static async Task<PackageQualityReport> Build(string profilePath, string sourceRoot, string output,
        string? audioPath, bool render, bool requireNative, CancellationToken cancellation)
    {
        output = RealPath(output);
        if (Directory.Exists(output) || File.Exists(output)) throw new IOException("Output already exists; choose a new directory");
        var documents = await PackageDocumentsBuilder.Build(profilePath, sourceRoot, audioPath, cancellation);
        var checks = Check(documents, requireNative);
        return await PackageWriter.Write(documents, checks, profilePath, output, audioPath, render, cancellation);
    }

    private static PackageChecks Check(PackageDocuments documents, bool requireNative)
    {
        var structure = ExamPackageValidation.Check(documents.Exam);
        var presentation = PresentationAudit.Examine(documents.Exam);
        if (requireNative && presentation.TasksRequiringCuration > 0)
            throw new InvalidDataException("Native presentation still requires curation: " + string.Join(", ",
                presentation.Tasks.Where(task => task.RequiresCuration).Select(task => task.TaskId)));
        var audio = documents.Audio is null ? null : ExamPackageValidation.CheckAudio(documents.Audio, documents.Exam);
        return new PackageChecks(structure, presentation, audio);
    }
}

/// <summary>Completes a reviewed profile into the package's exam document and binds the audio alignment to the originals.</summary>
internal static class PackageDocumentsBuilder
{
    public static async Task<PackageDocuments> Build(string profilePath, string sourceRoot, string? audioPath, CancellationToken cancellation)
    {
        var exam = Read<JsonObject>(profilePath);
        if (new[] { "schema_version", "revision", "sources", "provenance" }.Any(exam.ContainsKey))
            throw new InvalidDataException("Reviewed profiles must not contain generated package identity fields");
        var selection = (exam["source_selection"] as JsonObject ?? throw new InvalidDataException("Missing source_selection"))
            .Deserialize<SourceSelection>(JsonOptions)!;
        var originals = PdfEvidence.Select(sourceRoot, selection);
        var files = new Dictionary<string, ExamSourceFile>(StringComparer.Ordinal);
        foreach (var (role, source) in originals)
            files.Add(role, new ExamSourceFile
            {
                Id = role, Url = source.Url, Path = $"sources/{Path.GetFileName(source.Path)}", Sha256 = source.Sha256, Bytes = source.Bytes,
                MediaType = role == "audio" ? "audio/mpeg" : "application/pdf",
                PageCount = role != "audio" ? await PdfEvidence.Count(source.Path, cancellation) : null,
            });
        exam.Remove("source_selection");
        exam["schema_version"] = "1.1";
        exam["sources"] = Node(files.Values);
        exam["provenance"] = Node(new PackageProvenance(Digest(profilePath), PdfEvidence.Archive, PdfEvidence.Generator));
        var profile = PackageExam.Read(exam);
        exam["interactive_section_ids"] = Node(Objects(profile.Sections).Where(section => Optional(section.Status) != "source_missing")
            .Select(section => Text(section.Id, "id")).Where(id => id is "listening" or "reading" or "grammar").ToArray());
        var examId = Text(profile.Id, "id");
        var assessed = AssessmentTasks(exam).ToArray();
        var tasks = new List<AssessedTask>();
        foreach (var (node, task) in assessed)
        {
            var contract = AssessmentContract.Compile(task, examId);
            node["ai_assessment"] = JsonSerializer.SerializeToNode(contract, Exams.ExamJson.Options);
            tasks.Add(new AssessedTask(Text(task.Id, "id"), contract));
        }
        var audio = audioPath is null ? null : Read<JsonObject>(audioPath);
        if (audio is not null)
        {
            var binding = audio["source"]!.AsObject();
            binding["source_id"] = "audio";
            Bind(binding, files["audio"]);
            if (audio["reference_source"] is JsonObject reference && reference.Count != 0) Bind(reference, files["keys"]);
        }
        var revision = ExamPackageValidation.Revision(exam, audio);
        exam["revision"] = revision;
        return new PackageDocuments(exam, audio, examId, revision, originals, files, tasks);
    }

    /// <summary>The AI-assessed tasks of the profile: each task's JSON object (completed in place) and its typed reading.</summary>
    private static IEnumerable<(JsonObject Node, AssessmentTaskSource Task)> AssessmentTasks(JsonObject exam) =>
        Members(exam, "sections").SelectMany(section => Members(section, "tasks"))
            .Select(node => (Node: node, Task: Exams.ExamJson.Read<AssessmentTaskSource>(node))).Where(task => AssessmentContract.IsAssessmentTask(task.Task));

    private static IEnumerable<JsonObject> Members(JsonObject document, string field) => (document[field] as JsonArray ?? []).Select(value => value!.AsObject());

    private static void Bind(JsonObject target, ExamSourceFile source)
    {
        target["path"] = source.Path;
        target["url"] = source.Url;
    }
}

/// <summary>Writes a checked package: originals, evidence, documents, reports and the artifact manifest, staged and then moved into
/// place.</summary>
internal static class PackageWriter
{
    public static async Task<PackageQualityReport> Write(PackageDocuments documents, PackageChecks checks, string profilePath, string output,
        string? audioPath, bool render, CancellationToken cancellation)
    {
        var (exam, audio, examId, revision) = (documents.Exam, documents.Audio, documents.ExamId, documents.Revision);
        var (originals, files) = (documents.Originals, documents.Files);
        var parent = Path.GetDirectoryName(output)!;
        Directory.CreateDirectory(parent);
        var stage = Path.Combine(parent, $".{Path.GetFileName(output)}-{Guid.NewGuid():N}");
        Directory.CreateDirectory(stage);
        try
        {
            foreach (var (role, original) in originals) Copy(original.Path, Inside(stage, files[role].Path));
            var evidence = Path.Combine(stage, "evidence");
            var pages = await PdfEvidence.Write(originals, evidence, render, cancellation);
            var review = CopyReview(profilePath, stage, files);
            var refs = files.Values.Select(row => row.Reference()).ToArray();
            WriteJson(Path.Combine(stage, "exam.json"), exam);
            var package = AssessmentExamSource.Read(exam);
            ExamJson.Write(Path.Combine(stage, "ai-assessment.json"), new AiAssessmentFile
            {
                ExamId = examId, Revision = revision, SourceRefs = refs, Contracts = documents.AssessedTasks.Select(task => task.Contract).ToArray(),
                EmptyAnswerRequestTemplates = documents.AssessedTasks
                    .Select(task => AssessmentContract.BuildRequest(package, task.TaskId, new Dictionary<string, ExamAnswer>())).ToArray(),
            });
            Copy(profilePath, Path.Combine(stage, "profile.json"));
            Copy(ExamPackageValidation.SchemaPath, Path.Combine(stage, "exam.schema.json"));
            CopyTree(Path.Combine(AppContext.BaseDirectory, "web"), Path.Combine(stage, "web"));
            if (audioPath is not null && audio is not null)
            {
                WriteJson(Path.Combine(stage, "audio.json"), audio);
                var alignment = Path.Combine(Path.GetDirectoryName(Path.GetFullPath(audioPath))!, "evidence");
                if (Directory.Exists(alignment)) CopyTree(alignment, Path.Combine(stage, "alignment"));
            }
            var quality = new PackageQualityReport
            {
                Generator = PdfEvidence.Generator, ExamId = examId, Revision = revision,
                Status = audio is null ? "audio_alignment_missing" : "ready_for_local_simulation",
                SourceArchive = PdfEvidence.Archive, SourceRefs = refs, Structure = checks.Structure, Audio = checks.Audio,
                Presentation = checks.Presentation, AiContracts = new AiContractsSummary(documents.AssessedTasks.Select(task => task.TaskId).ToArray()),
                ContentReview = review is null ? null : new ContentReviewSummary("evidence/content-review.json",
                    review["visual_checks"]?.DeepClone() ?? new JsonArray()),
                PdfPages = pages.Sum(document => document.Pages.Count),
            };
            ExamJson.Write(Path.Combine(stage, "quality-report.json"), quality);
            Copy(Path.Combine(AppContext.BaseDirectory, "IMPLEMENTATION_PLAN.md"), Path.Combine(stage, "IMPLEMENTATION_PLAN.md"));
            var sourceLines = string.Join('\n', files.Values.Select(row => $"- {row.Id}: {row.Url} (SHA-256 {row.Sha256})"));
            var readme = $$"""
                # {{Text(PackageExam.Read(exam).Title, "title")}}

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
            var png = Read<PageIndex>(Path.Combine(evidence, "page-index.json")).Pages.ToDictionary(page => page.Path, page => page.SourceRefs);
            var artifacts = new List<ArtifactRecord>();
            foreach (var file in Directory.EnumerateFiles(stage, "*", SearchOption.AllDirectories).Order(StringComparer.Ordinal))
            {
                var relative = Path.GetRelativePath(stage, file).Replace(Path.DirectorySeparatorChar, '/');
                artifacts.Add(new ArtifactRecord
                {
                    Path = relative, Bytes = new FileInfo(file).Length, Sha256 = Digest(file), SourceRefs = png.GetValueOrDefault(relative) ?? refs,
                });
            }
            ExamJson.Write(Path.Combine(stage, "artifact-manifest.json"), new PackageManifest(examId, revision, refs, artifacts));
            ExamPackageValidation.Check(exam, stage);
            cancellation.ThrowIfCancellationRequested();
            Directory.Move(stage, output);
            return quality;
        }
        finally
        {
            if (Directory.Exists(stage)) Directory.Delete(stage, recursive: true);
        }
    }

    /// <summary>Copies the reviewer-written content review (an open document owned by reviewers, rewritten in place) with its image
    /// paths rebound to the package.</summary>
    private static JsonObject? CopyReview(string profile, string stage, IReadOnlyDictionary<string, ExamSourceFile> originals)
    {
        var path = Path.ChangeExtension(profile, ".content-review.json");
        if (!File.Exists(path)) return null;
        var review = Read<JsonObject>(path);
        var reviewRoot = RealPath(ReviewText(review, "rendered_evidence_directory"));
        foreach (var row in ReviewObjects(review, "rendered_pages"))
        {
            var name = ReviewText(row, "path");
            var file = Inside(reviewRoot, Path.IsPathRooted(name) ? Path.GetRelativePath(reviewRoot, RealPath(name)) : name);
            var hash = ReviewText(row, "sha256");
            if (File.Exists(file))
            {
                if (Digest(file) != hash) throw new InvalidDataException($"Content-review evidence differs: {file}");
                var target = Inside(stage, $"evidence/content-review/{Path.GetRelativePath(reviewRoot, file)}");
                if (!File.Exists(target)) Copy(file, target);
                else if (Digest(target) != hash) throw new InvalidDataException($"Content-review images collide: {target}");
                row["path"] = Path.GetRelativePath(stage, target).Replace(Path.DirectorySeparatorChar, '/');
                continue;
            }
            var reference = ReviewObjects(row, "source_refs").First();
            var relative = $"evidence/{ReviewText(reference, "source_id")}/page-{ReviewNumber(reference, "page"):000}.png";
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
        foreach (var item in ReviewObjects(review, "originals"))
        {
            var original = originals[ReviewText(item, "source_id")];
            if (original.Sha256 != ReviewText(item, "sha256")) throw new InvalidDataException("Content review refers to a different original");
            item["original_path"] = original.Path;
            item["url"] = original.Url;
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

    // Fields of the reviewer-owned content review, which is rewritten in place; diagnostics as for exam fields.
    private static IEnumerable<JsonObject> ReviewObjects(JsonObject row, string field) => (row[field] as JsonArray ?? []).Select(value => value!.AsObject());
    private static string ReviewText(JsonObject row, string field) => row[field]?.ToString() ?? throw new InvalidDataException($"Missing exam field {field}");
    private static int ReviewNumber(JsonObject row, string field) => row[field] is JsonValue value && value.TryGetValue<int>(out var number)
        ? number : throw new InvalidDataException($"Missing or invalid integer exam field {field}");
}
