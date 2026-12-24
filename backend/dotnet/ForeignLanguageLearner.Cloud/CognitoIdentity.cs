using System.Text.Json;
using System.Text.Json.Serialization;
using Amazon.CognitoIdentityProvider;
using Amazon.CognitoIdentityProvider.Model;

namespace ForeignLanguageLearner.Cloud;

/// <summary>Authenticates API Gateway requests that carry a Cognito access token, checking the session live against Cognito.</summary>
public sealed class CognitoIdentity(IAmazonCognitoIdentityProvider cognito, string issuer, string clientId, string scope)
{
    /// <summary>Authenticates a live operator session: membership in the Cognito <paramref name="group"/> grants the role, and the
    /// Cognito subject owns the operator's data.</summary>
    public async Task<string> AuthenticateOperator(CloudRequest request, string group, CancellationToken cancellation)
    {
        var (userId, attributes) = await GetLiveAccess(request, cancellation);
        if (attributes.GetValueOrDefault("sub") != userId || request.JwtClaims?.Groups.Contains(group, StringComparer.Ordinal) != true)
            throw new CloudException("OPERATOR_REQUIRED", 403);
        return userId;
    }

    /// <summary>
    /// Authenticates any signed-in user of the pool. The role comes from Cognito groups: membership in <paramref name="operatorGroup"/>
    /// makes the user an operator. <see cref="AccountAccess.TrialKey"/> identifies the person behind the account for the free trial: it
    /// is derived from the linked external identity (provider and its stable subject), so deleting and recreating the Cognito user does
    /// not grant a new trial, and it is a hash, so the stored key does not reveal that subject.
    /// </summary>
    public async Task<AccountAccess> AuthenticateAccount(CloudRequest request, string operatorGroup, CancellationToken cancellation)
    {
        var (userId, attributes) = await GetLiveAccess(request, cancellation);
        if (attributes.GetValueOrDefault("sub") != userId) throw new CloudException("UNAUTHORIZED", 401);
        var isOperator = request.JwtClaims?.Groups.Contains(operatorGroup, StringComparer.Ordinal) == true;
        var external = ExternalIdentity(attributes.GetValueOrDefault("identities"));
        var basis = external is { } identity ? $"{identity.Provider}:{identity.Subject}" : $"cognito:{userId}";
        var trialKey = Convert.ToHexStringLower(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes($"trial-v1|{basis}")));
        return new AccountAccess(userId, isOperator, trialKey);
    }

    /// <summary>Deletes the pool user behind the request. The user's own access token authorizes it, so the service needs no
    /// permission to delete users; every session of the user ends.</summary>
    public async Task DeleteUser(CloudRequest request, CancellationToken cancellation)
    {
        try { await cognito.DeleteUserAsync(new DeleteUserRequest { AccessToken = AccessToken(request) }, cancellation); }
        catch (UserNotFoundException) { } // A parallel request deleted it.
        catch (NotAuthorizedException) { throw new CloudException("SESSION_REVOKED", 401); }
    }

    private static string AccessToken(CloudRequest request)
    {
        var authorization = request.Header("Authorization") ?? "";
        if (!authorization.StartsWith("Bearer ", StringComparison.OrdinalIgnoreCase) || authorization.Length <= 7)
            throw new CloudException("UNAUTHORIZED", 401);
        return authorization[7..];
    }

    private static (string Provider, string Subject)? ExternalIdentity(string? raw)
    {
        if (string.IsNullOrEmpty(raw)) return null;
        try
        {
            var identity = JsonSerializer.Deserialize<IReadOnlyList<LinkedIdentity?>>(raw, IdentityOptions)?
                .FirstOrDefault(item => !string.IsNullOrEmpty(item?.ProviderName) && !string.IsNullOrEmpty(item.UserId));
            return identity is null ? null : (identity.ProviderName!, identity.UserId!);
        }
        catch (JsonException) { return null; }
    }

    private async Task<(string Subject, Dictionary<string, string> Attributes)> GetLiveAccess(
        CloudRequest request, CancellationToken cancellation)
    {
        var claims = request.JwtClaims;
        var userId = claims?.Subject;
        if (claims?.Issuer != issuer || claims.ClientId != clientId || claims.TokenUse != "access" ||
            string.IsNullOrEmpty(userId) || claims.Scope?.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries).Contains(scope) != true)
            throw new CloudException("UNAUTHORIZED", 401);
        GetUserResponse user;
        try { user = await cognito.GetUserAsync(new GetUserRequest { AccessToken = AccessToken(request) }, cancellation); }
        catch (Exception error) when (error is NotAuthorizedException or UserNotFoundException)
        {
            throw new CloudException("SESSION_REVOKED", 401);
        }
        var attributes = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var field in user.UserAttributes ?? []) attributes[field.Name] = field.Value;
        return (userId, attributes);
    }

    private static readonly JsonSerializerOptions IdentityOptions = new() { Converters = { new LooseListConverter<LinkedIdentity>() } };

    /// <summary>One entry of the Cognito <c>identities</c> attribute: an external identity linked to the user.</summary>
    private sealed record LinkedIdentity
    {
        [JsonPropertyName("providerName"), JsonConverter(typeof(LooseStringConverter))] public string? ProviderName { get; init; }
        [JsonPropertyName("userId"), JsonConverter(typeof(LooseStringConverter))] public string? UserId { get; init; }
    }
}

/// <summary>A signed-in user of the account API: its Cognito subject, whether it holds the operator role, and its trial key.</summary>
public sealed record AccountAccess(string UserId, bool IsOperator, string TrialKey);
