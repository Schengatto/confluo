namespace Confluo.Core.Security;

/// <summary>
/// Validates Matrix Secret Storage (SSSS) Recovery Keys (Base58, Es... prefix).
/// </summary>
public static class RecoveryKeyValidator
{
    private const string Base58Alphabet = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";

    /// <summary>
    /// Strips whitespace and validates that the key matches Matrix Base58 SSSS Recovery Key format.
    /// Returns the normalized compact key, or null if invalid.
    /// </summary>
    public static string? NormalizeAndValidate(string? rawInput)
    {
        if (string.IsNullOrWhiteSpace(rawInput))
        {
            return null;
        }

        var stripped = new string(rawInput.Where(c => !char.IsWhiteSpace(c)).ToArray());
        if (stripped.Length is < 48 or > 60)
        {
            return null;
        }

        if (!stripped.StartsWith("Es", StringComparison.Ordinal))
        {
            return null;
        }

        foreach (var ch in stripped)
        {
            if (!Base58Alphabet.Contains(ch))
            {
                return null;
            }
        }

        return stripped;
    }

    /// <summary>
    /// Formats a normalized recovery key into 4-character groups.
    /// </summary>
    public static string FormatGrouped(string normalized)
    {
        var groups = new List<string>();
        for (var i = 0; i < normalized.Length; i += 4)
        {
            groups.Add(normalized.Substring(i, Math.Min(4, normalized.Length - i)));
        }

        return string.Join(' ', groups);
    }
}
