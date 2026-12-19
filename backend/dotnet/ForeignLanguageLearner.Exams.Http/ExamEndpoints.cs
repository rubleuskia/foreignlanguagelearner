using System.Security.Claims;
using System.Text.Json.Nodes;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Exams;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Routing;

namespace ForeignLanguageLearner.Exams.Http;

/// <summary>Authenticated endpoint adapter. The host must configure authentication and an IExamStore.</summary>
public static class ExamEndpoints
{
    public static RouteGroupBuilder MapExamEndpoints(this IEndpointRouteBuilder endpoints)
    {
        var routes = endpoints.MapGroup("/v1").RequireAuthorization();
        routes.AddEndpointFilter(async (context, next) =>
        {
            context.HttpContext.Response.Headers.CacheControl = "no-store";
            return await next(context);
        });
        routes.MapGet("/exams", (ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, _ => service.Catalog(ct)));
        routes.MapGet("/exams/{id}", (string id, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, _ => service.StudentPackage(id, null, ct)));
        routes.MapGet("/exams/{id}/revisions/{revision}", (string id, string revision, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, _ => service.StudentPackage(id, revision, ct)));
        routes.MapGet("/exams/{id}/revisions/{revision}/sources/{sourceId}/download", (string id, string revision, string sourceId, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, _ => service.PublicDownload(id, revision, sourceId, ct)));
        routes.MapGet("/exam-attempts", (ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.ListAttempts(owner, ct)));
        routes.MapPost("/exam-attempts", (JsonObject body, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.CreateAttempt(owner, CreateAttemptRequest.Read(body), ct)));
        routes.MapGet("/exam-attempts/{id}", (string id, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.GetAttempt(owner, id, ct)));
        routes.MapPut("/exam-attempts/{id}", (string id, JsonObject body, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.Mutate(owner, id, AttemptChangeRequest.Read(body), false, ct)));
        routes.MapPost("/exam-attempts/{id}/submit", (string id, JsonObject body, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.Mutate(owner, id, AttemptChangeRequest.Read(body), true, ct)));
        return routes;
    }

    // Responses use the host's JSON options (relaxed escaping of non-ASCII text), which are part of the wire format; every
    // response model names its fields explicitly, so the host's naming policy does not apply.
    // Request bodies are bound as JsonObject: the change digest covers the client's exact payload, and binding failures keep the
    // host's error handling. Each body is read into its typed request at once.
    private static async Task<IResult> Run<T>(ClaimsPrincipal user, Func<string, Task<T>> operation)
    {
        try
        {
            if (user.Identity?.IsAuthenticated != true) throw new ExamException("UNAUTHORIZED", 401);
            var owner = user.FindFirstValue("sub") ?? user.FindFirstValue(ClaimTypes.NameIdentifier);
            if (string.IsNullOrWhiteSpace(owner)) throw new ExamException("UNAUTHORIZED", 401);
            return Results.Json(await operation(owner));
        }
        catch (ExamException error) { return Error(error.Code, error.Status, error.Details); }
    }

    /// <summary>The contract's error body (<see cref="ExamErrorBody"/>); absent details are omitted.</summary>
    public static IResult Error(string code, int status, ExamErrorDetails? details = null) =>
        Results.Json(ExamErrorBody.From(code, details), statusCode: status);
}
