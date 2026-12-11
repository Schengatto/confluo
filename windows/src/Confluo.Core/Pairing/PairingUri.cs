using QRCoder;

namespace Confluo.Core.Pairing;

public sealed record PairingPayload(
    string Homeserver,
    string Username,
    string? LoginToken = null,
    string? PushUrl = null,
    string? RecoveryKey = null,
    long? ExpiresAt = null);

public static class PairingUri
{
    public const long DefaultTtlSeconds = 300;

    public static string Build(
        string homeserver,
        string username,
        string? loginToken = null,
        string? pushUrl = null,
        string? recoveryKey = null,
        long ttlSeconds = DefaultTtlSeconds,
        long? nowEpochSec = null)
    {
        var hs = (homeserver ?? string.Empty).Trim().TrimEnd('/');
        var user = (username ?? string.Empty).Trim();
        if (string.IsNullOrEmpty(hs) || string.IsNullOrEmpty(user))
        {
            throw new ArgumentException("homeserver e username sono obbligatori.");
        }
        if (!IsAllowedHomeserver(hs))
        {
            throw new ArgumentException("Homeserver non sicuro nel pairing URI (richiesto https://).");
        }

        var items = new List<string>
        {
            "v=1",
            $"hs={Uri.EscapeDataString(hs)}",
            $"u={Uri.EscapeDataString(user)}",
        };
        if (!string.IsNullOrWhiteSpace(loginToken))
        {
            items.Add($"t={Uri.EscapeDataString(loginToken.Trim())}");
        }
        if (!string.IsNullOrWhiteSpace(pushUrl))
        {
            items.Add($"p={Uri.EscapeDataString(pushUrl.Trim().TrimEnd('/'))}");
        }
        if (!string.IsNullOrWhiteSpace(recoveryKey))
        {
            items.Add($"rk={Uri.EscapeDataString(recoveryKey.Trim())}");
        }
        if (ttlSeconds > 0)
        {
            var baseTs = nowEpochSec ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            items.Add($"exp={baseTs + ttlSeconds}");
        }

        return "confluo://pair?" + string.Join("&", items);
    }

    public static PairingPayload Parse(string raw, long? nowEpochSec = null)
    {
        if (!Uri.TryCreate((raw ?? string.Empty).Trim(), UriKind.Absolute, out var uri)
            || !string.Equals(uri.Scheme, "confluo", StringComparison.OrdinalIgnoreCase)
            || !string.Equals(uri.Host, "pair", StringComparison.OrdinalIgnoreCase))
        {
            throw new FormatException("URI di pairing non valido (atteso confluo://pair?...).");
        }

        var query = ParseQuery(uri.Query);
        var version = query.TryGetValue("v", out var v) ? v : "1";
        if (version != "1")
        {
            throw new FormatException($"Versione pairing non supportata: {version}");
        }

        var hs = query.TryGetValue("hs", out var rawHs) ? rawHs.Trim().TrimEnd('/') : string.Empty;
        var user = query.TryGetValue("u", out var rawUser) ? rawUser.Trim() : string.Empty;
        if (string.IsNullOrEmpty(hs) || string.IsNullOrEmpty(user))
        {
            throw new FormatException("URI di pairing incompleto: mancano homeserver o username.");
        }
        if (!IsAllowedHomeserver(hs))
        {
            throw new FormatException("Homeserver non sicuro nel pairing URI (richiesto https://).");
        }

        long? exp = null;
        if (query.TryGetValue("exp", out var rawExp) && !string.IsNullOrWhiteSpace(rawExp))
        {
            if (!long.TryParse(rawExp.Trim(), out var parsedExp))
            {
                throw new FormatException("Timestamp di scadenza non valido.");
            }
            var now = nowEpochSec ?? DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            if (now > parsedExp)
            {
                throw new FormatException("Link di pairing scaduto: generane uno nuovo dal client desktop.");
            }
            exp = parsedExp;
        }

        query.TryGetValue("t", out var token);
        query.TryGetValue("p", out var push);
        query.TryGetValue("rk", out var rk);

        return new PairingPayload(
            hs,
            user,
            string.IsNullOrWhiteSpace(token) ? null : token.Trim(),
            string.IsNullOrWhiteSpace(push) ? null : push.Trim().TrimEnd('/'),
            string.IsNullOrWhiteSpace(rk) ? null : rk.Trim(),
            exp);
    }

    public static byte[] RenderQrPng(string content, int pixelsPerModule = 8)
    {
        if (string.IsNullOrWhiteSpace(content))
        {
            throw new ArgumentException("Contenuto QR vuoto.", nameof(content));
        }

        using var generator = new QRCodeGenerator();
        using var data = generator.CreateQrCode(content.Trim(), QRCodeGenerator.ECCLevel.M);
        using var qrCode = new PngByteQRCode(data);
        return qrCode.GetGraphic(pixelsPerModule);
    }

    private static bool IsAllowedHomeserver(string raw)
    {
        if (!Uri.TryCreate(raw, UriKind.Absolute, out var parsed))
        {
            return false;
        }
        if (string.Equals(parsed.Scheme, "https", StringComparison.OrdinalIgnoreCase))
        {
            return !string.IsNullOrEmpty(parsed.Host);
        }
        return string.Equals(parsed.Scheme, "http", StringComparison.OrdinalIgnoreCase)
            && (string.Equals(parsed.Host, "127.0.0.1", StringComparison.OrdinalIgnoreCase)
                || string.Equals(parsed.Host, "localhost", StringComparison.OrdinalIgnoreCase));
    }

    private static Dictionary<string, string> ParseQuery(string rawQuery)
    {
        var dict = new Dictionary<string, string>(StringComparer.Ordinal);
        var trimmed = rawQuery.TrimStart('?');
        if (string.IsNullOrEmpty(trimmed))
        {
            return dict;
        }
        foreach (var part in trimmed.Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var idx = part.IndexOf('=');
            if (idx <= 0)
            {
                continue;
            }
            var key = Uri.UnescapeDataString(part[..idx].Replace('+', ' '));
            var val = Uri.UnescapeDataString(part[(idx + 1)..].Replace('+', ' '));
            dict[key] = val;
        }
        return dict;
    }
}
