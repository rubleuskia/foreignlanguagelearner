using Amazon;
using Amazon.DynamoDBv2;
using Amazon.Lambda.AspNetCoreServer.Hosting;
using Amazon.S3;
using ForeignLanguageLearner.Exams;
using ForeignLanguageLearner.Exams.Authoring;
using ForeignLanguageLearner.Exams.Aws;
using ForeignLanguageLearner.Exams.Http;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.IdentityModel.Tokens;

var builder = WebApplication.CreateBuilder(args);
var table = Required("EXAMS_TABLE");
var bucket = Required("EXAMS_BUCKET");
var issuer = Required("EXAMS_JWT_ISSUER").TrimEnd('/');
var clientId = Required("EXAMS_JWT_CLIENT_ID");
var webOrigin = Required("EXAMS_WEB_ORIGIN");
var adminGroup = Required("EXAMS_ADMIN_GROUP");
if (!issuer.StartsWith("https://cognito-idp.eu-north-1.amazonaws.com/", StringComparison.Ordinal)) throw new InvalidOperationException("Invalid Cognito issuer for the selected Region");
if (!Uri.TryCreate(webOrigin, UriKind.Absolute, out var origin) || origin.Scheme != Uri.UriSchemeHttps || origin.AbsolutePath != "/" || origin.Query.Length != 0 || origin.Fragment.Length != 0 || origin.UserInfo.Length != 0)
    throw new InvalidOperationException("EXAMS_WEB_ORIGIN must be an HTTPS origin");

builder.Services.AddAWSLambdaHosting(LambdaEventSource.HttpApi);
builder.Services.AddSingleton<IAmazonDynamoDB>(_ => new AmazonDynamoDBClient(RegionEndpoint.EUNorth1));
builder.Services.AddSingleton<IAmazonS3>(_ => new AmazonS3Client(RegionEndpoint.EUNorth1));
builder.Services.AddSingleton<IExamStore>(services => new DynamoExamStore(services.GetRequiredService<IAmazonDynamoDB>(), services.GetRequiredService<IAmazonS3>(), table, bucket));
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddSingleton<ExamApplicationService>();
builder.Services.AddSingleton<IExamAdminStore>(services => new DynamoAdminStore(services.GetRequiredService<IAmazonDynamoDB>(), table));
builder.Services.AddSingleton<IAdminPackageSource>(services => new CloudPackageSource(services.GetRequiredService<IAmazonDynamoDB>(), services.GetRequiredService<IAmazonS3>(), table, bucket));
builder.Services.AddSingleton<AdminService>();
builder.Services.AddSingleton(new AdminAccess(user => AdminEndpoints.InGroup(user, adminGroup)));
builder.Services.AddCors(options => options.AddDefaultPolicy(policy => policy.WithOrigins(webOrigin.TrimEnd('/')).WithMethods("GET", "POST", "PUT", "PATCH", "DELETE").WithHeaders("Authorization", "Content-Type")));
builder.Services.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer(options =>
{
    options.Authority = issuer;
    options.RequireHttpsMetadata = true;
    options.MapInboundClaims = false;
    options.TokenValidationParameters = new TokenValidationParameters { ValidateIssuer = true, ValidIssuer = issuer, ValidateLifetime = true,
        ValidateAudience = false, RequireExpirationTime = true, RequireSignedTokens = true, ValidAlgorithms = [SecurityAlgorithms.RsaSha256], ClockSkew = TimeSpan.FromMinutes(1) };
    options.Events = new JwtBearerEvents { OnTokenValidated = context =>
    {
        var claims = context.Principal;
        if (claims?.FindFirst("token_use")?.Value != "access" || claims.FindFirst("client_id")?.Value != clientId || string.IsNullOrEmpty(claims.FindFirst("sub")?.Value))
            context.Fail("Invalid access token claims");
        return Task.CompletedTask;
    } };
});
builder.Services.AddAuthorization();
var app = builder.Build();
app.UseCors();
app.Use(async (context, next) =>
{
    const long maxRequestBytes = 262144;
    if (context.Request.ContentLength > maxRequestBytes)
    {
        context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
        await context.Response.WriteAsJsonAsync(new { error = new { code = "BODY_TOO_LARGE" } });
        return;
    }
    var feature = context.Features.Get<Microsoft.AspNetCore.Http.Features.IHttpMaxRequestBodySizeFeature>();
    if (feature is { IsReadOnly: false }) feature.MaxRequestBodySize = maxRequestBytes;
    await next();
});
app.UseAuthentication();
app.UseAuthorization();
app.MapExamEndpoints();
app.MapExamAdminEndpoints();
app.Run();

static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value ? value : throw new InvalidOperationException($"Missing {name}");
