using System.Security.Claims;
using System.Text.Json.Nodes;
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
        routes.MapPost("/exam-attempts", (JsonObject body, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.CreateAttempt(owner, body, ct)));
        routes.MapGet("/exam-attempts/{id}", (string id, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.GetAttempt(owner, id, ct)));
        routes.MapPut("/exam-attempts/{id}", (string id, JsonObject body, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.Mutate(owner, id, body, false, ct)));
        routes.MapPost("/exam-attempts/{id}/submit", (string id, JsonObject body, ExamApplicationService service, ClaimsPrincipal user, CancellationToken ct) => Run(user, owner => service.Mutate(owner, id, body, true, ct)));
        return routes;
    }

    private static async Task<IResult> Run(ClaimsPrincipal user, Func<string, Task<JsonObject>> operation)
    {
        try
        {
            if (user.Identity?.IsAuthenticated != true) throw new ExamException("UNAUTHORIZED", 401);
            var owner = user.FindFirstValue("sub") ?? user.FindFirstValue(ClaimTypes.NameIdentifier);
            if (string.IsNullOrWhiteSpace(owner)) throw new ExamException("UNAUTHORIZED", 401);
            return Results.Json(await operation(owner));
        }
        catch (ExamException error)
        {
            var detail = new JsonObject { ["code"] = error.Code };
            if (error.Details is not null && error.Details.Count != 0) detail["details"] = error.Details.DeepClone();
            return Results.Json(new JsonObject { ["error"] = detail }, statusCode: error.Status);
        }
    }
}
