namespace ForeignLanguageLearner.Release;

internal sealed class ReleaseArguments
{
    private readonly Dictionary<string, List<string>> remaining = new(StringComparer.Ordinal);

    public static ReleaseArguments Parse(string[] arguments, string? repeated = null, string? multiple = null)
    {
        var options = new ReleaseArguments();
        for (var index = 0; index < arguments.Length; index++)
        {
            var option = arguments[index];
            if (!option.StartsWith("--", StringComparison.Ordinal) || index == arguments.Length - 1 ||
                arguments[index + 1].StartsWith("--", StringComparison.Ordinal))
                throw new ArgumentException("Supply each option followed by its value");
            var values = new List<string> { arguments[++index] };
            if (option == multiple)
            {
                while (index + 1 < arguments.Length && !arguments[index + 1].StartsWith("--", StringComparison.Ordinal))
                    values.Add(arguments[++index]);
            }
            if (options.remaining.TryAdd(option, values)) continue;
            if (option != repeated) throw new ArgumentException($"Repeated option {option}");
            options.remaining[option].AddRange(values);
        }
        return options;
    }

    public string? Optional(string name) => remaining.Remove(name, out var values) ? values.Single() : null;
    public string Required(string name) => Optional(name) ?? throw new ArgumentException($"Supply {name}");
    public IReadOnlyList<string> Many(string name) => remaining.Remove(name, out var values) ? values : [];
    public void RequireComplete()
    {
        if (remaining.Count > 0) throw new ArgumentException($"Unknown option {remaining.Keys.First()}");
    }
}
