using System.Text.Json;
using System.Xml.Linq;

namespace ForeignLanguageLearner.Release;

internal static class CloudIosConfiguration
{
    public static int Run(string root, string[] arguments)
    {
        var options = ReleaseArguments.Parse(arguments, multiple: "--products");
        var source = options.Required("--outputs");
        var stage = options.Required("--stage");
        var products = options.Many("--products");
        var privacyUrl = options.Required("--privacy-url");
        var termsUrl = options.Required("--terms-url");
        var supportUrl = options.Required("--support-url");
        var output = Path.GetFullPath(options.Optional("--output") ?? Path.Combine(root, "App/Configuration/CloudConfiguration.plist"));
        options.RequireComplete();
        if (stage is not ("dev" or "prod")) throw new ArgumentException("Supply --stage dev or prod");
        if (products.Count == 0 || products.Any(string.IsNullOrWhiteSpace))
            throw new ArgumentException("Supply one or more Apple product IDs with --products");

        // cdk deploy --outputs-file: stack name -> output name -> value.
        var outputs = JsonSerializer.Deserialize<Dictionary<string, Dictionary<string, string>>>(File.ReadAllText(source))
            ?? throw new InvalidDataException("Empty CDK outputs file");
        var stack = outputs[$"ForeignLanguageLearnerCloudFoundation-{stage}"];
        var values = new SortedDictionary<string, XElement>(StringComparer.Ordinal)
        {
            ["CloudAPIBaseURL"] = Url(stack["ApiUrl"]),
            ["CloudCognitoDomain"] = Url(stack["LoginUrl"]),
            ["CloudClientID"] = new("string", stack["ClientId"]),
            ["CloudCallbackURL"] = new("string", "fll://auth"),
            ["CloudEnvironment"] = new("string", stage == "prod" ? "Production" : "Sandbox"),
            ["CloudProducts"] = new("array", products.Select(product => new XElement("string", product))),
            ["CloudPrivacyURL"] = Url(privacyUrl),
            ["CloudTermsURL"] = Url(termsUrl),
            ["CloudSupportURL"] = Url(supportUrl),
        };
        var document = new XDocument(new XDeclaration("1.0", "UTF-8", null),
            new XDocumentType("plist", "-//Apple//DTD PLIST 1.0//EN", "http://www.apple.com/DTDs/PropertyList-1.0.dtd", null),
            new XElement("plist", new XAttribute("version", "1.0"),
                new XElement("dict", values.SelectMany(pair => new[] { new XElement("key", pair.Key), pair.Value }))));
        Directory.CreateDirectory(Path.GetDirectoryName(output)!);
        using var destination = new FileStream(output, FileMode.CreateNew);
        document.Save(destination);
        Console.WriteLine($"Wrote public {stage} app configuration to {output}. Regenerate the Xcode project before building.");
        return 0;
    }

    private static XElement Url(string? source)
    {
        if (!Uri.TryCreate(source, UriKind.Absolute, out var uri) || uri.Scheme != Uri.UriSchemeHttps ||
            uri.Host.Length == 0 || uri.UserInfo.Length != 0 || uri.Query.Length != 0 || uri.Fragment.Length != 0)
            throw new ArgumentException("Service and policy URLs must use HTTPS without credentials, query or fragment");
        return new XElement("string", source);
    }
}
