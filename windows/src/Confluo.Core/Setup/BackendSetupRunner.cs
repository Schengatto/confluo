using System.ComponentModel;
using System.Diagnostics;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Confluo.Core.Setup;

public enum BackendAccessMode
{
    Relay,
    Tailscale,
    Domain,
}

public sealed record BackendSetupRequest(
    bool IsSshRemote,
    string ScriptOrRemoteTarget,
    BackendAccessMode AccessMode = BackendAccessMode.Relay,
    string Domain = "",
    string AdminUser = "lorenzo",
    string AdminPassword = "",
    IReadOnlyList<string>? Profiles = null,
    string RelayUrl = "https://relay.getconfluo.it");

public sealed record BackendSetupEvent(
    [property: JsonPropertyName("event")] string Event,
    [property: JsonPropertyName("step")] int? Step = null,
    [property: JsonPropertyName("total")] int? Total = null,
    [property: JsonPropertyName("id")] string? Id = null,
    [property: JsonPropertyName("message")] string? Message = null,
    [property: JsonPropertyName("homeserver")] string? Homeserver = null,
    [property: JsonPropertyName("username")] string? Username = null,
    [property: JsonPropertyName("admin_password")] string? AdminPassword = null,
    [property: JsonPropertyName("pairing_uri")] string? PairingUri = null,
    [property: JsonPropertyName("relay_trial_expires")] string? RelayTrialExpires = null);

public static class BackendSetupRunner
{
    public static (string FileName, IReadOnlyList<string> Arguments) BuildCommand(BackendSetupRequest req)
    {
        var mode = req.AccessMode switch
        {
            BackendAccessMode.Relay => "relay",
            BackendAccessMode.Tailscale => "tailscale",
            _ => "domain",
        };
        var pyArgs = new List<string>
        {
            "--non-interactive",
            "--json-events",
            "--access-mode", mode,
            "--admin-user", string.IsNullOrWhiteSpace(req.AdminUser) ? "lorenzo" : req.AdminUser.Trim(),
        };
        if (!string.IsNullOrWhiteSpace(req.Domain))
        {
            pyArgs.Add("--domain");
            pyArgs.Add(req.Domain.Trim());
        }
        if (!string.IsNullOrEmpty(req.AdminPassword))
        {
            pyArgs.Add("--admin-password");
            pyArgs.Add(req.AdminPassword);
        }
        if (req.Profiles is { Count: > 0 })
        {
            pyArgs.Add("--profiles");
            pyArgs.Add(string.Join(",", req.Profiles));
        }
        if (req.AccessMode == BackendAccessMode.Relay && !string.IsNullOrWhiteSpace(req.RelayUrl))
        {
            pyArgs.Add("--relay-url");
            pyArgs.Add(req.RelayUrl.Trim());
        }

        if (!req.IsSshRemote)
        {
            var args = new List<string> { req.ScriptOrRemoteTarget };
            args.AddRange(pyArgs);
            return ("python", args);
        }

        var remoteCmd = "python3 \"$HOME/confluo/backend/confluo_setup.py\" " +
            string.Join(" ", pyArgs.Select(ShellQuote));
        return ("ssh", new[] { "-o", "BatchMode=yes", "--", req.ScriptOrRemoteTarget.Trim(), remoteCmd });
    }

    public static BackendSetupEvent? ParseEventLine(string line)
    {
        var trimmed = (line ?? string.Empty).Trim();
        if (!trimmed.StartsWith('{'))
        {
            return null;
        }
        try
        {
            return JsonSerializer.Deserialize<BackendSetupEvent>(trimmed);
        }
        catch (JsonException)
        {
            return null;
        }
    }

    public static async Task RunAsync(
        BackendSetupRequest req,
        Action<BackendSetupEvent> onEvent,
        CancellationToken ct = default)
    {
        var (fileName, arguments) = BuildCommand(req);
        using var proc = StartProcessWithPythonFallback(req.IsSshRemote, fileName, arguments);

        var stderrTask = proc.StandardError.ReadToEndAsync(ct);

        while (!proc.StandardOutput.EndOfStream)
        {
            ct.ThrowIfCancellationRequested();
            var line = await proc.StandardOutput.ReadLineAsync(ct).ConfigureAwait(false);
            if (line is null)
            {
                break;
            }
            var ev = ParseEventLine(line);
            if (ev is not null)
            {
                onEvent(ev);
            }
            else if (!string.IsNullOrWhiteSpace(line))
            {
                onEvent(new BackendSetupEvent("log", Message: line));
            }
        }

        var stderr = await stderrTask.ConfigureAwait(false);
        await proc.WaitForExitAsync(ct).ConfigureAwait(false);
        if (proc.ExitCode != 0)
        {
            throw new InvalidOperationException(
                string.IsNullOrWhiteSpace(stderr)
                    ? $"Setup terminato con codice {proc.ExitCode}."
                    : stderr.Trim());
        }
    }

    private static Process StartProcessWithPythonFallback(
        bool isSshRemote,
        string fileName,
        IReadOnlyList<string> arguments)
    {
        try
        {
            return StartProcess(fileName, arguments);
        }
        catch (Win32Exception) when (!isSshRemote && string.Equals(fileName, "python", StringComparison.OrdinalIgnoreCase))
        {
            var pyArgs = new List<string>(arguments.Count + 1) { "-3" };
            pyArgs.AddRange(arguments);
            try
            {
                return StartProcess("py", pyArgs);
            }
            catch (Win32Exception ex)
            {
                throw new InvalidOperationException(
                    "Python 3 non trovato nel PATH (né 'python' né 'py'). Installa Python 3 e riprova.", ex);
            }
        }
    }

    private static Process StartProcess(string fileName, IReadOnlyList<string> arguments)
    {
        var psi = new ProcessStartInfo
        {
            FileName = fileName,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            UseShellExecute = false,
            CreateNoWindow = true,
        };
        foreach (var arg in arguments)
        {
            psi.ArgumentList.Add(arg);
        }

        return Process.Start(psi)
            ?? throw new InvalidOperationException($"Impossibile avviare {fileName}.");
    }

    private static string ShellQuote(string value) =>
        "'" + value.Replace("'", "'\"'\"'") + "'";
}
