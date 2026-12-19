using ForeignLanguageLearner.Cloud;
using ForeignLanguageLearner.Exams.Http;
using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Packages;
using Microsoft.AspNetCore.Authentication;
using Microsoft.Extensions.Options;
using Microsoft.Net.Http.Headers;
using System.Security.Claims;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams.Admin;

internal static class LocalHost
{
    internal const string Owner = "local-pilot";

    public static async Task Serve(string root, int port, string? sourcesRoot, string? webRoot, CancellationToken ct)
    {
        if (port is < 0 or > 65535) throw new ArgumentException("Invalid port");
        var store = new LocalExamStore(root);
        var token = Token(root, create: true);
        var builder = WebApplication.CreateEmptyBuilder(new WebApplicationOptions { Args = [], ContentRootPath = AppContext.BaseDirectory });
        builder.WebHost.UseKestrel(options => options.Limits.MaxRequestBodySize = 262_144).UseUrls($"http://127.0.0.1:{port}");
        builder.Logging.ClearProviders();
        builder.Services.AddRouting();
        builder.Services.AddSingleton<IExamStore>(store);
        builder.Services.AddSingleton(TimeProvider.System);
        builder.Services.AddSingleton<ExamApplicationService>();
        builder.Services.AddSingleton(new LocalAuthorization(token));
        var files = new LocalPackageSource(store, root, sourcesRoot is null ? null : new ExamSourcesScanner(sourcesRoot),
            SHA256.HashData(Encoding.UTF8.GetBytes("admin-files\n" + token)), TimeProvider.System);
        builder.Services.AddSingleton(files);
        builder.Services.AddSingleton<IExamAdminStore>(new LocalAdminStore(root));
        builder.Services.AddSingleton<IAdminPackageSource>(files);
        builder.Services.AddSingleton<AdminService>();
        builder.Services.AddSingleton(new AdminAccess(user => user.Identity?.IsAuthenticated == true));
        var web = webRoot is null ? null : PackageFiles.RealPath(webRoot);
        builder.Services.AddAuthentication("pilot").AddScheme<AuthenticationSchemeOptions, PilotAuthentication>("pilot", _ => { });
        builder.Services.AddAuthorization();
        var app = builder.Build();
        app.Use(async (context, next) =>
        {
            context.Response.Headers.CacheControl = "no-store";
            try
            {
                var path = context.Request.Path.Value ?? "";
                var open = context.Request.Method == "GET" && (path is "/" or "/admin" || path.StartsWith("/admin/", StringComparison.Ordinal) ||
                    path.StartsWith("/shared/", StringComparison.Ordinal) || path.StartsWith("/v1/admin-files/", StringComparison.Ordinal));
                if (!open && !ValidToken(context.Request.Headers.Authorization.ToString(), token))
                    throw new ExamException("UNAUTHORIZED", 401);
                // Browser requests are accepted only from the page served by this host itself.
                if (context.Request.Headers.Origin is { Count: > 0 } origin && origin.ToString() != $"{context.Request.Scheme}://{context.Request.Host}")
                    throw new ExamException("ORIGIN_NOT_ALLOWED", 403);
                if ((context.Request.Method is "POST" or "PUT" or "PATCH") && context.Request.ContentLength is 0 or > 262_144)
                    throw new ExamException("BODY_TOO_LARGE", 413);
                await next(context);
            }
            catch (ExamException error) { await Error(context, error.Code, error.Status, error.Details); }
            catch (CloudException error) { await Error(context, error.Code, error.Status); }
            catch (BadHttpRequestException error) { await Error(context, error.StatusCode == 413 ? "BODY_TOO_LARGE" : "INVALID_JSON", error.StatusCode); }
            catch (JsonException) { await Error(context, "INVALID_JSON", 400); }
            catch (Exception) when (!context.RequestAborted.IsCancellationRequested)
            { await Error(context, "EXAM_STORAGE_FAILURE", 500); }
        });
        app.UseAuthentication();
        app.UseAuthorization();
        var routes = app.MapExamEndpoints();
        routes.MapPost("/exam-imports/dry-run", (JsonObject body) =>
        {
            Fields(body, "package_dir");
            return Results.Json(store.Prepare(Owner, Required(body, "package_dir")));
        });
        routes.MapPost("/exam-imports/{id}/commit", (string id, JsonObject body) =>
        {
            Fields(body, "transaction_id", "expected_manifest_digest");
            return Results.Json(store.Commit(Owner, id, Required(body, "transaction_id"), Required(body, "expected_manifest_digest")));
        });
        routes.MapGet("/exam-attempts/{id}/assessment/{taskId}", async (string id, string taskId, string? feedback_language,
            ExamApplicationService service, CancellationToken cancellation) =>
            Results.Json(await service.AssessmentInput(Owner, id, taskId, feedback_language ?? "pl", cancellation)));
        routes.MapPost("/exam-attempts/{id}/assessment/{taskId}", async (string id, string taskId, JsonObject body,
            ExamApplicationService service, CancellationToken cancellation) =>
        {
            Fields(body, "result", "provenance");
            if (body["result"] is not JsonObject result || body["provenance"] is not JsonObject provenance)
                throw new ExamException("INVALID_EXAM_REQUEST");
            TranslationText.InferenceSettings(JsonSerializer.SerializeToElement(provenance));
            return Results.Json(await service.RecordAssessment(Owner, id, taskId, result, provenance, false, cancellation));
        });
        routes.MapGet("/exams/{id}/revisions/{revision}/sources/{sourceId}/content", (string id, string revision, string sourceId) =>
        {
            var (path, metadata) = store.ResolveAsset(id, revision, sourceId);
            return Results.File(path, metadata["media_type"]!.GetValue<string>(), enableRangeProcessing: true,
                entityTag: new EntityTagHeaderValue("\"" + metadata["sha256"]!.GetValue<string>() + "\""));
        });
        app.MapExamAdminEndpoints();
        app.MapGet("/v1/admin-files/{id}/{revision}/{**path}", (string id, string revision, string path, string? expires, string? signature) =>
        {
            var (file, mediaType) = files.OpenSigned(id, revision, path, expires, signature);
            return Results.File(file, mediaType, enableRangeProcessing: true);
        });
        app.MapGet("/", () => Results.Redirect("/admin/"));
        // Routing treats "/admin" and "/admin/" alike; only the bare form redirects.
        app.MapGet("/admin/{**path}", (HttpContext http, string? path) =>
            http.Request.Path.Value == "/admin" ? Results.Redirect("/admin/") : Static(web, "admin", path, spa: true));
        app.MapGet("/shared/{**path}", (string? path) => Static(web, "shared", path, spa: false));
        app.MapFallback(() => Results.Json(new { error = new { code = "NOT_FOUND" } }, statusCode: 404));
        await app.StartAsync(ct);
        Console.WriteLine($"Exam API: {app.Urls.Single()}; token file: {Path.Combine(Path.GetFullPath(root), ".local-api-token")}");
        if (web is not null) Console.WriteLine($"Exam admin: {app.Urls.Single()}/admin/#token={token}");
        await app.WaitForShutdownAsync(ct);
    }

    /// <summary>Static admin UI (web/admin, web/shared). Admin routes without an extension get index.html.</summary>
    private static IResult Static(string? web, string area, string? path, bool spa)
    {
        if (web is null) return Results.Json(new { error = new { code = "ADMIN_WEB_NOT_CONFIGURED" } }, statusCode: 404);
        path = string.IsNullOrEmpty(path) ? "index.html" : path;
        if (spa && !Path.GetFileName(path).Contains('.')) path = "index.html";
        string file;
        try { file = Packages.ImportPackage.RelativeFile(Path.Combine(web, area), path); }
        catch (Exception error) when (error is ExamException or InvalidDataException or IOException) { return Results.Json(new { error = new { code = "NOT_FOUND" } }, statusCode: 404); }
        if (!File.Exists(file) || file.EndsWith(".test.mjs", StringComparison.Ordinal)) return Results.Json(new { error = new { code = "NOT_FOUND" } }, statusCode: 404);
        var type = Path.GetExtension(file) switch
        {
            ".html" => "text/html; charset=utf-8", ".mjs" or ".js" => "text/javascript; charset=utf-8", ".css" => "text/css; charset=utf-8",
            ".json" => "application/json", ".svg" => "image/svg+xml", ".png" => "image/png", _ => "application/octet-stream",
        };
        return Results.File(file, type);
    }

    public static string Token(string root, bool create)
    {
        var path = Path.Combine(Path.GetFullPath(root), ".local-api-token");
        if (!File.Exists(path) && create)
        {
            var options = new FileStreamOptions { Access = FileAccess.Write, Mode = FileMode.CreateNew, Share = FileShare.None };
            if (!OperatingSystem.IsWindows()) options.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
            try
            {
                using var stream = new FileStream(path, options);
                stream.Write(Encoding.UTF8.GetBytes(Convert.ToBase64String(RandomNumberGenerator.GetBytes(32)).TrimEnd('=').Replace('+', '-').Replace('/', '_')));
                stream.Flush(flushToDisk: true);
            }
            catch (IOException) when (File.Exists(path)) { }
        }
        if (new FileInfo(path).LinkTarget is not null) throw new InvalidDataException("Local token file cannot be a symbolic link");
        var token = File.ReadAllText(path).Trim();
        if (token.Length < 32) throw new InvalidDataException("Invalid local token file");
        if (!OperatingSystem.IsWindows()) File.SetUnixFileMode(path, UnixFileMode.UserRead | UnixFileMode.UserWrite);
        return token;
    }

    internal static bool ValidToken(string header, string token) =>
        CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(header), Encoding.UTF8.GetBytes("Bearer " + token));

    private static void Fields(JsonObject body, params string[] fields)
    {
        if (body.Count != fields.Length || !fields.All(body.ContainsKey)) throw new ExamException("INVALID_EXAM_REQUEST");
    }
    private static string Required(JsonObject body, string field) =>
        body[field] is JsonValue value && value.TryGetValue<string>(out var text) ? text : throw new ExamException("INVALID_EXAM_REQUEST");

    private static async Task Error(HttpContext context, string code, int status, JsonObject? details = null)
    {
        if (context.Response.HasStarted) { context.Abort(); return; }
        context.Response.StatusCode = status;
        var error = new JsonObject { ["code"] = code };
        if (details is { Count: > 0 }) error["details"] = details.DeepClone();
        await context.Response.WriteAsJsonAsync(new JsonObject { ["error"] = error });
    }
}

internal sealed record LocalAuthorization(string Token);
internal sealed class PilotAuthentication(IOptionsMonitor<AuthenticationSchemeOptions> options, ILoggerFactory logger, UrlEncoder encoder, LocalAuthorization auth)
    : AuthenticationHandler<AuthenticationSchemeOptions>(options, logger, encoder)
{
    protected override Task<AuthenticateResult> HandleAuthenticateAsync()
    {
        if (!LocalHost.ValidToken(Request.Headers.Authorization.ToString(), auth.Token))
            return Task.FromResult(AuthenticateResult.NoResult());
        var principal = new ClaimsPrincipal(new ClaimsIdentity([new Claim("sub", LocalHost.Owner)], Scheme.Name));
        return Task.FromResult(AuthenticateResult.Success(new AuthenticationTicket(principal, Scheme.Name)));
    }
}
