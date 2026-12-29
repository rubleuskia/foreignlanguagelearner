using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Amazon.DynamoDBv2;
using Amazon.DynamoDBv2.Model;
using ForeignLanguageLearner.Cloud;
using DynamoItem = System.Collections.Generic.Dictionary<string, Amazon.DynamoDBv2.Model.AttributeValue>;

namespace ForeignLanguageLearner.PrivateCloud;

/// <summary>
/// Account table: <see cref="OperatorRequest"/> records (<c>id={request hash}</c>), daily admission counters of operators
/// (<c>id=day:{n}</c>), of trial users (<c>id=trialday:{n}</c>) and of Premium users (<c>id=premiumday:{n}</c>, all <c>admissions</c>,
/// <c>delete_after</c>), lifetime trial counters (<c>id=trial:{trial key}</c>, <c>used</c>, never expiring so a new account of the same
/// person gets no new trial), monthly Premium counters (<c>id=premiummonth:{yyyy-MM}:{trial key}</c>, <c>used</c>, <c>delete_after</c>), daily
/// sentence question counters of each person (<c>id=askday:{n}:{trial key}</c>, <c>used</c>, <c>delete_after</c>), daily attempt
/// counters of each person (<c>id=attemptday:{n}:{trial key}</c>, <c>used</c>, <c>delete_after</c>) and the operator pin
/// (<c>id=operator</c>). The download and alignment counters in the same table
/// belong to <see cref="BookAllowances"/>, Premium and purchases to <see cref="PremiumEntitlements"/>. Keys and attribute names never leave this class; a request record carries its counter ids opaquely.
/// </summary>
internal sealed class OperatorRepository(IAmazonDynamoDB client, string table)
{
    private const long RecordLifetime = 86400;
    private const long CounterLifetime = 172800;
    /// <summary>The pauses between them add up to about 1.2 seconds on average and 2.4 at most.</summary>
    internal const int WriteAttempts = 9;

    public async Task<OperatorRequest?> Get(string id, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest
        {
            TableName = table, ConsistentRead = true, Key = Key(id),
        }, cancellation);
        return result.Item is { Count: > 0 } item ? CloudDynamo.Item<OperatorRequest>(item, PrivateCloudJson.Storage) : null;
    }

    public static string RequestId(string owner, string key) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes($"{owner}:{key}")));

    /// <summary>Records a running request and counts its units against its daily limit, for a user without the operator role against the
    /// trial or the Premium month and the person's attempts of the day, and for a sentence question against the person's daily question
    /// quota, or returns the earlier request with the same key. A full question quota is <c>QUESTION_LIMIT_REACHED</c> (429), a used-up
    /// trial <c>TRIAL_EXHAUSTED</c> (403), a used-up Premium month <c>MONTHLY_LIMIT_REACHED</c> (429), too many attempts today
    /// <c>DAILY_ATTEMPTS_REACHED</c> (429), a full daily limit <c>ADMISSION_UNAVAILABLE</c> (429). A request of several units is admitted
    /// only when all of them fit the trial or the month.</summary>
    public async Task<(OperatorRequest Record, bool Fresh)> Admit(string owner, string key, string fingerprint, long now, ModelAdmission admission,
        CancellationToken cancellation)
    {
        var id = RequestId(owner, key);
        var record = new OperatorRequest
        {
            Id = id, RequestId = id, Owner = owner, Fingerprint = fingerprint, State = OperatorRequestState.Running,
            CreatedAt = now, DeleteAfter = now + RecordLifetime, AllowanceCounter = admission.Allowance?.Counter,
            QuestionCounter = admission.Question is { } question ? $"askday:{now / 86400}:{question.Key}" : null,
            Units = admission.Units == 1 ? null : admission.Units,
        };
        // Checked here because a counter that does not exist yet passes the condition below whatever the size of the request.
        if (admission.Allowance is { } whole && admission.Units > whole.Limit) throw Exhausted(whole);
        var day = admission.Allowance?.DayCounter ?? "day";
        List<TransactWriteItem> items =
        [
            new() { Put = new Put
            {
                TableName = table, Item = CloudDynamo.Item(record, PrivateCloudJson.Storage), ConditionExpression = "attribute_not_exists(id)",
            } },
            new() { Update = new Update
            {
                TableName = table, Key = Key($"{day}:{now / 86400}"),
                UpdateExpression = "SET delete_after = :ttl ADD admissions :units",
                ConditionExpression = "attribute_not_exists(admissions) OR admissions < :limit",
                ExpressionAttributeValues = new() { [":ttl"] = N(now + CounterLifetime), [":units"] = N(admission.Units), [":limit"] = N(admission.DailyLimit) },
            } },
        ];
        // The transaction index of each optional counter is kept so a cancelled transaction maps to the right error.
        int? allowanceIndex = null, questionIndex = null, attemptIndex = null;
        if (admission.Allowance is { } allowance)
        {
            allowanceIndex = items.Count;
            var update = new Update
            {
                TableName = table, Key = Key(allowance.Counter), UpdateExpression = "ADD used :units",
                ConditionExpression = "attribute_not_exists(used) OR used <= :room",
                ExpressionAttributeValues = new() { [":units"] = N(admission.Units), [":room"] = N(allowance.Limit - admission.Units) },
            };
            if (allowance.ResetsAt is { } resets)
            {
                update.UpdateExpression = "SET delete_after = :ttl ADD used :units";
                update.ExpressionAttributeValues[":ttl"] = N(resets + CounterLifetime);
            }
            items.Add(new() { Update = update });
        }
        if (admission.Attempts is { } attempts)
        {
            // Never given back: it bounds what one person can spend on requests that fail, which return their units.
            attemptIndex = items.Count;
            items.Add(new() { Update = new Update
            {
                TableName = table, Key = Key($"attemptday:{now / 86400}:{attempts.Key}"), UpdateExpression = "SET delete_after = :ttl ADD used :one",
                ConditionExpression = "attribute_not_exists(used) OR used < :limit",
                ExpressionAttributeValues = new() { [":ttl"] = N(now + CounterLifetime), [":one"] = N(1), [":limit"] = N(attempts.Limit) },
            } });
        }
        if (admission.Question is { } quota && record.QuestionCounter is { } counter)
        {
            questionIndex = items.Count;
            items.Add(new() { Update = new Update
            {
                TableName = table, Key = Key(counter), UpdateExpression = "SET delete_after = :ttl ADD used :one",
                ConditionExpression = "attribute_not_exists(used) OR used < :limit",
                ExpressionAttributeValues = new() { [":ttl"] = N(now + CounterLifetime), [":one"] = N(1), [":limit"] = N(quota.Limit) },
            } });
        }
        try
        {
            await Write(items, cancellation);
            return (record, true);
        }
        catch (TransactionCanceledException error)
        {
            var reasons = error.CancellationReasons ?? [];
            bool Failed(int? index) => index is { } at && reasons.Count > at && reasons[at]?.Code == "ConditionalCheckFailed";
            if (!Failed(0))
            {
                // The allowance first: with both used up, "more questions tomorrow" would promise what the allowance refuses tomorrow too.
                if (Failed(allowanceIndex)) throw Exhausted(admission.Allowance!);
                if (Failed(questionIndex)) throw new CloudException("QUESTION_LIMIT_REACHED", 429);
                if (Failed(attemptIndex)) throw new CloudException("DAILY_ATTEMPTS_REACHED", 429);
                throw new CloudException("ADMISSION_UNAVAILABLE", 429);
            }
            var previous = await Get(id, cancellation) ?? throw new CloudException("ADMISSION_UNAVAILABLE", 429);
            if (previous.Fingerprint != fingerprint) throw new CloudException("IDEMPOTENCY_CONFLICT", 409);
            return (previous, false);
        }
    }

    private static CloudException Exhausted(ModelAllowance allowance) =>
        allowance.ResetsAt is null ? new CloudException("TRIAL_EXHAUSTED", 403) : new CloudException("MONTHLY_LIMIT_REACHED", 429);

    /// <summary>Units counted against a trial or a Premium month, including running requests; failed and unknown requests are given
    /// back.</summary>
    public async Task<ModelRequestStatus> Status(ModelAllowance allowance, CancellationToken cancellation)
    {
        var used = Math.Min(allowance.Limit, await Used(allowance.Counter, cancellation));
        return new ModelRequestStatus(allowance.Limit, used, allowance.Limit - used) { ResetsAt = allowance.ResetsAt };
    }

    /// <summary>Sentence questions counted against a daily question counter (<see cref="OperatorRequest.QuestionCounter"/>), including
    /// running ones; failed and unknown questions are given back.</summary>
    public Task<int> QuestionUsed(string counter, CancellationToken cancellation) => Used(counter, cancellation);

    private async Task<int> Used(string id, CancellationToken cancellation)
    {
        var result = await client.GetItemAsync(new GetItemRequest { TableName = table, ConsistentRead = true, Key = Key(id) }, cancellation);
        return result.Item is { } item && item.TryGetValue("used", out var used) && int.TryParse(used.N, NumberStyles.Integer, CultureInfo.InvariantCulture, out var count)
            ? Math.Max(0, count) : 0;
    }

    /// <summary>Moves a running request to its final state with the model result (JSON text, <c>null</c> without one) and usage. A
    /// request of a trial or a Premium month or a sentence question that did not succeed gives its units back in the same transaction.</summary>
    public async Task<OperatorRequest> Finish(OperatorRequest record, OperatorRequestState state, CancellationToken cancellation,
        JsonElement? result = null, TokenUsage? tokens = null)
    {
        var json = result is { } value ? JsonSerializer.Serialize(value) : "null";
        var usage = tokens is null ? new StoredTokenUsage() : new StoredTokenUsage { InputTokens = tokens.InputTokens, OutputTokens = tokens.OutputTokens };
        var update = new Update
        {
            TableName = table, Key = Key(record.Id), UpdateExpression = "SET #s=:state, result_json=:result, token_usage=:tokens",
            ConditionExpression = "#s=:running", ExpressionAttributeNames = new() { ["#s"] = "state" },
            ExpressionAttributeValues = new()
            {
                [":running"] = State(OperatorRequestState.Running), [":state"] = State(state), [":result"] = new AttributeValue { S = json },
                [":tokens"] = CloudDynamo.Value(usage, PrivateCloudJson.Storage),
            },
        };
        List<TransactWriteItem> items = [new() { Update = update }];
        if (state != OperatorRequestState.Succeeded)
        {
            if (record.AllowanceCounter is { } allowance) items.Add(Refund(allowance, record.Units ?? 1));
            if (record.QuestionCounter is { } counter) items.Add(Refund(counter, 1));
        }
        await Write(items, cancellation);
        return record with { State = state, ResultJson = json, TokenUsage = usage };

        TransactWriteItem Refund(string id, int units) => new() { Update = new Update
        {
            TableName = table, Key = Key(id), UpdateExpression = "ADD used :back", ConditionExpression = "used >= :units",
            ExpressionAttributeValues = new() { [":back"] = N(-units), [":units"] = N(units) },
        } };
    }

    /// <summary>Writes all items or none. All free users share one daily counter, so writes of the same instant collide there: DynamoDB
    /// cancels one of them without any effect, and it is tried again after a random pause. A failed condition is an answer and is not.</summary>
    private async Task Write(List<TransactWriteItem> items, CancellationToken cancellation)
    {
        for (var attempt = 1; ; attempt++)
        {
            try
            {
                await client.TransactWriteItemsAsync(new TransactWriteItemsRequest { TransactItems = items }, cancellation);
                return;
            }
            catch (TransactionCanceledException error) when (attempt < WriteAttempts && Collided(error))
            {
                var longest = Math.Min(400, 25 << attempt);
                await Task.Delay(Random.Shared.Next(10, longest), cancellation);
            }
        }

        static bool Collided(TransactionCanceledException error) => error.CancellationReasons is { } reasons &&
            reasons.Any(reason => reason?.Code == "TransactionConflict") && reasons.All(reason => reason?.Code != "ConditionalCheckFailed");
    }

    public static OperatorRequestView Public(OperatorRequest record, long now)
    {
        if (now >= record.DeleteAfter) throw new CloudException("RESULT_EXPIRED", 410);
        var state = record.State;
        if (state == OperatorRequestState.Running && now - record.CreatedAt >= 30) state = OperatorRequestState.OutcomeUnknown;
        JsonElement? result = null;
        if (state == OperatorRequestState.Succeeded)
        {
            using var document = JsonDocument.Parse(record.ResultJson ?? throw new InvalidDataException("Missing DynamoDB record field result_json"));
            result = document.RootElement.Clone();
        }
        return new OperatorRequestView { RequestId = record.RequestId, State = state, Result = result };
    }

    private static DynamoItem Key(string id) => new() { ["id"] = new AttributeValue { S = id } };
    private static AttributeValue N(long value) => new() { N = value.ToString(CultureInfo.InvariantCulture) };
    private static AttributeValue State(OperatorRequestState state) => new() { S = PrivateCloudJson.Name(state) };
}

/// <summary>How a model request is admitted: the daily limit of its role, for a user without the operator role the trial or the
/// Premium month and the person's attempts of the day and, for a sentence question, the person's daily question quota.
/// <paramref name="Units"/> is what the request costs of the trial, the month and the daily limit: 1, or more for a page of sentences
/// (<see cref="ForeignLanguageLearner.Cloud.TranslationText.Units"/>).</summary>
internal sealed record ModelAdmission(int DailyLimit, ModelAllowance? Allowance, QuestionAllowance? Question = null, AttemptAllowance? Attempts = null,
    int Units = 1);

/// <summary><paramref name="Limit"/> model requests per UTC day for the person behind <paramref name="Key"/> (the trial key), counted
/// when a request is admitted and never given back, so requests that fail cannot be repeated without end.</summary>
internal sealed record AttemptAllowance(string Key, int Limit);

/// <summary>Model requests one person may make: the free trial, for life, or a UTC calendar month of Premium. Premium requests leave
/// the trial untouched. <paramref name="DayCounter"/> names the daily counter shared by everyone with the same kind of allowance.</summary>
internal sealed record ModelAllowance(string Counter, int Limit, string DayCounter, long? ResetsAt = null)
{
    public static ModelAllowance Trial(string person, int limit) => new($"trial:{person}", limit, "trialday");

    public static ModelAllowance PremiumMonth(string person, int limit, long now)
    {
        var today = DateTimeOffset.FromUnixTimeSeconds(now);
        var month = new DateTimeOffset(today.Year, today.Month, 1, 0, 0, 0, TimeSpan.Zero);
        return new($"premiummonth:{month.ToString("yyyy-MM", CultureInfo.InvariantCulture)}:{person}", limit, "premiumday",
            month.AddMonths(1).ToUnixTimeSeconds());
    }
}

/// <summary><paramref name="Limit"/> sentence questions per UTC day for the person behind <paramref name="Key"/> (the trial key,
/// operators included).</summary>
internal sealed record QuestionAllowance(string Key, int Limit);
