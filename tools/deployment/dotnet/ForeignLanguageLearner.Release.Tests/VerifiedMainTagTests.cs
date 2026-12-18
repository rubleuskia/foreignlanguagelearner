using Xunit;

namespace ForeignLanguageLearner.Release.Tests;

public sealed class VerifiedMainTagTests : IDisposable
{
    private const string CiUrl = "https://github.com/rubleuskia/foreignlanguagelearner/actions/runs/719";
    private readonly DirectoryInfo scratch = Directory.CreateTempSubdirectory("fll-release-tag-test-");

    [Fact]
    public async Task TagsTheTestedCommitWithStableMetadataAndReusesAnIdenticalRemoteTag()
    {
        var root = Directory.CreateDirectory(Path.Combine(scratch.FullName, "repo")).FullName;
        var origin = Directory.CreateDirectory(Path.Combine(scratch.FullName, "origin")).FullName;
        await new Git(origin).Run("init", "--bare", "-q");
        var git = new Git(root);
        await git.Run("init", "-q", "-b", "main");
        await git.Run("remote", "add", "origin", origin);
        var backend = Directory.CreateDirectory(Path.Combine(root, "backend"));
        var version = Path.Combine(backend.FullName, "VERSION");
        await File.WriteAllTextAsync(version, "1.2.3\n");
        await git.Run("add", "backend/VERSION");
        await git.Run("-c", "user.name=CI", "-c", "user.email=ci@example.test", "commit", "-qm", "fixture");
        var sha = (await git.Run("rev-parse", "HEAD")).Trim();
        await File.WriteAllTextAsync(version, "0.0.5\n");

        await VerifiedMainTag.Run(root, "push", "main", sha, "17", CiUrl);
        await VerifiedMainTag.Run(root, "push", "main", sha, "17", CiUrl);
        const string reference = "refs/tags/v1.2.3-backend.17";
        var remoteGit = new Git(origin);
        Assert.Equal("tag", (await remoteGit.Run("cat-file", "-t", reference)).Trim());
        Assert.Equal(sha, (await remoteGit.Run("rev-parse", $"{reference}^{{commit}}")).Trim());
        Assert.Equal($$"""{"ci_run_number":17,"ci_url":"{{CiUrl}}","commit":"{{sha}}","schema_version":1,"version":"1.2.3"}""",
            (await remoteGit.Run("for-each-ref", "--format=%(contents)", reference)).Trim());
        await Assert.ThrowsAsync<InvalidOperationException>(() => VerifiedMainTag.Run(root, "push", "main", sha, "17", CiUrl + "9"));
        await Assert.ThrowsAsync<InvalidOperationException>(() => VerifiedMainTag.Run(root, "push", "main", new string('b', 40), "17", CiUrl));
        const string lightweight = "refs/tags/v1.2.3-backend.18";
        await git.Run("tag", "v1.2.3-backend.18", sha);
        await git.Run("push", "origin", lightweight);
        await Assert.ThrowsAsync<InvalidOperationException>(() => VerifiedMainTag.Run(root, "push", "main", sha, "18", CiUrl));
        Assert.Equal(sha, (await remoteGit.Run("rev-parse", lightweight)).Trim());
    }

    [Theory]
    [InlineData("01.0.1")]
    [InlineData("0.0.1.extra")]
    [InlineData("0.0.1\n0.0.2")]
    public async Task InvalidCommittedVersionIsRejected(string version)
    {
        var git = new Git(scratch.FullName);
        await git.Run("init", "-q", "-b", "main");
        var backend = Directory.CreateDirectory(Path.Combine(scratch.FullName, "backend"));
        await File.WriteAllTextAsync(Path.Combine(backend.FullName, "VERSION"), version + "\n");
        await git.Run("add", "backend/VERSION");
        await git.Run("-c", "user.name=CI", "-c", "user.email=ci@example.test", "commit", "-qm", "fixture");
        var sha = (await git.Run("rev-parse", "HEAD")).Trim();
        await Assert.ThrowsAsync<InvalidOperationException>(() => VerifiedMainTag.Run(scratch.FullName, "push", "main", sha, "17", CiUrl));
        Assert.Empty(await git.Run("tag", "-l"));
    }

    [Fact]
    public async Task RejectsUnverifiedReleaseInputsBeforeAccessingGit()
    {
        var sha = new string('a', 40);
        await Assert.ThrowsAsync<ArgumentException>(() => VerifiedMainTag.Run(scratch.FullName, "pull_request", "main", sha, "17", CiUrl));
        await Assert.ThrowsAsync<ArgumentException>(() => VerifiedMainTag.Run(scratch.FullName, "push", "release", sha, "17", CiUrl));
        await Assert.ThrowsAsync<ArgumentException>(() => VerifiedMainTag.Run(scratch.FullName, "push", "main", sha, "017", CiUrl));
        await Assert.ThrowsAsync<ArgumentException>(() => VerifiedMainTag.Run(scratch.FullName, "push", "main", sha, "17", "https://example.test/"));
    }

    public void Dispose() => scratch.Delete(recursive: true);
}
