namespace ForeignLanguageLearner.GooglePlay;

/// <summary>The app whose purchases are accepted, and who may notify about them.</summary>
public sealed record GooglePlayApplication
{
    public required string PackageName { get; init; }
    /// <summary>Subscriptions on sale; their base plans are the billing periods.</summary>
    public required IReadOnlyCollection<string> Products { get; init; }
    /// <summary>Email of the service account the Pub/Sub push subscription signs its requests with.</summary>
    public required string PushServiceAccount { get; init; }
    /// <summary>The audience set on the Pub/Sub push subscription: the package name.</summary>
    public string PushAudience => PackageName;
}
