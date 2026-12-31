using System.Net;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.CloudControl;
using ForeignLanguageLearner.Release;
using Microsoft.AspNetCore.Server.Kestrel.Core;
using static ForeignLanguageLearner.CloudControl.ControlJson;

try
{
    var options = ReleaseArguments.Parse(args);
    var root = FindRoot();
    var directory = ControlJobs.PrivateDirectory(options.Optional("--directory") ?? Path.Combine(root, ".cloud-control"));
    if (!int.TryParse(options.Optional("--port") ?? "8767", out var port) || port is < 0 or > 65535)
        throw new ControlError("Укажите допустимый локальный порт.");
    options.RequireComplete();
    using var locked = new FileStream(Path.Combine(directory, "server.lock"), FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
    var jobs = new ControlJobs(root, directory);
    var control = new ControlApplication(root, jobs);
    var login = new ControlAwsLogin(root);
    using var stopping = new CancellationTokenSource();
    void Stop()
    {
        if (jobs.Active is not null) Console.WriteLine("Операция ещё выполняется. Дождитесь завершения перед остановкой панели.");
        else stopping.Cancel();
    }
    Console.CancelKeyPress += (_, signal) => { signal.Cancel = true; Stop(); };
    using var term = OperatingSystem.IsWindows() ? null : PosixSignalRegistration.Create(PosixSignal.SIGTERM, signal => { signal.Cancel = true; Stop(); });
    var builder = WebApplication.CreateSlimBuilder([]);
    builder.Logging.ClearProviders();
    builder.Services.AddSingleton<IHostLifetime, LocalLifetime>();
    builder.WebHost.ConfigureKestrel(server =>
    {
        server.AddServerHeader = false;
        server.Limits.MaxRequestBodySize = 32768;
        server.Listen(IPAddress.Loopback, port, listener => listener.Protocols = HttpProtocols.Http1);
    });
    await using var app = builder.Build();
    app.Use(async (http, next) =>
    {
        var host = http.Request.Host.Value;
        var localPort = http.Connection.LocalPort;
        var accepts = host == $"127.0.0.1:{localPort}" || host == $"localhost:{localPort}";
        http.Response.Headers.CacheControl = "no-store";
        http.Response.Headers.XContentTypeOptions = "nosniff";
        http.Response.Headers["Referrer-Policy"] = "no-referrer";
        http.Response.Headers["Cross-Origin-Resource-Policy"] = "same-origin";
        http.Response.Headers.ContentSecurityPolicy = "default-src 'self'; script-src 'self'; style-src 'self'" +
            (http.Request.Path == "/swagger" ? " 'unsafe-inline'" : "") +
            "; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";
        if (!accepts)
        {
            http.Response.StatusCode = 403;
            await http.Response.WriteAsJsonAsync(new { error = "Недопустимый адрес панели." });
            return;
        }
        if (HttpMethods.IsPost(http.Request.Method) && ((http.Request.Headers.Origin.ToString() != $"http://127.0.0.1:{localPort}" &&
            http.Request.Headers.Origin.ToString() != $"http://localhost:{localPort}") || !Authorized(http)))
        {
            http.Response.StatusCode = 403;
            await http.Response.WriteAsJsonAsync(new { error = "Запрос должен исходить из открытой локальной панели." });
            return;
        }
        try { await next(); }
        catch (Exception error) when (!http.Response.HasStarted)
        {
            http.Response.StatusCode = 400;
            await http.Response.WriteAsJsonAsync(new { error = error is ControlError ? error.Message : "Операция недоступна: " + ControlAws.Safe(error) });
        }
    });
    var web = Path.Combine(root, "tools/cloud_control/web");
    app.MapGet("/", () => Page("index.html"));
    app.MapGet("/swagger", () => Page("swagger.html"));
    foreach (var path in new[] { "app.js", "monitor.js", "sync.js", "feedback.js", "evals.js", "swagger.js", "style.css", "vendor/swagger-ui/swagger-ui-bundle.js", "vendor/swagger-ui/swagger-ui.css" })
        app.MapGet("/" + path, () => Results.File(Path.Combine(web, path), path.EndsWith(".js", StringComparison.Ordinal) ? "text/javascript; charset=utf-8" : "text/css; charset=utf-8"));
    app.MapGet("/api/state", async () => Results.Json(await control.State()));
    app.MapGet("/api/status", async () => Results.Json(await control.Status()));
    app.MapGet("/api/profiles", async () => Results.Json(await control.Profiles()));
    app.MapGet("/api/readiness", async () => Results.Json(await control.Readiness()));
    app.MapGet("/api/openapi", async () =>
    {
        var (_, discovery, routes) = await control.DescribeApi();
        return Results.Json(ControlOpenApi.Specification(discovery, routes));
    });
    foreach (var (path, kind, allowed) in new (string, string, string[])[]
    {
        ("/api/storage", "storage", ["bucket", "cursor", "prefix"]), ("/api/costs", "costs", []),
        ("/api/alignment-usage", "alignment", ["days"]), ("/api/errors", "errors", ["group", "cursor", "hours"]),
        ("/api/deployment-summary", "deployment", ["tag"]), ("/api/sync-reports", "sync-reports", ["days"]),
        ("/api/feedback", "feedback", []),
    })
        app.MapGet(path, async (HttpContext http) =>
        {
            if (!Authorized(http)) return Results.Json(new { error = "Откройте раздел из локальной панели." }, statusCode: 403);
            if (http.Request.Query.Any(field => !allowed.Contains(field.Key, StringComparer.Ordinal) || field.Value.Count != 1))
                throw new ControlError("Некорректные параметры раздела.");
            return Results.Json(await control.Read(kind, http.Request.Query.ToDictionary(field => field.Key, field => field.Value.ToString())));
        });
    app.MapPost("/api/config", async (HttpContext http) =>
    {
        jobs.SaveConfig(await Body(http));
        control.Invalidate();
        return Results.Json(new { saved = true });
    });
    app.MapPost("/api/sync-report-triage", async (HttpContext http) =>
    {
        // A block body keeps this on the Delegate overload: an expression body converts to RequestDelegate and drops the result.
        var mark = jobs.Triage.Save(await Body(http));
        return Results.Json(mark);
    });
    app.MapPost("/api/feedback-answer", async (HttpContext http) =>
    {
        var answer = (await Body(http)).Deserialize<FeedbackAnswer>()!;
        var saved = await control.AnswerFeedback(answer);
        return Results.Json(saved);
    });
    app.MapPost("/api/manual-request", async (HttpContext http) =>
    {
        var value = await Body(http);
        var (config, discovery, routes) = await control.DescribeApi();
        var result = await ControlOpenApi.Manual(config, discovery, routes, value);
        return Results.Json(result.Data, statusCode: result.Code);
    });
    app.MapGet("/api/aws-login", () => Results.Json(login.Current));
    app.MapPost("/api/aws-login", () =>
    {
        var started = login.Start(jobs.Configuration(), control.Invalidate);
        return Results.Json(started, statusCode: 202);
    });
    foreach (var action in new[] { "refresh", "prepare", "deploy", "tests", "evals" })
        app.MapPost($"/api/{action}", async (HttpContext http) =>
        {
            // Keep the block body: an expression-bodied async lambda over HttpContext binds to RequestDelegate, which discards the
            // returned IResult and answers 200 with an empty body (the page then failed with "Unexpected end of JSON input").
            var queued = jobs.Start(action, (await Body(http)).Deserialize<OperationRequest>()!);
            return Results.Json(queued, statusCode: 202);
        });
    app.MapFallback(() => Results.Json(new { error = "Не найдено." }, statusCode: 404));
    await app.StartAsync(stopping.Token);
    Console.WriteLine($"Панель управления: {app.Urls.Single()}");
    await app.WaitForShutdownAsync(stopping.Token);
    return 0;

    bool Authorized(HttpContext http) => CryptographicOperations.FixedTimeEquals(Encoding.UTF8.GetBytes(http.Request.Headers["X-Control-Token"].ToString()), Encoding.UTF8.GetBytes(control.Token));
    IResult Page(string name) => Results.Content(File.ReadAllText(Path.Combine(web, name)).Replace("{{CONTROL_TOKEN}}", control.Token, StringComparison.Ordinal),
        "text/html; charset=utf-8");
}
catch (Exception error)
{
    Console.Error.WriteLine(error is ControlError ? error.Message : $"Не удалось запустить панель: {ControlAws.Safe(error)}");
    return 1;
}

static async Task<JsonObject> Body(HttpContext http)
{
    if (!http.Request.HasJsonContentType() || http.Request.ContentLength is > 32768 or 0)
        throw new ControlError("Нужен JSON размером до 32 КБ.");
    try { return await http.Request.ReadFromJsonAsync<JsonObject>(http.RequestAborted) ?? throw new ControlError("Нужен JSON-объект."); }
    catch (JsonException) { throw new ControlError("Нужен JSON-объект."); }
}

static string FindRoot()
{
    for (DirectoryInfo? directory = new(Directory.GetCurrentDirectory()); directory is not null; directory = directory.Parent)
        if (File.Exists(Path.Combine(directory.FullName, "ForeignLanguageLearner.sln"))) return directory.FullName;
    throw new ControlError("Запустите панель из репозитория.");
}

internal sealed class LocalLifetime : IHostLifetime
{
    public Task WaitForStartAsync(CancellationToken cancellationToken) => Task.CompletedTask;
    public Task StopAsync(CancellationToken cancellationToken) => Task.CompletedTask;
}
