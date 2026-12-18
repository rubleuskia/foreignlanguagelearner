using System.ComponentModel;
using System.Text.Json;
using ForeignLanguageLearner.Release;

try
{
    var root = FindRoot();
    switch (args)
    {
        case ["package-exam-web"]:
            return await LambdaPackage.ExamWeb(root);
        case ["package-billing", .. var options]:
            return await LambdaPackage.Billing(root, options);
        case ["package-translation", "--output", var archive]:
            return await LambdaPackage.Translation(root, archive);
        case ["package-operator", "--output", var archive]:
            return await LambdaPackage.Operator(root, archive);
        case ["package-alignment", "--output", var archive]:
            return await LambdaPackage.Alignment(root, archive);
        case ["alignment-image", .. var options]:
            return await WorkerImage.Run(root, options);
        case ["alignment-benchmark-local", .. var options]:
            return await AlignmentBenchmarkCommand.Local(root, options);
        case ["alignment-benchmark-aws", .. var options]:
            return await AlignmentBenchmarkCommand.Cloud(root, options);
        case ["cleanup-alignment-benchmark", .. var options]:
            return await AlignmentBenchmarkCommand.Cleanup(root, options);
        case ["cloud-releases", "list"]:
            Console.WriteLine((await new CloudReleases(root).List()).ToJsonString());
            return 0;
        case ["cloud-releases", "refresh"]:
            Console.WriteLine((await new CloudReleases(root).Refresh()).ToJsonString());
            return 0;
        case ["cloud-releases", "verify", var tag]:
            Console.WriteLine((await new CloudReleases(root).Verify(tag)).ToJsonString());
            return 0;
        case ["operator-login", .. var options]:
            return await OperatorLogin.Run(options);
        case ["prepare-book-library", var source, var destination]:
            return await BookLibrary.Prepare(source, destination, Path.Combine(root, "App/Resources/BookLibraryMetadata.json"));
        case ["configure-cloud-ios", .. var options]:
            return CloudIosConfiguration.Run(root, options);
        case ["ios-ci", var action, .. var options]:
            var iosArguments = new List<string>(options);
            var unitOnly = iosArguments.Remove("--unit-only");
            var iosOptions = ReleaseArguments.Parse(iosArguments.ToArray());
            var derived = iosOptions.Optional("--derived-data");
            var bundle = iosOptions.Optional("--bundle");
            var shard = iosOptions.Optional("--shard");
            iosOptions.RequireComplete();
            await new IosCi(root).Run(action, derived, bundle, shard, unitOnly);
            return 0;
        case ["ios-ci-gate"]:
            IosCi.RequireResults(System.Text.Json.Nodes.JsonNode.Parse(Required("CI_JOB_RESULTS"))!.AsObject());
            return 0;
        case ["ios-signing-install"]:
            await IosSigning.Install(root);
            return 0;
        case ["ios-signing-clean"]:
            await IosSigning.Clean(root);
            return 0;
        case ["test-cloud"]:
            return await CloudContractTests.Run(root);
        case ["ci-coverage"]:
            await CiCoverage.Run(root, Required("GITHUB_EVENT_NAME"), Required("GITHUB_EVENT_PATH"),
                Environment.GetEnvironmentVariable("GITHUB_OUTPUT"));
            return 0;
        case ["tag-verified-main"]:
            await VerifiedMainTag.Run(root, Required("RELEASE_EVENT"), Required("RELEASE_BRANCH"), Required("RELEASE_SHA"),
                Required("RELEASE_RUN_NUMBER"), Required("RELEASE_CI_URL"));
            return 0;
        default:
            Console.Error.WriteLine("""
                Usage: ForeignLanguageLearner.Release <command> [options]
                Commands:
                  package-exam-web, package-billing, package-translation, package-operator, package-alignment
                  alignment-image, alignment-benchmark-local, alignment-benchmark-aws, cleanup-alignment-benchmark
                  operator-login, prepare-book-library, configure-cloud-ios, cloud-releases
                  test-cloud, ci-coverage, tag-verified-main, ios-ci, ios-ci-gate, ios-signing-install, ios-signing-clean
                """);
            return 2;
    }
}
catch (Exception error) when (error is IOException or ArgumentException or InvalidOperationException or JsonException or KeyNotFoundException or Win32Exception or TimeoutException or HttpRequestException or FormatException or Amazon.Runtime.AmazonServiceException)
{
    Console.Error.WriteLine(error.Message);
    return 1;
}

static string FindRoot()
{
    DirectoryInfo? directory = new(Directory.GetCurrentDirectory());
    while (directory is not null)
    {
        if (File.Exists(Path.Combine(directory.FullName, "ForeignLanguageLearner.sln"))) return directory.FullName;
        directory = directory.Parent;
    }
    throw new InvalidOperationException("Run the release tool from the repository");
}

static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
    ? value : throw new ArgumentException($"Missing {name}");
