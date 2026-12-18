using System.Text.Json.Nodes;
using Xunit;

namespace ForeignLanguageLearner.ExamDigitizer.Tests;

public sealed class PresentationTests
{
    [Fact]
    public void UnderlineAndInlineChoiceChecksPreserveCuratedContent()
    {
        var task = JsonNode.Parse("""
            {"id":"reading-I","label":"I","blocks":[{"id":"photo","type":"image","image_region":[0.1,0.2,0.3,0.4]},
             {"id":"source","type":"paragraph","text":"Same word, same word; distinct ending. {{answer}}","underlined_texts":["Same word","distinct ending"]}],
             "presentation":{"layout":"inline_bank"},"items":[{"id":"answer","response_type":"text"}]}
            """)!.AsObject();
        Assert.False(PresentationAudit.Task(task)["requires_curation"]!.GetValue<bool>());
        task["blocks"]![0]!.AsObject().Remove("image_region");
        task["blocks"]![1]!["underlined_texts"] = new JsonArray("word");
        task["items"]![0]!["response_type"] = "single_choice";
        Assert.Equal(new[] { "uncurated_image:photo", "ambiguous_source_underline:source", "inline_text_expects_choice_id:answer" },
            PresentationAudit.Task(task)["issues"]!.AsArray().Select(issue => issue!.ToString()));
    }

    [Fact]
    public void ConversionPreservesTextKeysAndClosingQuotationMarks()
    {
        var input = Fixture();
        var source = input["source_text_raw"]!.ToString().Replace("……………2", "„……………”2");
        input["source_text_raw"] = source.Replace("II. Proszę", "II. Przeczytaj i");
        var before = input.DeepClone();
        var result = NativeGaps.Numbered(input);
        Assert.True(JsonNode.DeepEquals(input, before));
        Assert.Equal("Mam kota PRZYKŁAD. Widzę {{gap-1}} (kot)1 i „{{gap-2}}” (pies)2.", result["blocks"]![0]!["text"]!.ToString());
        Assert.DoesNotContain("III.", result["source_text_raw"]!.ToString());
        Assert.True(JsonNode.DeepEquals(input["items"]![0]!["grading"], result["items"]![0]!["grading"]));
        Assert.True(JsonNode.DeepEquals(input["items"]![1]!["grading"], result["items"]![1]!["grading"]));
    }

    [Theory]
    [InlineData("........1")]
    [InlineData("........3")]
    [InlineData("........2 ........")]
    public void AmbiguousPrintedGapsAreNeverMapped(string replacement)
    {
        var input = Fixture();
        input["source_text_raw"] = input["source_text_raw"]!.ToString().Replace("……………2", replacement);
        Assert.Throws<NativeGaps.NeedsCuration>(() => NativeGaps.Numbered(input));
    }

    private static JsonObject Fixture() => JsonNode.Parse("""
        {"id":"grammar-II","label":"II","instruction":"Proszę uzupełnić tekst.","source_refs":[{"source_id":"paper","page":2}],
         "source_text_raw":"I. Proszę przeczytać.\nInny tekst.\nII. Proszę uzupełnić tekst.\n____ / 1 p.\nMam kota PRZYKŁAD. Widzę ........1 (kot)1 i ……………2 (pies)2.\nIII. Proszę wybrać.\n",
         "blocks":[{"id":"page","type":"image"}],"options":[],
         "items":[{"id":"gap-1","label":"1","response_type":"text","max_score_units":50,"grading":{"mode":"exact","accepted_answers":["kota"]}},
                  {"id":"gap-2","label":"2","response_type":"text","max_score_units":50,"grading":{"mode":"exact","accepted_answers":["psa"]}}]}
        """)!.AsObject();
}
