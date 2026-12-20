using System.Globalization;
using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.CognitoIdentityProvider;
using Amazon.CognitoIdentityProvider.Model;

namespace ForeignLanguageLearner.Cloud;

public sealed record CloudIdentity(string UserId, string Username, string? AppleSubject, long AuthTime);

public sealed class CognitoIdentity(IAmazonCognitoIdentityProvider cognito, string issuer, string clientId, string scope,
    string? poolId = null, Func<string, CancellationToken, Task<long?>>? validAfter = null)
{
    public async Task<CloudIdentity> Authenticate(CloudRequest request, CancellationToken cancellation)
    {
        var claims = request.JwtClaims;
        var (userId, user, attributes) = await GetLiveAccess(request, cancellation);
        if (attributes.GetValueOrDefault("sub") != userId) throw new CloudException("UNAUTHORIZED", 401);
        if (!string.IsNullOrEmpty(poolId) && !attributes.ContainsKey("identities"))
        {
            var full = await cognito.AdminGetUserAsync(new AdminGetUserRequest { UserPoolId = poolId, Username = user.Username }, cancellation);
            foreach (var field in full.UserAttributes ?? []) attributes[field.Name] = field.Value;
        }
        var apple = AppleSubject(attributes.GetValueOrDefault("identities"));
        var authClaim = claims?.AuthTime ?? default;
        var authTime = !authClaim.Present ? 0 :
            long.TryParse(authClaim.Text, NumberStyles.Integer, CultureInfo.InvariantCulture, out var time) ? time :
            throw new CloudException("UNAUTHORIZED", 401);
        if (!string.IsNullOrEmpty(poolId) && (string.IsNullOrEmpty(apple) || authTime <= 0))
            throw new CloudException("APPLE_IDENTITY_UNAVAILABLE", 403);
        if (validAfter is not null && await validAfter(userId, cancellation) is { } threshold && authTime <= threshold)
            throw new CloudException("SESSION_REVOKED", 401);
        return new CloudIdentity(userId, user.Username, apple, authTime);
    }

    /// <summary>Authenticates a live operator session: membership in the Cognito <paramref name="group"/> grants the role, and the
    /// Cognito subject owns the operator's data.</summary>
    public async Task<string> AuthenticateOperator(CloudRequest request, string group, CancellationToken cancellation)
    {
        var (userId, _, attributes) = await GetLiveAccess(request, cancellation);
        if (attributes.GetValueOrDefault("sub") != userId || request.JwtClaims?.Groups.Contains(group, StringComparer.Ordinal) != true)
            throw new CloudException("OPERATOR_REQUIRED", 403);
        return userId;
    }

    private async Task<(string Subject, GetUserResponse User, Dictionary<string, string> Attributes)> GetLiveAccess(
        CloudRequest request, CancellationToken cancellation)
    {
        var claims = request.JwtClaims;
        var userId = claims?.Subject;
        if (claims?.Issuer != issuer || claims.ClientId != clientId || claims.TokenUse != "access" ||
            string.IsNullOrEmpty(userId) || claims.Scope?.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries).Contains(scope) != true)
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
            // A value other than an array of identities links no Apple account.
            return JsonSerializer.Deserialize<IReadOnlyList<LinkedIdentity?>>(raw, IdentityOptions)?
                .FirstOrDefault(identity => identity?.ProviderName == "SignInWithApple")?.UserId;
        }
        catch (JsonException) { return null; }
    }

    private static readonly JsonSerializerOptions IdentityOptions = new() { Converters = { new LooseListConverter<LinkedIdentity>() } };

    /// <summary>One entry of the Cognito <c>identities</c> attribute: an external identity linked to the user.</summary>
    private sealed record LinkedIdentity
    {
        [JsonPropertyName("providerName"), JsonConverter(typeof(LooseStringConverter))] public string? ProviderName { get; init; }
        [JsonPropertyName("userId"), JsonConverter(typeof(LooseStringConverter))] public string? UserId { get; init; }
    }
}
