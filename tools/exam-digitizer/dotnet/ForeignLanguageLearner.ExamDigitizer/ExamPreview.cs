using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Packages;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Microsoft.AspNetCore.StaticFiles;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;
using static ForeignLanguageLearner.Exams.Packages.PackageField;

namespace ForeignLanguageLearner.ExamDigitizer;

internal static class ExamPreview
{
    private const int BodyLimit = 1_000_000;
    private static readonly HashSet<string> Web = ["index.html", "app.mjs", "logic.mjs", "exam-render.mjs", "exam-render.css", "styles.css"];
    private static readonly HashSet<string> Documents =
        ["exam.json", "audio.json", "ai-assessment.json", "quality-report.json", "artifact-manifest.json", "exam.schema.json"];
    private static readonly string[] Directories = ["sources/", "evidence/", "alignment/"];

    public static async Task Serve(string bundle, int port, CancellationToken cancellation)
    {
        var root = RealPath(bundle);
        var exam = Read<JsonObject>(Inside(root, "exam.json"));
        ExamPackageValidation.Check(exam, root);
        var builder = WebApplication.CreateSlimBuilder([]);
        builder.Logging.ClearProviders();
        builder.WebHost.ConfigureKestrel(server =>
        {
            server.AddServerHeader = false;
            server.Limits.MaxRequestBodySize = BodyLimit;
            server.Listen(IPAddress.Loopback, port, listener => listener.Protocols = HttpProtocols.Http1);
        });
        await using var app = builder.Build();
        var detection = new FileExtensionContentTypeProvider();
        detection.Mappings[".mjs"] = "text/javascript";
        app.Use(async (http, next) =>
        {
            var actualPort = http.Connection.LocalPort;
            var hosts = new[] { $"127.0.0.1:{actualPort}", $"localhost:{actualPort}" };
            http.Response.Headers.CacheControl = "no-store";
            http.Response.Headers.XContentTypeOptions = "nosniff";
            http.Response.Headers.ContentSecurityPolicy = "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; media-src 'self'; object-src 'self'; base-uri 'none'; frame-ancestors 'none'";
            if (!hosts.Contains(http.Request.Host.Value, StringComparer.OrdinalIgnoreCase))
            {
                http.Response.StatusCode = 403;
                return;
            }
            await next();
        });
        app.MapPost("/api/grade", async (HttpContext http) =>
        {
            var origin = http.Request.Headers.Origin.ToString();
            if (origin.Length > 0 && origin != $"http://{http.Request.Host}") return Results.StatusCode(403);
            if (!http.Request.HasJsonContentType() || http.Request.ContentLength is > BodyLimit or 0) return Results.BadRequest();
            try
            {
                // The body is bound as a JSON object, so that a non-object keeps the host's binding error, then read as a typed request.
                var input = await http.Request.ReadFromJsonAsync<JsonObject>(http.RequestAborted);
                return input is null ? Results.BadRequest() : Results.Json(Grade(exam, Exams.ExamJson.Read<PreviewGradeRequest>(input)));
            }
            catch (Exception error) when (error is JsonException or InvalidDataException or ExamException)
            {
                return Results.BadRequest(new { error = error.Message });
            }
        });
        app.MapMethods("/{**path}", ["GET", "HEAD"], (HttpContext http) =>
        {
            var relative = http.Request.Path.Value!.TrimStart('/');
            if (relative.Length == 0) relative = "index.html";
            if (Web.Contains(relative)) relative = $"web/{relative}";
            else if (!Documents.Contains(relative) && !Directories.Any(prefix => relative.StartsWith(prefix, StringComparison.Ordinal))) return Results.NotFound();
            try
            {
                var file = Inside(root, relative);
                if (!File.Exists(file)) return Results.NotFound();
                if (http.Request.Headers.Range.Count > 0 && !ValidRange(http.Request.Headers.Range.ToString(), new FileInfo(file).Length))
                {
                    http.Response.Headers.ContentRange = $"bytes */{new FileInfo(file).Length}";
                    return Results.StatusCode(416);
                }
                return Results.File(file, detection.TryGetContentType(file, out var type) ? type : "application/octet-stream", enableRangeProcessing: true);
            }
            catch (InvalidDataException) { return Results.NotFound(); }
        });
        await app.StartAsync(cancellation);
        Console.WriteLine($"Exam preview at {app.Urls.Single()}");
        await app.WaitForShutdownAsync(cancellation);
    }

    /// <summary>Grades an attempt against the package being previewed; AI and manual items stay pending (no inference).</summary>
    internal static PreviewGrade Grade(JsonObject exam, PreviewGradeRequest request)
    {
        var package = PackageExam.Read(exam);
        if (Optional(request.Revision) != Text(package.Revision, "revision")) throw new InvalidDataException("Attempt revision does not match this package");
        var responses = ObjectField(request.Responses, "responses");
        var choices = ObjectField(request.SelectedTasks, "selected_tasks");
        var active = Strings(package.InteractiveSectionIds).ToHashSet(StringComparer.Ordinal);
        var sections = Members(package.Sections).Where(section => active.Contains(Text(section.Value.Id, "id"))).ToArray();
        var known = sections.SelectMany(section => Objects(section.Value.Tasks)).SelectMany(task => Objects(task.Items))
            .Select(item => Text(item.Id, "id")).ToHashSet(StringComparer.Ordinal);
        if (responses.Any(response => !known.Contains(response.Key))) throw new InvalidDataException("Attempt contains unknown item IDs");
        var rows = new List<PreviewSection>();
        foreach (var entry in sections)
        {
            var section = entry.Value;
            var id = Text(section.Id, "id");
            if (Optional(section.Status) == "source_missing")
            {
                rows.Add(PreviewSection.Unavailable(id, PreviewSectionStatus.SourceMissing));
                continue;
            }
            string? choice = null;
            if (section.Selection.TryGet(out var alternatives))
            {
                choice = choices.TryGetValue(id, out var value) ? Choice(value) : null;
                if (choice is null || !Strings(alternatives.TaskIds).Contains(choice, StringComparer.Ordinal))
                {
                    rows.Add(PreviewSection.Unavailable(id, PreviewSectionStatus.SelectionRequired));
                    continue;
                }
            }
            var selected = Exams.ExamJson.Read<ExamSection>(entry.Raw);
            if (choice is not null) selected = selected with { Tasks = [.. selected.Tasks.Where(task => task.Id == choice)] };
            var paper = new ExamPaper { Id = package.Id.Value, Revision = package.Revision.Value, Sections = [selected] };
            rows.Add(PreviewSection.From(ExamGrading.Grade(paper, responses, [id]).Sections[0]));
        }
        return new PreviewGrade { ExamId = package.Id.Value, Revision = package.Revision.Value, Sections = rows };
    }

    /// <summary>The chosen task: a task ID, or a list of exactly one.</summary>
    private static string? Choice(JsonElement value) => value.ValueKind == JsonValueKind.String ? value.GetString()
        : value.ValueKind == JsonValueKind.Array && value.GetArrayLength() == 1 && value[0].ValueKind == JsonValueKind.String ? value[0].GetString() : null;

    private static Dictionary<string, T> ObjectField<T>(JsonField<Dictionary<string, T>> field, string name) =>
        !field.IsPresent ? [] : field.IsValid ? field.Value : throw new InvalidDataException($"{name} must be an object");

    private static bool ValidRange(string header, long size)
    {
        if (!header.StartsWith("bytes=", StringComparison.OrdinalIgnoreCase) || size == 0) return false;
        var parts = header[6..].Split('-');
        if (parts.Length != 2) return false;
        if (parts[0].Length == 0) return long.TryParse(parts[1], out var suffix) && suffix > 0;
        if (!long.TryParse(parts[0], out var start) || start < 0 || start >= size) return false;
        return parts[1].Length == 0 || (long.TryParse(parts[1], out var end) && end >= start);
    }
}

/// <summary>Body of <c>POST /api/grade</c>.</summary>
internal sealed record PreviewGradeRequest
{
    [JsonPropertyName("revision")] public JsonField<string> Revision { get; init; }
    [JsonPropertyName("responses")] public JsonField<Dictionary<string, ExamAnswer>> Responses { get; init; }
    /// <summary>Section ID to the chosen alternative task (a task ID, or a list of one); other values choose nothing.</summary>
    [JsonPropertyName("selected_tasks")] public JsonField<Dictionary<string, JsonElement>> SelectedTasks { get; init; }
}

/// <summary>Preview grading: the exam's section results without task assessments (there is no inference in the preview).</summary>
internal sealed record PreviewGrade
{
    [JsonPropertyName("exam_id")] public required string ExamId { get; init; }
    [JsonPropertyName("revision")] public required string Revision { get; init; }
    [JsonPropertyName("ai_integration")] public string AiIntegration { get; init; } = "stub_no_inference";
    [JsonPropertyName("sections")] public required IReadOnlyList<PreviewSection> Sections { get; init; }
}

/// <summary>A graded section, or one that cannot be graded (<c>source_missing</c>, <c>selection_required</c>) without score fields.</summary>
internal sealed record PreviewSection
{
    [JsonPropertyName("section_id")] public required string SectionId { get; init; }
    [JsonPropertyName("status")] public required PreviewSectionStatus Status { get; init; }
    [JsonPropertyName("score_units")] public required int? ScoreUnits { get; init; }
    [JsonPropertyName("objective_score_units"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? ObjectiveScoreUnits { get; init; }
    [JsonPropertyName("max_score_units"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MaxScoreUnits { get; init; }
    [JsonPropertyName("items")] public required IReadOnlyList<PreviewItem> Items { get; init; }

    public static PreviewSection Unavailable(string id, PreviewSectionStatus status) => new() { SectionId = id, Status = status, ScoreUnits = null, Items = [] };

    public static PreviewSection From(SectionResult result) => new()
    {
        SectionId = result.SectionId, ScoreUnits = result.ScoreUnits, ObjectiveScoreUnits = result.ObjectiveScoreUnits, MaxScoreUnits = result.MaxScoreUnits,
        Status = result.Status == SectionGradeStatus.Graded ? PreviewSectionStatus.Graded : PreviewSectionStatus.Pending,
        Items = [.. result.Items.Select(item => new PreviewItem
        {
            ItemId = item.ItemId, MaxScoreUnits = item.MaxScoreUnits, MatchedTokenCount = item.MatchedTokenCount, Status = item.Status,
            AwardedScoreUnits = item.AwardedScoreUnits,
        })],
    };
}

[JsonConverter(typeof(JsonStringEnumConverter<PreviewSectionStatus>))]
internal enum PreviewSectionStatus
{
    [JsonStringEnumMemberName("pending")] Pending,
    [JsonStringEnumMemberName("graded")] Graded,
    [JsonStringEnumMemberName("source_missing")] SourceMissing,
    [JsonStringEnumMemberName("selection_required")] SelectionRequired,
}

/// <summary>An item result of the preview (<see cref="ItemResult"/> without its task).</summary>
internal sealed record PreviewItem
{
    [JsonPropertyName("item_id")] public required string ItemId { get; init; }
    [JsonPropertyName("max_score_units")] public required int? MaxScoreUnits { get; init; }
    [JsonPropertyName("matched_token_count"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public int? MatchedTokenCount { get; init; }
    [JsonPropertyName("status")] public required ItemGradeStatus Status { get; init; }
    [JsonPropertyName("awarded_score_units")] public required int? AwardedScoreUnits { get; init; }
}
