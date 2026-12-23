namespace ForeignLanguageLearner.GooglePlay;

public sealed class GooglePlayException(string code, int status = 400) : CloudException(code, status)
{
    /// <summary>Google did not answer or refused our credential. The app and Pub/Sub repeat the message.</summary>
    internal static GooglePlayException Unavailable() => new("GOOGLE_STATUS_UNAVAILABLE", 503);
    internal static GooglePlayException InvalidNotification() => new("INVALID_GOOGLE_NOTIFICATION", 401);
}
