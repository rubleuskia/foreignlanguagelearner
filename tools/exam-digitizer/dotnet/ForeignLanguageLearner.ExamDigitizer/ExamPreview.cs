using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using Microsoft.AspNetCore.StaticFiles;
using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;
using static ForeignLanguageLearner.Exams.Packages.PackageFiles;
using static ForeignLanguageLearner.ExamDigitizer.AudioFiles;
using static ForeignLanguageLearner.Exams.Packages.ExamPackageValidation;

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
        Validate(exam, root);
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
                var input = await http.Request.ReadFromJsonAsync<JsonObject>(http.RequestAborted);
                return input is null ? Results.BadRequest() : Results.Json(Grade(exam, input));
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

    internal static JsonObject Grade(JsonObject exam, JsonObject request)
    {
        if (Optional(request, "revision") != Text(exam, "revision")) throw new InvalidDataException("Attempt revision does not match this package");
        var responses = ObjectField(request, "responses");
        var choices = ObjectField(request, "selected_tasks");
        var active = Strings(exam, "interactive_section_ids").ToHashSet(StringComparer.Ordinal);
        var sections = Objects(exam, "sections").Where(section => active.Contains(Text(section, "id"))).ToArray();
        var known = sections.SelectMany(section => Objects(section, "tasks")).SelectMany(task => Objects(task, "items"))
            .Select(item => Text(item, "id")).ToHashSet(StringComparer.Ordinal);
        if (responses.Any(response => !known.Contains(response.Key))) throw new InvalidDataException("Attempt contains unknown item IDs");
        var rows = new JsonArray();
        foreach (var section in sections)
        {
            var id = Text(section, "id");
            if (Optional(section, "status") == "source_missing")
            {
                rows.Add(Unavailable(id, "source_missing"));
                continue;
            }
            var selected = section.DeepClone().AsObject();
            if (section["selection"] is JsonObject alternatives)
            {
                var value = choices[id];
                var choice = value?.GetValueKind() == JsonValueKind.String ? value.ToString()
                    : value is JsonArray { Count: 1 } array && array[0]?.GetValueKind() == JsonValueKind.String ? array[0]?.ToString() : null;
                if (choice is null || !Strings(alternatives, "task_ids").Contains(choice, StringComparer.Ordinal))
                {
                    rows.Add(Unavailable(id, "selection_required"));
                    continue;
                }
                selected["tasks"] = new JsonArray(Objects(section, "tasks").Where(task => Text(task, "id") == choice)
                    .Select(task => task.DeepClone()).ToArray());
            }
            var result = ExamGrading.Grade(new JsonObject
            {
                ["id"] = exam["id"]?.DeepClone(), ["revision"] = exam["revision"]?.DeepClone(), ["sections"] = new JsonArray(selected),
            }, responses, [id])["sections"]![0]!.DeepClone().AsObject();
            result.Remove("task_assessments");
            foreach (var item in Objects(result, "items")) item.Remove("task_id");
            rows.Add(result);
        }
        return new JsonObject
        {
            ["exam_id"] = exam["id"]?.DeepClone(), ["revision"] = exam["revision"]?.DeepClone(),
            ["ai_integration"] = "stub_no_inference", ["sections"] = rows,
        };
    }

    private static JsonObject ObjectField(JsonObject value, string field) => value.ContainsKey(field)
        ? value[field] as JsonObject ?? throw new InvalidDataException($"{field} must be an object") : new JsonObject();

    private static JsonObject Unavailable(string id, string status) =>
        new() { ["section_id"] = id, ["status"] = status, ["score_units"] = null, ["items"] = new JsonArray() };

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
