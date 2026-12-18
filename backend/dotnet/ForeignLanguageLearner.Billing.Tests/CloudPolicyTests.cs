using Xunit;

namespace ForeignLanguageLearner.Billing.Tests;

public sealed class CloudPolicyTests
{
    [Fact]
    public void EffectivePolicyVersionMatchesExistingQueuedRequests()
    {
        const string policy = """
            {"version":"cloud-v1","products":{},"daily_limit":20,"concurrent_limit":2,
             "per_user_concurrent":1,"per_user_minute":5,"model":"gpt-5-mini","output_tokens":2048}
            """;
        Assert.Equal("cloud-v1-d2695d0160acdc26", CloudPolicy.Load(policy, false, false).Version);
    }

    [Fact]
    public void AllowanceResetsAtTheStartOfTheNextUtcMonth()
    {
        var now = new DateTimeOffset(2026, 12, 31, 23, 59, 59, TimeSpan.Zero);
        var (month, reset) = CloudPolicy.Period(now.ToUnixTimeSeconds());
        Assert.Equal("2026-12", month);
        Assert.Equal(now.AddSeconds(1).ToUnixTimeSeconds(), reset);
    }
}
