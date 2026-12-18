namespace ForeignLanguageLearner.Billing;

public sealed class BillingException(string code, int status = 400) : CloudException(code, status)
{
    internal static BillingException InvalidSignature() => new("INVALID_APPLE_SIGNATURE");
    internal static BillingException VerificationUnavailable() => new("APPLE_VERIFICATION_UNAVAILABLE", 503);
}
