using System.Diagnostics;
using System.Formats.Tar;
using System.IO.Compression;
using System.Net;
using System.Net.Sockets;

namespace ForeignLanguageLearner.Release;

internal static class CloudContractTests
{
    private const string DynamoArchive = "https://s3.eu-central-1.amazonaws.com/dynamodb-local-frankfurt/dynamodb_local_latest.tar.gz";

    public static async Task<int> Run(string root)
    {
        var existing = Environment.GetEnvironmentVariable("DYNAMODB_LOCAL_URL");
        if (!string.IsNullOrEmpty(existing))
        {
            if (!Uri.TryCreate(existing, UriKind.Absolute, out var address) || !address.IsLoopback || address.Scheme != "http")
                throw new ArgumentException("DYNAMODB_LOCAL_URL must be a loopback HTTP endpoint");
            return await RunSuites(root, existing);
        }

        var directory = Directory.CreateTempSubdirectory("fll-dynamo-");
        try
        {
            using var http = new HttpClient { Timeout = TimeSpan.FromMinutes(2) };
            await using var archive = new GZipStream(await http.GetStreamAsync(DynamoArchive), CompressionMode.Decompress);
            await TarFile.ExtractToDirectoryAsync(archive, directory.FullName, overwriteFiles: false);
            var listener = new TcpListener(IPAddress.Loopback, 0);
            listener.Start();
            var port = ((IPEndPoint)listener.LocalEndpoint).Port;
            listener.Stop();

            var endpoint = $"http://127.0.0.1:{port}";
            var start = Command(directory.FullName, "java",
                ["-Djava.library.path=DynamoDBLocal_lib", "-jar", "DynamoDBLocal.jar", "-inMemory", "-sharedDb", "-port", port.ToString()]);
            using var server = Process.Start(start) ?? throw new IOException("DynamoDB Local failed to start");
            try
            {
                using var ready = new CancellationTokenSource(TimeSpan.FromSeconds(30));
                while (!server.HasExited)
                {
                    try
                    {
                        using var probe = new TcpClient();
                        await probe.ConnectAsync(IPAddress.Loopback, port, ready.Token);
                        return await RunSuites(root, endpoint);
                    }
                    catch (SocketException) { await Task.Delay(TimeSpan.FromMilliseconds(250), ready.Token); }
                }
                throw new IOException("DynamoDB Local exited before it was ready");
            }
            catch (OperationCanceledException) { throw new IOException("DynamoDB Local did not become ready"); }
            finally
            {
                if (!server.HasExited)
                {
                    server.Kill(entireProcessTree: true);
                    await server.WaitForExitAsync();
                }
            }
        }
        finally { directory.Delete(recursive: true); }
    }

    private static async Task<int> RunSuites(string root, string endpoint)
    {
        return await Run(Command(root, "dotnet", ["test", "ForeignLanguageLearner.sln", "--verbosity", "minimal"]));

        async Task<int> Run(ProcessStartInfo start)
        {
            start.Environment["DYNAMODB_LOCAL_URL"] = endpoint;
            using var test = Process.Start(start) ?? throw new IOException($"Could not start {start.FileName}");
            await test.WaitForExitAsync();
            return test.ExitCode;
        }
    }

    private static ProcessStartInfo Command(string root, string command, string[] arguments)
    {
        var start = new ProcessStartInfo(command) { UseShellExecute = false, WorkingDirectory = root };
        foreach (var argument in arguments) start.ArgumentList.Add(argument);
        return start;
    }
}
