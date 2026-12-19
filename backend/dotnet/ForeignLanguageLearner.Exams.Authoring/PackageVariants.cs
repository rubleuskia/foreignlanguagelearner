using System.Globalization;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace ForeignLanguageLearner.Exams.Authoring;

/// <summary>
/// One package of an exam available to the administrator. Origin "sources" is a digitizer package
/// from ExamSources, "store" a revision imported into the site database, "admin" a revision
/// published from an admin draft. Summary comes from <see cref="PackageSummary.Build"/>.
/// </summary>
public sealed record AdminVariant(
    string ExamId, string Variant, string Revision, string Origin, DateTimeOffset? ModifiedAt, string? BasedOn, JsonObject Summary)
{
    public VariantOrder.Key Order => VariantOrder.Of(Variant, Origin, ModifiedAt);

    public JsonObject Describe(ISet<string> published) => new()
    {
        ["variant"] = Variant, ["revision"] = Revision, ["origin"] = Origin,
        ["date"] = Order.Date?.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
        ["modified_at"] = ModifiedAt?.ToString("O", CultureInfo.InvariantCulture),
        ["review_state"] = Summary["review"]?["state"]?.DeepClone(), ["published"] = published.Contains(Revision), ["based_on"] = BasedOn,
    };
}

/// <summary>
/// Decision 7: the newest package is canonical by default. Admin publications are newer than any
/// digitizer package (decision 9); dated variants (native-YYYYMMDD, native-progress-YYYYMMDD[-rN])
/// are newer than undated ones and ordered by date, then rN; undated variants by exam.json mtime.
/// </summary>
public static partial class VariantOrder
{
    public readonly record struct Key(int Tier, DateOnly? Date, int Round, long Sequence, long Modified) : IComparable<Key>
    {
        public int CompareTo(Key other)
        {
            var result = Tier.CompareTo(other.Tier);
            if (result == 0) result = Nullable.Compare(Date, other.Date);
            if (result == 0) result = Round.CompareTo(other.Round);
            if (result == 0) result = Sequence.CompareTo(other.Sequence);
            if (result == 0) result = Modified.CompareTo(other.Modified);
            return result;
        }
    }

    public static Key Of(string variant, string origin, DateTimeOffset? modified)
    {
        var mtime = modified?.ToUnixTimeMilliseconds() ?? 0;
        var admin = AdminPattern().Match(variant);
        if (origin == "admin" || admin.Success)
            return new(2, null, 0, admin.Success ? long.Parse(admin.Groups[1].Value, CultureInfo.InvariantCulture) : 0, mtime);
        var dated = DatedPattern().Match(variant);
        if (dated.Success && DateOnly.TryParseExact(dated.Groups[2].Value, "yyyyMMdd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date))
            return new(1, date, dated.Groups[3].Success ? int.Parse(dated.Groups[3].Value, CultureInfo.InvariantCulture) : 0, 0, mtime);
        return new(0, null, 0, 0, mtime);
    }

    public static bool IsProgress(string variant) => variant.StartsWith("native-progress-", StringComparison.Ordinal);

    /// <summary>Name of a package directory without its exam-id prefix.</summary>
    public static string VariantName(string examId, string directoryName) =>
        directoryName.StartsWith(examId + "-", StringComparison.Ordinal) && directoryName.Length > examId.Length + 1
            ? directoryName[(examId.Length + 1)..] : directoryName;

    public static string NextAdminVariant(IEnumerable<string> variants) =>
        "admin-" + (variants.Select(name => AdminPattern().Match(name)).Where(match => match.Success)
            .Select(match => int.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture)).DefaultIfEmpty(0).Max() + 1)
            .ToString(CultureInfo.InvariantCulture);

    [GeneratedRegex(@"\A(native|native-progress)-(\d{8})(?:-r(\d+))?\z", RegexOptions.CultureInvariant)]
    private static partial Regex DatedPattern();

    [GeneratedRegex(@"\Aadmin-(\d{1,9})\z", RegexOptions.CultureInvariant)]
    private static partial Regex AdminPattern();
}
