using System.Security.Claims;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Routing;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>Decides who is the administrator. Local host: any authenticated caller; AWS: Cognito group.</summary>
public sealed record AdminAccess(Func<ClaimsPrincipal, bool> IsAdmin);

/// <summary>
/// /v1/admin routes. The host configures authentication, AdminService and AdminAccess.
/// Request bodies are bound as JsonObject, so that binding failures keep the host's error handling, and are read into their typed
/// request at once; responses are typed models.
/// </summary>
public static class AdminEndpoints
{
    public static RouteGroupBuilder MapExamAdminEndpoints(this IEndpointRouteBuilder endpoints)
    {
        var routes = endpoints.MapGroup("/v1/admin");
        routes.AddEndpointFilter(async (context, next) =>
        {
            var http = context.HttpContext;
            http.Response.Headers.CacheControl = "no-store";
            try
            {
                var user = http.User;
                if (user.Identity?.IsAuthenticated != true) throw new ExamException("UNAUTHORIZED", 401);
                if (http.RequestServices.GetService(typeof(AdminAccess)) is not AdminAccess access || !access.IsAdmin(user))
                    throw new ExamException("EXAM_ADMIN_REQUIRED", 403);
                return await next(context);
            }
            catch (ExamException error) { return Error(error.Code, error.Status, error.Details); }
            catch (JsonException) { return Error("INVALID_JSON", 400, null); }
        });
        routes.MapGet("/session", (ClaimsPrincipal user) => Results.Json(new AdminSession(true, Actor(user))));
        routes.MapGet("/flags", () => Results.Json(FlagCodes.Document));
        routes.MapGet("/exams", async (HttpRequest request, AdminService admin, CancellationToken ct) =>
            Results.Json(await admin.Index(request.Query.ToDictionary(pair => pair.Key, pair => (string?)pair.Value.ToString(), StringComparer.Ordinal), ct)));
        routes.MapGet("/exams/{id}", async (string id, AdminService admin, CancellationToken ct) => Results.Json(await admin.Exam(id, ct)));
        routes.MapGet("/exams/{id}/revisions/{revision}", async (string id, string revision, AdminService admin, CancellationToken ct) =>
            Results.Json(await admin.Package(id, revision, ct)));
        routes.MapGet("/exams/{id}/revisions/{revision}/student", async (string id, string revision, AdminService admin, CancellationToken ct) =>
            Results.Json(await admin.Student(id, revision, ct)));
        routes.MapGet("/exams/{id}/revisions/{revision}/assets", async (string id, string revision, string? path, AdminService admin, CancellationToken ct) =>
            Results.Json(await admin.Asset(id, revision, path, ct)));
        routes.MapGet("/exams/{id}/revisions/{revision}/export", async (string id, string revision, AdminService admin, HttpResponse response, CancellationToken ct) =>
        {
            var export = await admin.Export(id, revision, ct);
            response.Headers.ContentDisposition = $"attachment; filename=\"{id}-{revision[..12]}-admin-export.json\"";
            return Results.Text(JsonSerializer.Serialize(export, Packages.PackageFiles.JsonOptions), "application/json; charset=utf-8");
        });
        routes.MapGet("/exams/{id}/notes", async (string id, AdminService admin, CancellationToken ct) => Results.Json(await admin.Notes(id, ct)));
        routes.MapPost("/exams/{id}/notes", async (string id, JsonObject body, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
            Results.Json(await admin.CreateNote(Actor(user), id, ExamJson.ReadRequest<CreateNoteRequest>(body), ct), statusCode: 201));
        routes.MapPatch("/exams/{id}/notes/{noteId}", async (string id, string noteId, JsonObject body, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
            Results.Json(await admin.UpdateNote(Actor(user), id, noteId, ExamJson.ReadRequest<UpdateNoteRequest>(body), ct)));
        routes.MapPut("/exams/{id}/canonical", async (string id, JsonObject body, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
            Results.Json(await admin.Pin(Actor(user), id, ExamJson.ReadRequest<PinRequest>(body), ct)));
        routes.MapDelete("/exams/{id}/canonical", async (string id, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
            Results.Json(await admin.Unpin(Actor(user), id, ct)));
        routes.MapGet("/exams/{id}/drafts", async (string id, AdminService admin, CancellationToken ct) => Results.Json(await admin.Drafts(id, ct)));
        routes.MapPost("/exams/{id}/drafts", async (string id, JsonObject body, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
            Results.Json(await admin.CreateDraft(Actor(user), id, ExamJson.ReadRequest<CreateDraftRequest>(body), ct), statusCode: 201));
        routes.MapGet("/exams/{id}/drafts/{draftId}", async (string id, string draftId, AdminService admin, CancellationToken ct) =>
            Results.Json(await admin.Draft(id, draftId, ct)));
        routes.MapPut("/exams/{id}/drafts/{draftId}", async (string id, string draftId, JsonObject body, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
            Results.Json(await admin.UpdateDraft(Actor(user), id, draftId, ExamJson.ReadRequest<UpdateDraftRequest>(body), ct)));
        routes.MapDelete("/exams/{id}/drafts/{draftId}", async (string id, string draftId, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
            Results.Json(await admin.DiscardDraft(Actor(user), id, draftId, ct)));
        routes.MapPost("/exams/{id}/drafts/{draftId}/publish", async (string id, string draftId, JsonObject body, AdminService admin, ClaimsPrincipal user, CancellationToken ct) =>
        {
            var request = ExamJson.ReadRequest<PublishRequest>(body);
            return request.IsEmpty
                ? Results.Json(await admin.DryRun(Actor(user), id, draftId, ct))
                : Results.Json(await admin.Commit(Actor(user), id, draftId, request, ct));
        });
        routes.MapGet("/exams/{id}/audit", async (string id, AdminService admin, CancellationToken ct) => Results.Json(await admin.AuditLog(id, ct)));
        return routes;
    }

    /// <summary>Author of notes and audit entries: Cognito username, then email, then sub.</summary>
    public static string Actor(ClaimsPrincipal user) =>
        user.FindFirstValue("username") ?? user.FindFirstValue("cognito:username") ?? user.FindFirstValue("email")
        ?? user.FindFirstValue("sub") ?? user.FindFirstValue(ClaimTypes.NameIdentifier) ?? "admin";

    /// <summary>True when the "cognito:groups" claim (one value per claim or a JSON array of names) contains group.</summary>
    public static bool InGroup(ClaimsPrincipal user, string group) =>
        user.FindAll("cognito:groups").SelectMany(claim => claim.Value.StartsWith('[')
            ? JsonSerializer.Deserialize<List<JsonElement>>(claim.Value)?.Select(name => name.ValueKind == JsonValueKind.String ? name.GetString() : null) ?? []
            : [claim.Value]).Contains(group, StringComparer.Ordinal);

    /// <summary>The contract's error body (<see cref="ExamErrorBody"/>); absent details are omitted.</summary>
    private static IResult Error(string code, int status, ExamErrorDetails? details) =>
        Results.Json(ExamErrorBody.From(code, details), statusCode: status);
}
