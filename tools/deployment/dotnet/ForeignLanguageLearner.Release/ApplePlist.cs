using System.Text.Json;
using System.Text.Json.Nodes;
using System.Xml;
using System.Xml.Linq;

namespace ForeignLanguageLearner.Release;

/// <summary>Reads an XML property list into a typed model. Property lists are a generic, self-describing format (provisioning
/// profiles, <c>.xctestrun</c>), so the XML is first mapped to an open JSON tree and then deserialized into the caller's model.</summary>
internal static class ApplePlist
{
    internal static T Parse<T>(string xml) => Tree(xml).Deserialize<T>() ?? throw new InvalidDataException("Empty property list");

    private static JsonObject Tree(string xml)
    {
        using var input = new StringReader(xml);
        using var reader = XmlReader.Create(input, new XmlReaderSettings { DtdProcessing = DtdProcessing.Ignore, XmlResolver = null, MaxCharactersInDocument = 30_000_000 });
        var root = XDocument.Load(reader).Root ?? throw new InvalidDataException("Missing property list");
        return Node(root.Elements().Single()).AsObject();
    }

    private static JsonNode Node(XElement element) => element.Name.LocalName switch
    {
        "dict" => Dictionary(element),
        "array" => new JsonArray(element.Elements().Select(Node).ToArray()),
        "true" => JsonValue.Create(true),
        "false" => JsonValue.Create(false),
        _ => JsonValue.Create(element.Value),
    };

    private static JsonObject Dictionary(XElement element)
    {
        var items = element.Elements().ToArray();
        if (items.Length % 2 != 0) throw new InvalidDataException("Invalid property list dictionary");
        var result = new JsonObject();
        for (var index = 0; index < items.Length; index += 2)
        {
            if (items[index].Name.LocalName != "key") throw new InvalidDataException("Missing property list key");
            result.Add(items[index].Value, Node(items[index + 1]));
        }
        return result;
    }
}
