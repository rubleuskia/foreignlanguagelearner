using ForeignLanguageLearner.PrivateCloud;
using System.IO.Compression;
using ForeignLanguageLearner.Books;
using Xunit;

namespace ForeignLanguageLearner.PrivateCloud.Tests;

public sealed class EpubExtractionTests
{
    [Fact]
    public void SpineOrderNotesMetadataAndParagraphsArePreserved()
    {
        var root = Directory.CreateTempSubdirectory("epub-extraction-").FullName;
        try
        {
            var path = Path.Combine(root, "fixture.epub");
            using (var epub = ZipFile.Open(path, ZipArchiveMode.Create))
            {
                Add(epub, "mimetype", "application/epub+zip");
                Add(epub, "META-INF/container.xml", """<container><rootfiles><rootfile full-path="EPUB/package.opf"/></rootfiles></container>""");
                Add(epub, "EPUB/package.opf", """
                    <package><metadata><title>Book</title><language>pl</language><creator>Author</creator></metadata>
                    <manifest><item id="second" href="second.xhtml" media-type="application/xhtml+xml"/>
                    <item id="first" href="first.xhtml" media-type="application/xhtml+xml"/>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest>
                    <spine><itemref idref="nav"/><itemref idref="first"/><itemref idref="second"/></spine></package>
                    """);
                Add(epub, "EPUB/first.xhtml", """
                    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
                    <h2>Pierwszy</h2><p>To <em>ważne</em><a epub:type="noteref">1</a>, nie roz<em>dzielaj</em>.</p><aside epub:type="footnote">Not narrated</aside>
                    </body></html>
                    """);
                Add(epub, "EPUB/second.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><body><h2>Drugi</h2><p>Zażółć gęślą.</p></body></html>""");
            }
            var result = EpubReadingText.Extract(path, false);
            Assert.Equal(new[] { "EPUB/first.xhtml", "EPUB/second.xhtml" }, result.Sections.Select(section => section.Href));
            Assert.Equal("Pierwszy\n\nTo ważne, nie rozdzielaj.", result.Sections[0].Text);
            Assert.Equal("Drugi\n\nZażółć gęślą.", result.Sections[1].Text);
            Assert.Equal("Author", Assert.Single(result.Creators));
            Assert.Equal("EPUB/nav.xhtml", Assert.Single(result.Skipped).Href);
        }
        finally { Directory.Delete(root, true); }
    }

    private static void Add(ZipArchive epub, string path, string text)
    {
        using var writer = new StreamWriter(epub.CreateEntry(path).Open());
        writer.Write(text);
    }
}
