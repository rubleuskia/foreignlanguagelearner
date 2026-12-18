namespace ForeignLanguageLearner.Release;

internal sealed class Git(string directory)
{
    public Task<string> Run(params string[] args) => ExternalCommand.Run(directory, "git", args);
}
