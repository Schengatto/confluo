using System.Net.Http.Headers;
using System.Text.Json;

namespace Confluo.Core.STT;

public sealed class SttClient : IDisposable
{
    private readonly HttpClient _http;
    private readonly bool _ownsHttp;

    public SttClient(HttpClient? httpClient = null)
    {
        if (httpClient is not null)
        {
            _http = httpClient;
            _ownsHttp = false;
        }
        else
        {
            _http = new HttpClient { Timeout = TimeSpan.FromSeconds(120) };
            _ownsHttp = true;
        }
    }

    public static string ResolveBaseUrl(string homeserverUrl, string overrideUrl = "")
    {
        var custom = (overrideUrl ?? string.Empty).Trim().TrimEnd('/');
        if (!string.IsNullOrEmpty(custom))
        {
            // Every STT request carries the Matrix access token: an untrusted override yields "".
            return IsTrustedOverride(homeserverUrl ?? string.Empty, custom) ? custom : string.Empty;
        }

        var hs = (homeserverUrl ?? string.Empty).Trim().TrimEnd('/');
        return string.IsNullOrEmpty(hs) ? string.Empty : $"{hs}/_confluo/stt";
    }

    /// <summary>
    /// A custom STT URL may receive the access token only if it is on the homeserver's host over
    /// https, or on a loopback/private/LAN address (where plain http is also accepted).
    /// </summary>
    public static bool IsTrustedOverride(string homeserverUrl, string overrideUrl)
    {
        if (!Uri.TryCreate((overrideUrl ?? string.Empty).Trim(), UriKind.Absolute, out var target))
        {
            return false;
        }

        var scheme = target.Scheme.ToLowerInvariant();
        if (scheme != "https" && scheme != "http")
        {
            return false;
        }

        if (!string.IsNullOrEmpty(target.UserInfo))
        {
            return false;
        }

        var host = NormalizeHost(target.Host);
        if (string.IsNullOrEmpty(host))
        {
            return false;
        }

        if (IsPrivateHost(host))
        {
            return true;
        }

        if (scheme != "https")
        {
            return false;
        }

        return Uri.TryCreate((homeserverUrl ?? string.Empty).Trim(), UriKind.Absolute, out var hs)
            && NormalizeHost(hs.Host) == host;
    }

    internal static bool IsPrivateHost(string host)
    {
        if (host == "localhost" || host.EndsWith(".localhost", StringComparison.Ordinal))
        {
            return true;
        }

        string[] privateSuffixes = [".local", ".lan", ".internal", ".home.arpa"];
        if (privateSuffixes.Any(suffix => host.EndsWith(suffix, StringComparison.Ordinal)))
        {
            return true;
        }

        if (System.Net.IPAddress.TryParse(host, out var ip))
        {
            if (System.Net.IPAddress.IsLoopback(ip))
            {
                return true;
            }

            if (ip.AddressFamily == System.Net.Sockets.AddressFamily.InterNetwork)
            {
                var o = ip.GetAddressBytes();
                return o[0] == 10
                    || (o[0] == 172 && o[1] >= 16 && o[1] <= 31)
                    || (o[0] == 192 && o[1] == 168)
                    || (o[0] == 169 && o[1] == 254)
                    || (o[0] == 100 && o[1] >= 64 && o[1] <= 127);
            }

            return ip.IsIPv6LinkLocal || ip.IsIPv6UniqueLocal;
        }

        return false;
    }

    private static string NormalizeHost(string host) =>
        (host ?? string.Empty).Trim('[', ']').TrimEnd('.').ToLowerInvariant();

    public async Task<string?> GetCachedAsync(
        string baseUrl,
        string accessToken,
        string eventId,
        CancellationToken cancellationToken = default)
    {
        var baseClean = (baseUrl ?? string.Empty).Trim().TrimEnd('/');
        if (string.IsNullOrEmpty(baseClean) || string.IsNullOrEmpty(accessToken) || string.IsNullOrEmpty(eventId))
        {
            return null;
        }

        var encoded = Uri.EscapeDataString(eventId);
        using var req = new HttpRequestMessage(HttpMethod.Get, $"{baseClean}/transcriptions/{encoded}");
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", accessToken);
        req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));

        try
        {
            using var resp = await _http.SendAsync(req, cancellationToken).ConfigureAwait(false);
            if (!resp.IsSuccessStatusCode)
            {
                return null;
            }

            var json = await resp.Content.ReadAsStringAsync(cancellationToken).ConfigureAwait(false);
            return ExtractText(json);
        }
        catch
        {
            return null;
        }
    }

    public async Task<string> TranscribeAsync(
        string baseUrl,
        string accessToken,
        byte[] audioBytes,
        string filename = "voice.ogg",
        string? mimeType = null,
        string? eventId = null,
        CancellationToken cancellationToken = default)
    {
        var baseClean = (baseUrl ?? string.Empty).Trim().TrimEnd('/');
        if (string.IsNullOrEmpty(baseClean))
        {
            throw new InvalidOperationException("URL STT non valido: usa il server Matrix (https) o un indirizzo della rete locale");
        }

        if (audioBytes is null || audioBytes.Length == 0)
        {
            throw new ArgumentException("Audio vuoto", nameof(audioBytes));
        }

        using var form = new MultipartFormDataContent();
        if (!string.IsNullOrWhiteSpace(eventId))
        {
            form.Add(new StringContent(eventId), "event_id");
        }

        var fileContent = new ByteArrayContent(audioBytes);
        var safeMime = string.IsNullOrWhiteSpace(mimeType) ? "application/octet-stream" : mimeType.Trim();
        fileContent.Headers.ContentType = MediaTypeHeaderValue.TryParse(safeMime, out var parsedMime)
            ? parsedMime
            : new MediaTypeHeaderValue("application/octet-stream");
        var safeFilename = string.IsNullOrWhiteSpace(filename) ? "voice.ogg" : filename.Trim();
        form.Add(fileContent, "file", safeFilename);

        using var req = new HttpRequestMessage(HttpMethod.Post, $"{baseClean}/transcribe")
        {
            Content = form,
        };
        req.Headers.Authorization = new AuthenticationHeaderValue("Bearer", accessToken);
        req.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/json"));

        using var resp = await _http.SendAsync(req, cancellationToken).ConfigureAwait(false);
        var body = await resp.Content.ReadAsStringAsync(cancellationToken).ConfigureAwait(false);
        if (!resp.IsSuccessStatusCode)
        {
            var code = (int)resp.StatusCode;
            var msg = code switch
            {
                401 or 403 => $"Autenticazione STT non autorizzata ({code})",
                404 => "Servizio STT non attivo sul server",
                413 => "Audio troppo grande per la trascrizione",
                _ => $"Errore STT ({code}): {(body.Length > 160 ? body[..160] : body)}",
            };
            throw new InvalidOperationException(msg);
        }

        var text = ExtractText(body);
        return string.IsNullOrEmpty(text) ? "(nessun parlato rilevato)" : text;
    }

    private static string? ExtractText(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.TryGetProperty("text", out var prop) && prop.ValueKind == JsonValueKind.String)
            {
                var trimmed = prop.GetString()?.Trim();
                return string.IsNullOrEmpty(trimmed) ? null : trimmed;
            }
        }
        catch
        {
            // Malformed JSON
        }

        return null;
    }

    public void Dispose()
    {
        if (_ownsHttp)
        {
            _http.Dispose();
        }
    }
}
