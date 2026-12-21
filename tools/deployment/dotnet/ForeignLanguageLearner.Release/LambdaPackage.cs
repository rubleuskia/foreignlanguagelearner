using System.Diagnostics;
using System.IO.Compression;

namespace ForeignLanguageLearner.Release;

internal static class LambdaPackage
{
    public static Task<int> ExamWeb(string root) => Build(root, "ForeignLanguageLearner.Exams.Aws",
        Path.Combine(root, "build", "exam-web", "exam-web-lambda.zip"), overwrite: true);

    public static Task<int> Operator(string root, string archive) =>
        Build(root, "ForeignLanguageLearner.PrivateCloud", Path.GetFullPath(archive), overwrite: false);

    public static Task<int> Alignment(string root, string archive) =>
        Build(root, "ForeignLanguageLearner.Alignment", Path.GetFullPath(archive), overwrite: false);

    private static async Task<int> Build(string root, string project, string archive, bool overwrite)
    {
        if (!overwrite && File.Exists(archive)) throw new IOException("Output already exists; choose a fresh Lambda archive");
        var output = Directory.CreateDirectory(Path.GetDirectoryName(archive)!);
        var stagedArchive = Path.Combine(output.FullName, $".lambda-{Guid.NewGuid():N}.zip");
        var stage = Directory.CreateTempSubdirectory("fll-lambda-package-");
        try
        {
            var start = new ProcessStartInfo("dotnet") { UseShellExecute = false, WorkingDirectory = root };
            string[] command =
            [
                "publish", $"backend/dotnet/{project}/{project}.csproj", "--configuration", "Release",
                "--runtime", "linux-x64", "--self-contained", "true", "--output", stage.FullName,
                "-p:LambdaPackage=true",
            ];
            foreach (var argument in command) start.ArgumentList.Add(argument);
            using var publish = Process.Start(start) ?? throw new IOException("Could not start dotnet publish");
            await publish.WaitForExitAsync();
            if (publish.ExitCode != 0) return publish.ExitCode;
            File.Move(Path.Combine(stage.FullName, project), Path.Combine(stage.FullName, "bootstrap"));
            ZipFile.CreateFromDirectory(stage.FullName, stagedArchive);
            using (var zip = ZipFile.Open(stagedArchive, ZipArchiveMode.Update))
            {
                var bootstrap = zip.GetEntry("bootstrap") ?? throw new InvalidDataException("Missing the Lambda bootstrap");
                const int executable = 0x81ed; // Regular file with Unix mode 0755.
                bootstrap.ExternalAttributes = executable << 16;
                const long maxUnpackedBytes = 250 * 1024 * 1024;
                if (zip.Entries.Sum(entry => entry.Length) > maxUnpackedBytes)
                    throw new InvalidDataException("Lambda ZIP exceeds the 250 MiB extracted size limit");
            }
            File.Move(stagedArchive, archive, overwrite);
            Console.WriteLine(archive);
            return 0;
        }
        finally
        {
            File.Delete(stagedArchive);
            stage.Delete(recursive: true);
        }
    }
}
