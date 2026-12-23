namespace ForeignLanguageLearner.AppStore;

public sealed class AppStoreException(string code, int status = 400) : CloudException(code, status)
{
    internal static AppStoreException InvalidSignature() => new("INVALID_APPLE_SIGNATURE");
    internal static AppStoreException VerificationUnavailable() => new("APPLE_VERIFICATION_UNAVAILABLE", 503);
}
