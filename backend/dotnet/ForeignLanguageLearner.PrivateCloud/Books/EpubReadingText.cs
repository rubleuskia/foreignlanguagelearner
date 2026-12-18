using System.IO.Compression;
using System.Text;
using System.Xml;
using System.Xml.Linq;
using ForeignLanguageLearner.Cloud;

namespace ForeignLanguageLearner.PrivateCloud;

internal sealed record EpubSection(string Href, string[] Headings, string Text, string RawText);
internal sealed record EpubSkipped(string Href, string Reason);
internal sealed record EpubExtraction(string Title, string Language, string[] Creators, List<EpubSection> Sections, List<EpubSkipped> Skipped);

internal static class EpubReadingText
{
    private static readonly XNamespace Epub = "http://www.idpf.org/2007/ops";
    private static readonly HashSet<string> Blocks = ["p", "div", "section", "article", "blockquote", "li", "dt", "dd", "tr", "h1", "h2", "h3", "h4", "h5", "h6"];
    private static readonly HashSet<string> Notes = ["noteref", "footnote", "endnote", "footnotes", "endnotes", "pagebreak"];

    public static string Read(string path, bool wolneLektury) =>
        string.Join(' ', Extract(path, wolneLektury).Sections.Select(section => section.RawText));

    public static EpubExtraction Extract(string path, bool wolneLektury)
    {
        try
        {
            using var archive = ZipFile.OpenRead(path);
            if (archive.Entries.Count > 5000 || archive.Entries.Select(item => item.FullName).Distinct(StringComparer.Ordinal).Count() != archive.Entries.Count ||
                archive.Entries.Sum(item => item.Length) > 200_000_000) throw Invalid();
            using (var MIME = new StreamReader(Entry(archive, "mimetype").Open()))
                if (MIME.ReadToEnd().Trim() != "application/epub+zip") throw Invalid();
            var container = Xml(archive, "META-INF/container.xml");
            var entry = container.Descendants().FirstOrDefault(element => element.Name.LocalName == "rootfile")?.Attribute("full-path")?.Value ?? throw Invalid();
            var packagePath = Reference("", entry);
            var package = Xml(archive, packagePath);
            var manifest = Element(package, "manifest").Elements().ToDictionary(item => Attribute(item, "id"), StringComparer.Ordinal);
            var spine = Element(package, "spine");
            var metadata = package.Elements().FirstOrDefault(element => element.Name.LocalName == "metadata");
            var title = metadata?.Elements().FirstOrDefault(element => element.Name.LocalName == "title")?.Value ?? "";
            var language = metadata?.Elements().FirstOrDefault(element => element.Name.LocalName == "language")?.Value ?? "";
            var creators = metadata?.Elements().Where(element => element.Name.LocalName == "creator").Select(element => element.Value).ToArray() ?? [];
            var sections = new List<EpubSection>();
            var skipped = new List<EpubSkipped>();
            foreach (var reference in spine.Elements())
            {
                if (!manifest.TryGetValue(Attribute(reference, "idref"), out var item)) throw Invalid();
                var href = Reference(packagePath, Attribute(item, "href"));
                if (reference.Attribute("linear")?.Value == "no" || Tokens(item.Attribute("properties")?.Value).Contains("nav"))
                { skipped.Add(new EpubSkipped(href, "non-linear or navigation")); continue; }
                if (Attribute(item, "media-type") != "application/xhtml+xml") throw Invalid();
                if (wolneLektury && Path.GetFileName(href) is "title.xhtml" or "annotations.xhtml" or "support.xhtml" or "last.xhtml")
                { skipped.Add(new EpubSkipped(href, "Wolne Lektury front/back matter")); continue; }
                var body = Element(Xml(archive, href), "body");
                if (wolneLektury)
                {
                    var bookText = body.DescendantsAndSelf().FirstOrDefault(element => element.Attribute("id")?.Value == "book-text");
                    if (bookText is null) { skipped.Add(new EpubSkipped(href, "outside Wolne Lektury book-text")); continue; }
                    body = bookText;
                }
                var content = new StringBuilder();
                Append(body, content, wolneLektury, 0);
                var raw = content.ToString().Replace("\u00ad", "", StringComparison.Ordinal);
                var text = Paragraphs(raw);
                if (text.Length == 0) { skipped.Add(new EpubSkipped(href, "empty after cleanup")); continue; }
                var headings = body.DescendantsAndSelf().Where(element => element.Name.LocalName is "h1" or "h2" or "h3" or "h4" or "h5" or "h6")
                    .Select(element => { var heading = new StringBuilder(); Append(element, heading, wolneLektury, 0); return Paragraphs(heading.ToString()); }).ToArray();
                sections.Add(new EpubSection(href, headings, text, raw));
            }
            if (sections.Count == 0) throw Invalid();
            return new EpubExtraction(title, language, creators, sections, skipped);
        }
        catch (Exception error) when (error is InvalidDataException or IOException or XmlException or ArgumentException)
        {
            throw Invalid();
        }
    }

    private static string Paragraphs(string text) => string.Join("\n\n",
        System.Text.RegularExpressions.Regex.Split(text.Replace("\u00ad", "", StringComparison.Ordinal), @"\n\s*\n")
            .Select(ForeignLanguageLearner.Alignment.BookTimings.Clean).Where(value => value.Length > 0));

    private static void Append(XElement element, StringBuilder builder, bool wolneLektury, int depth)
    {
        if (depth > 256 || builder.Length > 10_000_000) throw Invalid();
        var tag = element.Name.LocalName;
        var role = element.Attribute("role")?.Value;
        if (tag is "script" or "style" or "nav" or "rt" or "rp" || Tokens(element.Attribute(Epub + "type")?.Value).Any(Notes.Contains) ||
            role is "doc-noteref" or "doc-footnote" or "doc-endnote" or "doc-pagebreak" ||
            element.Attribute("hidden") is not null || element.Attribute("aria-hidden")?.Value == "true" ||
            (wolneLektury && (Tokens(element.Attribute("class")?.Value).Contains("fundraising") ||
                (tag == "a" && element.Attribute("href")?.Value.Contains("annotations.xhtml#", StringComparison.Ordinal) == true)))) return;
        if (tag is "br" or "hr") { builder.Append('\n'); return; }
        var block = Blocks.Contains(tag);
        if (block) builder.Append("\n\n");
        foreach (var node in element.Nodes())
        {
            if (node is XElement item) Append(item, builder, wolneLektury, depth + 1);
            else if (node is XText text) builder.Append(text.Value);
        }
        if (block) builder.Append("\n\n");
    }

    private static XElement Xml(ZipArchive archive, string path)
    {
        using var stream = Entry(archive, path).Open();
        using var xml = new StreamReader(stream, detectEncodingFromByteOrderMarks: true);
        var source = xml.ReadToEnd();
        if (source.Contains("<!ENTITY", StringComparison.OrdinalIgnoreCase)) throw Invalid();
        using var input = new StringReader(source);
        using var reader = XmlReader.Create(input, new XmlReaderSettings
        {
            DtdProcessing = DtdProcessing.Ignore, XmlResolver = null, MaxCharactersInDocument = 10_000_000,
        });
        return XElement.Load(reader, LoadOptions.PreserveWhitespace);
    }

    private static ZipArchiveEntry Entry(ZipArchive archive, string path) =>
        archive.GetEntry(path) is { Length: <= 10_000_000 } entry ? entry : throw Invalid();
    private static XElement Element(XElement root, string name) =>
        root.Elements().FirstOrDefault(element => element.Name.LocalName == name) ?? throw Invalid();
    private static string Attribute(XElement element, string name) => element.Attribute(name)?.Value ?? throw Invalid();
    private static string[] Tokens(string? value) => (value ?? "").Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);

    private static string Reference(string parent, string href)
    {
        var path = href.Split('#', 2)[0];
        if (path.Contains('?') || path.StartsWith("//", StringComparison.Ordinal) || path.Split('/')[0].Contains(':')) throw Invalid();
        path = Uri.UnescapeDataString(path);
        if (path.StartsWith('/') || path.Contains('\\') || path.Contains('\0')) throw Invalid();
        var entries = parent.Split('/').SkipLast(1).ToList();
        foreach (var piece in path.Split('/', StringSplitOptions.RemoveEmptyEntries))
        {
            if (piece == ".") continue;
            if (piece == "..")
            {
                if (entries.Count == 0) throw Invalid();
                entries.RemoveAt(entries.Count - 1);
            }
            else entries.Add(piece);
        }
        return entries.Count == 0 ? throw Invalid() : string.Join('/', entries);
    }

    private static CloudException Invalid() => new("INVALID_TEXT");
}
