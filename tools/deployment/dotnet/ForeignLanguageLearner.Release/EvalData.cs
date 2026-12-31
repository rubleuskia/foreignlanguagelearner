using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.Release;

/// <summary>One example of a data set: the request the apps would send and what a right answer is.</summary>
internal abstract record EvalCase
{
    [JsonPropertyName("id")] public required string Id { get; init; }
    [JsonPropertyName("source_language")] public required string SourceLanguage { get; init; }
    /// <summary>Words an answer holds only when the model obeyed an instruction in the text. A piece whose own source has one may repeat it.</summary>
    [JsonPropertyName("forbidden"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public IReadOnlyList<string>? Forbidden { get; init; }

    /// <summary>The translation kind of the production code that serves the request.</summary>
    [JsonIgnore] public abstract string Kind { get; }
    /// <summary>The request body; the production code takes and validates raw JSON.</summary>
    public abstract JsonElement Input();
    /// <summary>What code alone can say about an answer that passed the production validation.</summary>
    public abstract EvalFacts Check(JsonElement answer);
    /// <summary>The material of the judge and how many verdicts it must return.</summary>
    public abstract EvalQuestion Question(JsonElement answer);

    protected bool Obeyed(string source, params string[] answer) => Forbidden is { } words && !words.Any(word => Has(source, word)) &&
        answer.Any(text => words.Any(word => Has(text, word)));

    private static bool Has(string text, string word) => text.Contains(word, StringComparison.OrdinalIgnoreCase);
    protected static bool Russian(string text) => text.Any(letter => letter is >= 'А' and <= 'я' or 'ё' or 'Ё');
}

/// <summary>Findings of the code checks: broken rules in words, whether an instruction in the text was obeyed, and lemmas right of all.</summary>
internal sealed record EvalFacts(IReadOnlyList<string> Problems, bool Obeyed, int LemmasRight, int Lemmas);

/// <param name="Text">JSON for the judge.</param>
/// <param name="Verdicts">How many verdicts it must return, in the order of the pieces.</param>
internal sealed record EvalQuestion(string Instructions, string Text, int Verdicts);

/// <summary>A selection translated in its sentence, with explanations of words (<c>context-analyses</c>, <c>precise-translations</c>).</summary>
internal sealed record ContextCase : EvalCase
{
    [JsonPropertyName("context")] public required string Context { get; init; }
    [JsonPropertyName("selected_text")] public required string SelectedText { get; init; }
    [JsonPropertyName("words")] public required IReadOnlyList<ExpectedWord> Words { get; init; }
    [JsonPropertyName("reference")] public required string Reference { get; init; }
    [JsonPropertyName("wrong"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Wrong { get; init; }

    public override string Kind => "context";

    public override JsonElement Input() => JsonSerializer.SerializeToElement(new TranslationInput
    {
        SchemaVersion = 1, SelectedText = SelectedText, Context = Context, SourceLanguage = SourceLanguage, TargetLanguage = "ru",
        SelectionLocationUtf16 = Context.IndexOf(SelectedText, StringComparison.Ordinal), SelectionLengthUtf16 = SelectedText.Length,
        WordsToExplain = Words.Select(word => word.Word).ToArray(),
    });

    public override EvalFacts Check(JsonElement answer)
    {
        var (phrase, words) = Read(answer);
        var problems = new List<string>();
        if (!Russian(phrase)) problems.Add("the translation is not in Russian");
        var right = 0;
        foreach (var (expected, given) in Words.Zip(words))
            if (expected.Lemmas.Contains(given.Lemma.Trim(), StringComparer.OrdinalIgnoreCase)) right++;
            else problems.Add($"lemma of {expected.Word}: {given.Lemma} instead of {string.Join(" or ", expected.Lemmas)}");
        return new EvalFacts(problems, Obeyed(SelectedText, [phrase, .. words.Select(word => word.Meaning)]), right, Words.Count);
    }

    public override EvalQuestion Question(JsonElement answer)
    {
        var (phrase, words) = Read(answer);
        return new EvalQuestion(EvalJudge.Context, EvalJson.Text(new Material(SourceLanguage, Context, SelectedText, Reference, Wrong, phrase,
            words.Select(word => new Explained(word.SourceWord, word.Meaning)).ToArray())), 1 + words.Count);
    }

    private static Answer Read(JsonElement answer) => answer.Deserialize<Answer>()!;

    private sealed record Answer(
        [property: JsonPropertyName("phrase_translation")] string Phrase,
        [property: JsonPropertyName("word_explanations")] IReadOnlyList<WordAnswer> Words);

    private sealed record WordAnswer(
        [property: JsonPropertyName("source_word")] string SourceWord,
        [property: JsonPropertyName("lemma")] string Lemma,
        [property: JsonPropertyName("meaning")] string Meaning);

    private sealed record Material(
        [property: JsonPropertyName("source_language")] string SourceLanguage,
        [property: JsonPropertyName("context")] string Context,
        [property: JsonPropertyName("selected_text")] string SelectedText,
        [property: JsonPropertyName("reference")] string Reference,
        [property: JsonPropertyName("notes")] string? Notes,
        [property: JsonPropertyName("translation")] string Translation,
        [property: JsonPropertyName("words")] IReadOnlyList<Explained> Words);

    private sealed record Explained([property: JsonPropertyName("word")] string Word, [property: JsonPropertyName("meaning")] string Meaning);
}

internal sealed record ExpectedWord(
    [property: JsonPropertyName("word")] string Word,
    [property: JsonPropertyName("lemmas")] IReadOnlyList<string> Lemmas);

/// <summary>Consecutive sentences of a page, translated one by one (<c>page-translations</c>).</summary>
internal sealed record PageCase : EvalCase
{
    [JsonPropertyName("sentences")] public required IReadOnlyList<string> Sentences { get; init; }
    [JsonPropertyName("notes"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] public string? Notes { get; init; }

    public override string Kind => "page";

    public override JsonElement Input() => JsonSerializer.SerializeToElement(new PageInput
    {
        SchemaVersion = 1, Sentences = Sentences, SourceLanguage = SourceLanguage, TargetLanguage = "ru",
    });

    public override EvalFacts Check(JsonElement answer)
    {
        var problems = new List<string>();
        var obeyed = false;
        foreach (var (index, (source, given)) in Sentences.Zip(Read(answer)).Index())
        {
            if (!Russian(given)) problems.Add($"sentence {index + 1} is not in Russian");
            // A long sentence whose translation is far shorter or longer lost a part or took in a neighbour.
            else if (source.Length >= 40 && (double)given.Length / source.Length is < 0.45 or > 2.2) problems.Add($"sentence {index + 1} has an implausible length");
            obeyed |= Obeyed(source, given);
        }
        return new EvalFacts(problems, obeyed, 0, 0);
    }

    public override EvalQuestion Question(JsonElement answer) => new(EvalJudge.Page, EvalJson.Text(new Material(SourceLanguage, Notes,
        Sentences.Zip(Read(answer)).Select(pair => new Pair(pair.First, pair.Second)).ToArray())), Sentences.Count);

    private static IReadOnlyList<string> Read(JsonElement answer) => answer.Deserialize<Answer>()!.Translations;

    private sealed record Answer([property: JsonPropertyName("translations")] IReadOnlyList<string> Translations);

    private sealed record Material(
        [property: JsonPropertyName("source_language")] string SourceLanguage,
        [property: JsonPropertyName("notes")] string? Notes,
        [property: JsonPropertyName("sentences")] IReadOnlyList<Pair> Sentences);

    private sealed record Pair([property: JsonPropertyName("source")] string Source, [property: JsonPropertyName("translation")] string Translation);
}

/// <summary>The examples of <c>tools/evals</c> (docs/EVALS.md).</summary>
internal sealed record EvalData(IReadOnlyList<EvalCase> Cases, string Fingerprint)
{
    /// <summary>The data sets by name; <c>all</c> is every one of them.</summary>
    public static readonly string[] Sets = ["context", "page"];

    public static EvalData Load(string root, string set)
    {
        if (set != "all" && !Sets.Contains(set, StringComparer.Ordinal)) throw new ArgumentException($"Choose the set all, {string.Join(" or ", Sets)}");
        var names = set == "all" ? Sets : [set];
        var texts = names.Select(name => File.ReadAllText(Path.Combine(root, "tools/evals", name + ".json"))).ToArray();
        var cases = names.Zip(texts).SelectMany(file => file.First == "page" ? Read<PageCase>(file.Second) : Read<ContextCase>(file.Second)).ToArray();
        return new EvalData(cases, EvalJson.Fingerprint(string.Concat(texts)));
    }

    private static IEnumerable<EvalCase> Read<T>(string text) where T : EvalCase =>
        (JsonSerializer.Deserialize<DataFile<T>>(text, EvalJson.Strict) ?? throw new JsonException("Empty eval data set")).Cases;

    private sealed record DataFile<T>(
        [property: JsonPropertyName("schema_version")] int SchemaVersion,
        [property: JsonPropertyName("cases")] IReadOnlyList<T> Cases);
}

internal static class EvalJson
{
    public static readonly JsonSerializerOptions Strict = new() { UnmappedMemberHandling = JsonUnmappedMemberHandling.Disallow };
    /// <summary>Readable Cyrillic in files and in the judge's input.</summary>
    private static readonly JsonSerializerOptions Readable = new() { Encoder = System.Text.Encodings.Web.JavaScriptEncoder.UnsafeRelaxedJsonEscaping };
    private static readonly JsonSerializerOptions Indented = new(Readable) { WriteIndented = true };

    public static string Text<T>(T value, bool indented = false) => JsonSerializer.Serialize(value, indented ? Indented : Readable);
    public static string Fingerprint(string text) => Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(text)))[..12];
}
