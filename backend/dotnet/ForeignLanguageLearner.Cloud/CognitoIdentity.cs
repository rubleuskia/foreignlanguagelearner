using System.Globalization;
using System.Text.Json;
using Amazon.CognitoIdentityProvider;
using Amazon.CognitoIdentityProvider.Model;

namespace ForeignLanguageLearner.Cloud;

public sealed record CloudIdentity(string UserId, string Username, string? AppleSubject, long AuthTime);

public sealed class CognitoIdentity(IAmazonCognitoIdentityProvider cognito, string issuer, string clientId, string scope,
    string? poolId = null, Func<string, CancellationToken, Task<long?>>? validAfter = null)
{
    public async Task<CloudIdentity> Authenticate(CloudRequest request, CancellationToken cancellation)
    {
        var claims = request.Claims;
        var (userId, user, attributes) = await GetLiveAccess(request, cancellation);
        if (attributes.GetValueOrDefault("sub") != userId) throw new CloudException("UNAUTHORIZED", 401);
        if (!string.IsNullOrEmpty(poolId) && !attributes.ContainsKey("identities"))
        {
            var full = await cognito.AdminGetUserAsync(new AdminGetUserRequest { UserPoolId = poolId, Username = user.Username }, cancellation);
            foreach (var field in full.UserAttributes ?? []) attributes[field.Name] = field.Value;
        }
        var apple = AppleSubject(attributes.GetValueOrDefault("identities"));
        var authClaim = claims.Child("auth_time");
        var authTime = authClaim.ValueKind == JsonValueKind.Undefined ? 0 :
            long.TryParse(authClaim.ToString(), NumberStyles.Integer, CultureInfo.InvariantCulture, out var time) ? time :
            throw new CloudException("UNAUTHORIZED", 401);
        if (!string.IsNullOrEmpty(poolId) && (string.IsNullOrEmpty(apple) || authTime <= 0))
            throw new CloudException("APPLE_IDENTITY_UNAVAILABLE", 403);
        if (validAfter is not null && await validAfter(userId, cancellation) is { } threshold && authTime <= threshold)
            throw new CloudException("SESSION_REVOKED", 401);
        return new CloudIdentity(userId, user.Username, apple, authTime);
    }

    public async Task<string> AuthenticateOperator(CloudRequest request, string username, CancellationToken cancellation)
    {
        var (userId, user, attributes) = await GetLiveAccess(request, cancellation);
        if (attributes.GetValueOrDefault("sub") != userId || user.Username != username)
            throw new CloudException("OPERATOR_REQUIRED", 403);
        return userId;
    }

    private async Task<(string Subject, GetUserResponse User, Dictionary<string, string> Attributes)> GetLiveAccess(
        CloudRequest request, CancellationToken cancellation)
    {
        var claims = request.Claims;
        var userId = claims.Text("sub");
        if (claims.Text("iss") != issuer || claims.Text("client_id") != clientId || claims.Text("token_use") != "access" ||
            string.IsNullOrEmpty(userId) || claims.Text("scope")?.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries).Contains(scope) != true)
            throw new CloudException("UNAUTHORIZED", 401);
        var authorization = request.Header("Authorization") ?? "";
        if (!authorization.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase) || authorization.Length <= 7)
            throw new CloudException("UNAUTHORIZED", 401);
        GetUserResponse user;
        try { user = await cognito.GetUserAsync(new GetUserRequest { AccessToken = authorization[7..] }, cancellation); }
        catch (Exception error) when (error is NotAuthorizedException or UserNotFoundException)
        {
            throw new CloudException("SESSION_REVOKED", 401);
        }
        var attributes = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var field in user.UserAttributes ?? []) attributes[field.Name] = field.Value;
        return (userId, user, attributes);
    }

    private static string? AppleSubject(string? raw)
    {
        if (string.IsNullOrEmpty(raw)) return null;
        try
        {
            using var document = JsonDocument.Parse(raw);
            if (document.RootElement.ValueKind != JsonValueKind.Array) return null;
            return document.RootElement.EnumerateArray().FirstOrDefault(identity => identity.Text("providerName") == "SignInWithApple").Text("userId");
        }
        catch (JsonException) { return null; }
    }
}
