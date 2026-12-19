using System.Globalization;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Exams.Authoring;

public sealed record CanonicalPin(string ExamId, string Revision, string PinnedBy, DateTimeOffset PinnedAt);

public sealed record NoteCounts(int OpenQuestions, int OpenInfo, int OpenIssues)
{
    public static readonly NoteCounts None = new(0, 0, 0);
}

/// <summary>Inputs of the index that do not come from packages.</summary>
public sealed record AdminIndexContext(
    IReadOnlyDictionary<string, CanonicalPin> Pins,
    IReadOnlyDictionary<string, string> PublishedRevisions,
    IReadOnlyDictionary<string, string> ReceiptRevisions,
    ISet<string> Deferred,
    IReadOnlyDictionary<string, NoteCounts> Notes,
    IReadOnlyDictionary<string, int> OpenDrafts)
{
    public static AdminIndexContext Empty => new(new Dictionary<string, CanonicalPin>(), new Dictionary<string, string>(),
        new Dictionary<string, string>(), new HashSet<string>(), new Dictionary<string, NoteCounts>(), new Dictionary<string, int>());
}

/// <summary>Builds the dashboard index: one entry per exam with its canonical package (decision 7).</summary>
public static class AdminIndex
{
    public static JsonObject Build(IEnumerable<AdminVariant> variants, AdminIndexContext context, DateTimeOffset generatedAt) => new()
    {
        ["schema_version"] = 1,
        ["generated_at"] = generatedAt.ToString("O", CultureInfo.InvariantCulture),
        ["exams"] = new JsonArray(variants.GroupBy(variant => variant.ExamId, StringComparer.Ordinal)
            .OrderBy(group => group.Key, StringComparer.Ordinal)
            .Select(group => (JsonNode)Entry(group.ToArray(), context)).ToArray()),
    };

    /// <summary>The canonical variant: a valid manual pin, otherwise the newest variant.</summary>
    public static AdminVariant Canonical(IReadOnlyCollection<AdminVariant> variants, CanonicalPin? pin) =>
        pin is not null && variants.FirstOrDefault(variant => variant.Revision == pin.Revision) is { } pinned ? pinned : Newest(variants);

    public static AdminVariant Newest(IEnumerable<AdminVariant> variants) => variants.MaxBy(variant => variant.Order)
        ?? throw new ExamException("EXAM_NOT_FOUND", 404);

    public static JsonObject Entry(IReadOnlyCollection<AdminVariant> variants, AdminIndexContext context)
    {
        var examId = variants.First().ExamId;
        var ordered = variants.OrderByDescending(variant => variant.Order).ToArray();
        var auto = ordered[0];
        var pin = context.Pins.GetValueOrDefault(examId);
        var canonical = Canonical(ordered, pin);
        var pinned = pin is not null && canonical.Revision == pin.Revision;
        var published = context.PublishedRevisions.GetValueOrDefault(examId);
        var receipt = context.ReceiptRevisions.GetValueOrDefault(examId);
        var publishedSet = new HashSet<string>(new[] { published, receipt }.OfType<string>(), StringComparer.Ordinal);

        // A newer package than the canonical one, or than the base of an admin publication.
        AdminVariant? newer = null;
        if (pinned && auto.Revision != canonical.Revision) newer = auto;
        else if (canonical.Origin == "admin")
        {
            var baseVariant = Base(canonical, ordered);
            newer = ordered.Where(variant => variant.Origin != "admin" && baseVariant is not null && variant.Order.CompareTo(baseVariant.Order) > 0)
                .MaxBy(variant => variant.Order);
        }

        var summary = canonical.Summary;
        var notes = context.Notes.GetValueOrDefault(examId) ?? NoteCounts.None;
        var counts = summary["counts"]!.DeepClone().AsObject();
        counts["open_questions"] = notes.OpenQuestions;
        counts["open_info"] = notes.OpenInfo;
        counts["open_issues"] = notes.OpenIssues;
        var livePublished = published ?? receipt;
        return new JsonObject
        {
            ["exam_id"] = examId, ["title"] = summary["title"]?.DeepClone(), ["level"] = summary["level"]?.DeepClone(),
            ["audience"] = summary["audience"]?.DeepClone(), ["session"] = summary["session"]?.DeepClone(),
            ["deferred"] = context.Deferred.Contains(examId),
            ["variants"] = new JsonArray(ordered.Select(variant => (JsonNode)variant.Describe(publishedSet)).ToArray()),
            ["canonical"] = new JsonObject
            {
                ["variant"] = canonical.Variant, ["revision"] = canonical.Revision, ["origin"] = canonical.Origin,
                ["mode"] = pinned ? "pinned" : "auto",
                ["pinned_by"] = pinned ? pin!.PinnedBy : null,
                ["pinned_at"] = pinned ? pin!.PinnedAt.ToString("O", CultureInfo.InvariantCulture) : null,
                ["stale_pin"] = pin is not null && !pinned ? pin.Revision : null,
                ["auto_variant"] = auto.Variant, ["auto_revision"] = auto.Revision,
                ["newer"] = newer is null ? null : new JsonObject { ["variant"] = newer.Variant, ["revision"] = newer.Revision, ["origin"] = newer.Origin },
            },
            ["published_revision"] = published, ["receipt_revision"] = receipt,
            ["published_variant"] = livePublished is null ? null : ordered.FirstOrDefault(variant => variant.Revision == livePublished)?.Variant,
            ["progress_divergence"] = VariantOrder.IsProgress(auto.Variant) && livePublished is not null && livePublished != auto.Revision,
            ["review"] = summary["review"]!.DeepClone(),
            ["sections"] = summary["sections"]!.DeepClone(),
            ["counts"] = counts,
            ["audio"] = summary["audio"]!.DeepClone(),
            ["open_drafts"] = context.OpenDrafts.GetValueOrDefault(examId),
        };
    }

    private static AdminVariant? Base(AdminVariant variant, IReadOnlyCollection<AdminVariant> all)
    {
        var current = variant;
        for (var depth = 0; current.Origin == "admin" && current.BasedOn is not null && depth < 1000; depth++)
            current = all.FirstOrDefault(candidate => candidate.Revision == current.BasedOn) ?? current;
        return current.Origin == "admin" ? null : current;
    }

    /// <summary>Applies GET /v1/admin/exams filters to index entries.</summary>
    public static IEnumerable<JsonObject> Filter(IEnumerable<JsonObject> entries, IReadOnlyDictionary<string, string?> query)
    {
        bool? Flag(string name) => query.GetValueOrDefault(name) switch
        {
            null or "" => null,
            "true" or "1" => true,
            "false" or "0" => false,
            _ => throw new ExamException("INVALID_ADMIN_FILTER", 400, new JsonObject { ["filter"] = name }),
        };
        var level = query.GetValueOrDefault("level");
        var audience = query.GetValueOrDefault("audience");
        var text = query.GetValueOrDefault("q")?.Trim();
        var questions = Flag("has_questions");
        var ready = Flag("ready");
        var published = Flag("published");
        var deferred = Flag("deferred");
        return entries.Where(entry =>
            (string.IsNullOrEmpty(level) || string.Equals(entry["level"]?.ToString(), level, StringComparison.OrdinalIgnoreCase)) &&
            (string.IsNullOrEmpty(audience) || entry["audience"]?.ToString() == audience) &&
            (questions is null || (entry["counts"]!["open_questions"]!.GetValue<int>() > 0) == questions) &&
            (ready is null || entry["review"]!["ready_for_import"]!.GetValue<bool>() == ready) &&
            (published is null || (entry["published_revision"] is not null || entry["receipt_revision"] is not null) == published) &&
            (deferred is null || entry["deferred"]!.GetValue<bool>() == deferred) &&
            (string.IsNullOrEmpty(text) || $"{entry["exam_id"]} {entry["title"]} {entry["session"]?["label"]}".Contains(text, StringComparison.OrdinalIgnoreCase)));
    }
}
