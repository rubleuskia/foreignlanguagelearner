using System.Security.Claims;
using System.Text.Encodings.Web;
using System.Text.Json.Nodes;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Http;
using Microsoft.AspNetCore.Authentication;
using Microsoft.Extensions.Options;

// Test-only, loopback-only process. This project is not packaged into the AWS deployment.
if (args.Length != 3 || !int.TryParse(args[0], out var port) || port is < 1024 or > 65535) throw new ArgumentException("Expected port, exam JSON and audio JSON");
var exam = JsonNode.Parse(await File.ReadAllTextAsync(args[1])) as JsonObject ?? throw new InvalidDataException("Invalid fixture");
var audio = JsonNode.Parse(await File.ReadAllTextAsync(args[2])) as JsonObject;
Console.Error.WriteLine("Loaded fixture");
var builder = WebApplication.CreateEmptyBuilder(new WebApplicationOptions { Args = [], ContentRootPath = AppContext.BaseDirectory });
Console.Error.WriteLine("Created builder");
builder.WebHost.UseKestrel().UseUrls($"http://127.0.0.1:{port}");
builder.Logging.ClearProviders();
builder.Services.AddSingleton<IExamStore>(new MemoryExamStore(exam, audio));
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddSingleton<ExamApplicationService>();
builder.Services.AddRouting();
builder.Services.AddAuthentication("synthetic").AddScheme<AuthenticationSchemeOptions, FixtureAuthentication>("synthetic", _ => { });
builder.Services.AddAuthorization();
var app = builder.Build();
Console.Error.WriteLine("Built application");
app.UseAuthentication();
app.UseAuthorization();
app.MapExamEndpoints();
Console.Error.WriteLine("Mapped endpoints");
await app.RunAsync();

internal sealed class FixtureAuthentication(IOptionsMonitor<AuthenticationSchemeOptions> options, ILoggerFactory logger, UrlEncoder encoder)
    : AuthenticationHandler<AuthenticationSchemeOptions>(options, logger, encoder)
{
    protected override Task<AuthenticateResult> HandleAuthenticateAsync()
    {
        var value = Request.Headers.Authorization.ToString();
        var name = value switch { "Bearer synthetic-alice" => "alice", "Bearer synthetic-bob" => "bob", _ => null };
        if (name is null) return Task.FromResult(AuthenticateResult.NoResult());
        var principal = new ClaimsPrincipal(new ClaimsIdentity([new Claim("sub", name)], Scheme.Name));
        return Task.FromResult(AuthenticateResult.Success(new AuthenticationTicket(principal, Scheme.Name)));
    }
}
