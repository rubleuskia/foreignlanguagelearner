using System.Security.Cryptography;
using System.Text.Json.Nodes;

namespace ForeignLanguageLearner.Release;

internal static class IosSigning
{
    internal static (string Name, string Id) ValidateProfile(JsonObject profile, string team, string bundle)
    {
        if (profile["Entitlements"]?["application-identifier"]?.ToString() != team + "." + bundle)
            throw new InvalidDataException("Provisioning profile does not match team and bundle identifier");
        if (profile.ContainsKey("ProvisionedDevices") || profile["ProvisionsAllDevices"]?.GetValue<bool>() == true)
            throw new InvalidDataException("An App Store distribution provisioning profile is required");
        var name = profile["Name"]?.GetValue<string>() ?? throw new InvalidDataException("Missing provisioning profile name");
        var id = profile["UUID"]?.GetValue<string>() ?? throw new InvalidDataException("Missing profile UUID");
        if (name.Length == 0 || name.Contains('\r') || name.Contains('\n') || !Guid.TryParseExact(id, "D", out _))
            throw new InvalidDataException("Invalid profile name or UUID");
        return (name, id);
    }

    public static async Task Install(string root)
    {
        if (!OperatingSystem.IsMacOS()) throw new InvalidOperationException("iOS signing requires macOS");
        var temporary = Required("RUNNER_TEMP");
        var github = Required("GITHUB_ENV");
        var certificate = Path.Combine(temporary, "distribution.p12");
        var profile = Path.Combine(temporary, "profile.mobileprovision");
        var keychain = Path.Combine(temporary, "ios-signing.keychain-db");
        var team = Required("APPLE_TEAM_ID");
        var application = Required("APP_IDENTIFIER");
        var certificatePassword = Required("IOS_CERTIFICATE_PASSWORD");
        var password = Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(24));
        Console.WriteLine("::add-mask::" + password);
        File.AppendAllText(github, $"KEYCHAIN_PATH={keychain}\n");
        WriteSecret(certificate, Required("IOS_CERTIFICATE_BASE64"));
        WriteSecret(profile, Required("IOS_PROFILE_BASE64"));
        // Validate the signed profile before importing the private signing key.
        var plist = await Security(["cms", "-D", "-i", profile]);
        var (name, id) = ValidateProfile(ApplePlist.Parse(plist), team, application);
        await Security(["create-keychain", "-p", password, keychain]);
        await Security(["set-keychain-settings", "-lut", "21600", keychain]);
        await Security(["unlock-keychain", "-p", password, keychain]);
        await Security(["import", certificate, "-P", certificatePassword, "-A", "-t", "cert", "-f", "pkcs12", "-k", keychain]);
        await Security(["set-key-partition-list", "-S", "apple-tool:,apple:,codesign:", "-k", password, keychain]);
        await Security(["list-keychains", "-d", "user", "-s", keychain, "login.keychain-db"]);
        var destination = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Library/MobileDevice/Provisioning Profiles", id + ".mobileprovision");
        Directory.CreateDirectory(Path.GetDirectoryName(destination)!);
        File.Copy(profile, destination, overwrite: true);
        File.AppendAllText(github, $"PROFILE_NAME={name}\nPROFILE_PATH={destination}\n");

        Task<string> Security(string[] args) => ExternalCommand.Run(root, "security", args);
    }

    public static async Task Clean(string root)
    {
        if (Environment.GetEnvironmentVariable("KEYCHAIN_PATH") is { Length: > 0 } keychain)
            try { await ExternalCommand.Run(root, "security", ["delete-keychain", keychain]); }
            catch (IOException) { }
        if (Environment.GetEnvironmentVariable("PROFILE_PATH") is { Length: > 0 } profile) File.Delete(profile);
        if (Environment.GetEnvironmentVariable("RUNNER_TEMP") is { Length: > 0 } temporary)
            foreach (var name in new[] { "distribution.p12", "profile.mobileprovision", "profile.plist" })
                File.Delete(Path.Combine(temporary, name));
    }

    private static void WriteSecret(string path, string encoded)
    {
        var bytes = Convert.FromBase64String(encoded);
        var options = new FileStreamOptions { Mode = FileMode.CreateNew, Access = FileAccess.Write, Share = FileShare.None };
        if (!OperatingSystem.IsWindows()) options.UnixCreateMode = UnixFileMode.UserRead | UnixFileMode.UserWrite;
        using var stream = new FileStream(path, options);
        stream.Write(bytes);
        CryptographicOperations.ZeroMemory(bytes);
    }

    private static string Required(string name) => Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value : throw new ArgumentException($"Missing {name}");
}
