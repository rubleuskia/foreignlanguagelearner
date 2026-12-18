using System.Text.Json;
using Amazon.Lambda.Core;
using Amazon.Lambda.RuntimeSupport;
using Amazon.Lambda.Serialization.SystemTextJson;

namespace ForeignLanguageLearner.Cloud;

public static class CloudLambda
{
    public static string Handler => Environment.GetEnvironmentVariable("_HANDLER")
        ?? throw new InvalidOperationException("Missing the Lambda handler name");

    public static async Task Run<T>(Func<JsonElement, ILambdaContext, Task<T>> handler)
    {
        using var bootstrap = LambdaBootstrapBuilder.Create(handler, new DefaultLambdaJsonSerializer()).Build();
        await bootstrap.RunAsync();
    }
}
