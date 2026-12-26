using System.Text.Json;
using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class CiCoverageTests : IDisposable
{
    private static readonly string BaseSha = new('a', 40);
    private static readonly string HeadSha = new('b', 40);
    private readonly DirectoryInfo scratch = Directory.CreateTempSubdirectory("fll-ci-test-");

    [Theory]
    [InlineData("README.md", false)]
    [InlineData("docs/IOS_CI.md", false)]
    [InlineData("knowledgebase/CHANGELOG.md", false)]
    [InlineData("backend/cloud/handler.py", false)]
    [InlineData("infra/alignment/lib/cloud.ts", false)]
    [InlineData("tools/cloud_control/dotnet/ForeignLanguageLearner.CloudControl/Program.cs", false)]
    [InlineData("AGENTS.md", false)]
    [InlineData("CLAUDE.md", false)]
    [InlineData("GEMINI.md", false)]
    [InlineData(".cursor/rules/aws-agent-toolkit.mdc", false)]
    [InlineData(".gitignore", false)]
    [InlineData(".github/workflows/publish.yml", false)]
    [InlineData("Tests/Unit/BookFeatureTests.swift", false)]
    [InlineData("App/Views/ReaderView.swift", true)]
    [InlineData("App/ru.lproj/Localizable.strings", true)]
    [InlineData("App/Assets.xcassets/cover.imageset/image.png", true)]
    [InlineData("App/Info.plist", true)]
    [InlineData("App/ForeignLanguageLearner.entitlements", true)]
    [InlineData("Tests/UI/LibraryFlowTests.swift", true)]
    [InlineData("project.yml", true)]
    [InlineData("Package.swift", true)]
    [InlineData("Package.resolved", true)]
    [InlineData("scripts/bootstrap.sh", true)]
    [InlineData(".github/workflows/ci.yml", true)]
    [InlineData(".swiftpm/configuration/mirrors.json", true)]
    [InlineData("ForeignLanguageLearner.xcodeproj/project.pbxproj", true)]
    [InlineData("android/app/build.gradle.kts", false)]
    [InlineData("Tests/Fixtures/dictionary-v3.json", false)]
    public void PathSelectionMatchesIosInputs(string file, bool selected) => Assert.Equal(selected, CiCoverage.AffectsIos(file));

    [Theory]
    [InlineData("android/app/src/main/AndroidManifest.xml", true)]
    [InlineData("android/core/src/main/kotlin/Tokenizer.kt", true)]
    [InlineData("Tests/Fixtures/dictionary-v3.json", true)]
    [InlineData("tools/android-strings/convert_strings.py", true)]
    [InlineData("App/Views/ReaderView.swift", false)]
    [InlineData("App/ru.lproj/Localizable.strings", false)]
    [InlineData("Tests/Unit/BookFeatureTests.swift", false)]
    [InlineData("docs/ANDROID_IMPLEMENTATION_PLAN.md", false)]
    [InlineData(".github/workflows/ci.yml", false)]
    public void PathSelectionMatchesAndroidInputs(string file, bool selected) => Assert.Equal(selected, CiCoverage.AffectsAndroid(file));

    [Theory]
    [InlineData("pull_request", "main", "App/View.swift", true, true, false)]
    [InlineData("pull_request", "release", "App/View.swift", false, true, false)]
    [InlineData("pull_request", "main", "backend/handler.py", false, false, false)]
    [InlineData("pull_request", "main", "Tests/Unit/Test.swift", false, true, false)]
    [InlineData("pull_request", "main", "android/app/build.gradle.kts", false, false, true)]
    [InlineData("pull_request", "main", "Tests/Fixtures/backup-v1.json", false, true, true)]
    [InlineData("push", "main", "App/View.swift", false, true, false)]
    [InlineData("push", "main", "Tests/Unit/Test.swift", false, true, false)]
    [InlineData("push", "main", "Tests/UI/Test.swift", false, true, false)]
    [InlineData("push", "main", "project.yml", false, true, false)]
    [InlineData("push", "main", "tools/deployment/dotnet/ForeignLanguageLearner.Release/IosCi.cs", false, true, false)]
    [InlineData("push", "main", "tools/subtitle-aligner/align.py", false, false, false)]
    [InlineData("push", "main", ".github/workflows/ci.yml", false, true, false)]
    [InlineData("pull_request", "main", ".github/workflows/ci.yml", true, true, false)]
    [InlineData("pull_request", "main", ".github/workflows/publish.yml", false, false, false)]
    [InlineData("push", "main", "android/README.md", false, false, true)]
    public async Task DiffSelectsAppropriateCoverage(string name, string target, string path, bool ui, bool ios, bool android)
    {
        var payload = Event(new
        {
            before = BaseSha, after = HeadSha, pull_request = new { @base = new { @ref = target, sha = BaseSha }, head = new { sha = HeadSha } },
        });
        Assert.Equal(new CiSelection(ui, ios, android), await CiCoverage.Select(name, payload, (baseSha, headSha) =>
        {
            Assert.Equal(BaseSha, baseSha);
            Assert.Equal(HeadSha, headSha);
            return Task.FromResult(new[] { path });
        }));
    }

    [Theory]
    [InlineData("workflow_dispatch")]
    [InlineData("workflow_call")]
    [InlineData("push")]
    public async Task ExplicitRunsAndInitialPushKeepUnitCoverage(string name)
    {
        var payload = Event(new { before = new string('0', 40), after = HeadSha });
        Assert.Equal(new CiSelection(RunUi: false, RunIosTests: true, RunAndroid: true),
            await CiCoverage.Select(name, payload, (_, _) => throw new InvalidOperationException()));
    }

    [Fact]
    public async Task InvalidEventsFailInsteadOfDisablingCoverage()
    {
        foreach (var name in new[] { "push", "pull_request" })
            await Assert.ThrowsAsync<KeyNotFoundException>(() => CiCoverage.Select(name, Event(new { }), (_, _) => throw new InvalidOperationException()));
        foreach (var sha in new[] { "", "--bad-option", "HEAD", "bad" })
            await Assert.ThrowsAsync<ArgumentException>(() => CiCoverage.ChangedPaths(new Git(scratch.FullName), sha, HeadSha));
    }

    private static GitHubEvent Event(object payload) => JsonSerializer.Deserialize<GitHubEvent>(JsonSerializer.Serialize(payload))!;

    [Fact]
    public async Task MergeBaseDiffExcludesUnrelatedMainChanges()
    {
        var git = await CreateRepository();
        await git.Run("switch", "-qc", "docs-pr");
        File.WriteAllText(Path.Combine(scratch.FullName, "docs", "note with spaces.md"), "changed docs");
        var head = await Commit(git);
        await git.Run("switch", "-q", "main");
        File.WriteAllText(Path.Combine(scratch.FullName, "App", "View.swift"), "unrelated main update");
        var @base = await Commit(git);
        Assert.Equal(new[] { "docs/note with spaces.md" }, await CiCoverage.ChangedPaths(git, @base, head));
    }

    [Fact]
    public async Task RenameOutOfAppIncludesDeletedIosPath()
    {
        var git = await CreateRepository();
        var @base = (await git.Run("rev-parse", "HEAD")).Trim();
        await git.Run("mv", "App/View.swift", "docs/moved view.md");
        var head = await Commit(git);
        Assert.Equal(new[] { "App/View.swift", "docs/moved view.md" }, await CiCoverage.ChangedPaths(git, @base, head));
    }

    private async Task<Git> CreateRepository()
    {
        var git = new Git(scratch.FullName);
        await git.Run("init", "-q", "-b", "main");
        Directory.CreateDirectory(Path.Combine(scratch.FullName, "App"));
        Directory.CreateDirectory(Path.Combine(scratch.FullName, "docs"));
        File.WriteAllText(Path.Combine(scratch.FullName, "App", "View.swift"), "initial app");
        File.WriteAllText(Path.Combine(scratch.FullName, "docs", "note with spaces.md"), "initial docs");
        await Commit(git);
        return git;
    }

    private static async Task<string> Commit(Git git)
    {
        await git.Run("add", "--all");
        await git.Run("-c", "user.name=CI", "-c", "user.email=ci@example.test", "commit", "-qm", "fixture");
        return (await git.Run("rev-parse", "HEAD")).Trim();
    }

    public void Dispose() => scratch.Delete(recursive: true);
}
