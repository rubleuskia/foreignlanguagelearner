using System.IO.Compression;
using System.Security.Cryptography;
using System.Text.Json.Nodes;
using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class BookLibraryTests
{
    [Fact]
    public async Task RepackagingChangesTheArchiveKeyAndPreservesTheBookIdentity()
    {
        var area = Directory.CreateTempSubdirectory("fll-book-catalog-");
        try
        {
            var source = Path.Combine(area.FullName, "source");
            var book = Directory.CreateDirectory(Path.Combine(source, "lalka")).FullName;
            var package = Path.Combine(book, "example.book.zip");
            var output = Path.Combine(area.FullName, "output");
            var metadata = Path.Combine(area.FullName, "metadata.json");
            await File.WriteAllTextAsync(metadata, """{"lalka":{"author":"Bolesław Prus"}}""");
            Write(package, "Original");
            await BookLibrary.Prepare(source, output, metadata);
            var first = Read(output);
            Write(package, "Renamed");
            await BookLibrary.Prepare(source, output, metadata);
            var second = Read(output);
            Assert.Equal("lalka", first["id"]!.ToString());
            Assert.Equal(first["id"]!.ToString(), second["id"]!.ToString());
            Assert.NotEqual(first["sha256"]!.ToString(), second["sha256"]!.ToString());
            Assert.Equal(first["contentFingerprint"]!.ToString(), second["contentFingerprint"]!.ToString());
            Assert.Equal(Convert.ToHexStringLower(SHA256.HashData("A small story\0one"u8)), second["contentFingerprint"]!.ToString());
            Assert.Equal("Bolesław Prus", second["author"]!.ToString());
            Assert.Equal(1, second["chapterCount"]!.GetValue<int>());
            Write(Path.Combine(book, "duplicate.book.zip"), "Another");
            await Assert.ThrowsAsync<InvalidDataException>(() => BookLibrary.Prepare(source, output, metadata));
        }
        finally { area.Delete(recursive: true); }
    }

    [Theory]
    [InlineData("wszystkie trzy/ już zasłuchane leżą,", false)]
    [InlineData("w odległej rwany stronie./", false)]
    [InlineData("/ na boku / Otóż 3/2 i 1897/8.", true)]
    public async Task ATextWithVerseLineMarksIsRejected(string text, bool accepted)
    {
        var area = Directory.CreateTempSubdirectory("fll-book-catalog-");
        try
        {
            var source = Path.Combine(area.FullName, "source");
            var metadata = Path.Combine(area.FullName, "metadata.json");
            await File.WriteAllTextAsync(metadata, "{}");
            Write(Path.Combine(Directory.CreateDirectory(Path.Combine(source, "alicja")).FullName, "alicja.book.zip"), "Alicja", text);
            var prepare = () => BookLibrary.Prepare(source, Path.Combine(area.FullName, "output"), metadata);
            if (accepted) Assert.Equal(0, await prepare());
            else await Assert.ThrowsAsync<InvalidDataException>(prepare);
        }
        finally { area.Delete(recursive: true); }
    }

    private static JsonObject Read(string output) =>
        JsonNode.Parse(File.ReadAllText(Path.Combine(output, "catalog.json")))!["books"]![0]!.AsObject();

    private static void Write(string file, string title, string content = "A\u00A0small\n story")
    {
        using var output = File.Create(file);
        using var archive = new ZipArchive(output, ZipArchiveMode.Create);
        using (var manifest = new StreamWriter(archive.CreateEntry("manifest.json").Open()))
            manifest.Write($$"""{"title":"{{title}}","sourceLanguage":"pl","transcript":"book.txt","tracks":[{"id":"one"}]}""");
        using var text = new StreamWriter(archive.CreateEntry("book.txt").Open());
        text.Write(content);
    }
}
