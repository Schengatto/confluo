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

public enum DockerStatus
{
    Ready,
    DaemonStopped,
    NotInstalled,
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

    public static string BuildRefreshedPath()
    {
        var parts = new List<string>();
        if (OperatingSystem.IsWindows())
        {
            var machinePath = Environment.GetEnvironmentVariable("Path", EnvironmentVariableTarget.Machine);
            var userPath = Environment.GetEnvironmentVariable("Path", EnvironmentVariableTarget.User);
            if (!string.IsNullOrWhiteSpace(machinePath))
            {
                parts.Add(machinePath);
            }
            if (!string.IsNullOrWhiteSpace(userPath))
            {
                parts.Add(userPath);
            }
            const string dockerBin = @"C:\Program Files\Docker\Docker\resources\bin";
            if (Directory.Exists(dockerBin))
            {
                parts.Add(dockerBin);
            }
        }
        var currentPath = Environment.GetEnvironmentVariable("PATH");
        if (!string.IsNullOrWhiteSpace(currentPath))
        {
            parts.Add(currentPath);
        }
        return string.Join(Path.PathSeparator, parts.Where(p => !string.IsNullOrWhiteSpace(p)));
    }

    public static async Task<DockerStatus> CheckDockerStatusAsync(CancellationToken ct = default)
    {
        try
        {
            using var proc = StartProcess("docker", new[] { "info", "--format", "{{.ServerVersion}}" });
            var _ = await proc.StandardOutput.ReadToEndAsync(ct).ConfigureAwait(false);
            var __ = await proc.StandardError.ReadToEndAsync(ct).ConfigureAwait(false);
            await proc.WaitForExitAsync(ct).ConfigureAwait(false);
            return proc.ExitCode == 0 ? DockerStatus.Ready : DockerStatus.DaemonStopped;
        }
        catch (Win32Exception)
        {
            if (OperatingSystem.IsWindows() && File.Exists(@"C:\Program Files\Docker\Docker\Docker Desktop.exe"))
            {
                return DockerStatus.DaemonStopped;
            }
            return DockerStatus.NotInstalled;
        }
    }

    public static async Task InstallAndStartDockerAsync(
        Action<string> onStatus,
        CancellationToken ct = default)
    {
        var status = await CheckDockerStatusAsync(ct).ConfigureAwait(false);
        if (status == DockerStatus.Ready)
        {
            return;
        }

        if (status == DockerStatus.NotInstalled)
        {
            if (!OperatingSystem.IsWindows())
            {
                throw new InvalidOperationException(
                    "Docker non trovato. Installa Docker Engine o Docker Desktop e riprova.");
            }
            onStatus("Installazione Docker Desktop via winget…");
            using var installProc = StartProcess(
                "winget",
                new[]
                {
                    "install", "-e", "--id", "Docker.DockerDesktop",
                    "--accept-package-agreements", "--accept-source-agreements", "--silent",
                });
            var stdoutTask = installProc.StandardOutput.ReadToEndAsync(ct);
            var stderrTask = installProc.StandardError.ReadToEndAsync(ct);
            await installProc.WaitForExitAsync(ct).ConfigureAwait(false);
            var stderr = await stderrTask.ConfigureAwait(false);
            var stdout = await stdoutTask.ConfigureAwait(false);
            if (installProc.ExitCode != 0 && !File.Exists(@"C:\Program Files\Docker\Docker\Docker Desktop.exe"))
            {
                var detail = string.IsNullOrWhiteSpace(stderr) ? stdout : stderr;
                throw new InvalidOperationException(
                    $"Installazione Docker Desktop non riuscita (codice {installProc.ExitCode}): {detail.Trim()}");
            }
        }

        if (OperatingSystem.IsWindows())
        {
            const string dockerDesktopExe = @"C:\Program Files\Docker\Docker\Docker Desktop.exe";
            if (File.Exists(dockerDesktopExe))
            {
                onStatus("Avvio Docker Desktop in corso…");
                Process.Start(new ProcessStartInfo
                {
                    FileName = dockerDesktopExe,
                    UseShellExecute = true,
                });
            }
        }

        onStatus("Attesa avvio del demone Docker…");
        var deadline = DateTimeOffset.UtcNow.AddSeconds(120);
        while (DateTimeOffset.UtcNow < deadline)
        {
            ct.ThrowIfCancellationRequested();
            if (await CheckDockerStatusAsync(ct).ConfigureAwait(false) == DockerStatus.Ready)
            {
                return;
            }
            await Task.Delay(3000, ct).ConfigureAwait(false);
        }

        throw new InvalidOperationException(
            "Docker Desktop non si è avviato entro 2 minuti. Apri Docker Desktop manualmente e riprova.");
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
        var refreshedPath = BuildRefreshedPath();
        if (!string.IsNullOrWhiteSpace(refreshedPath))
        {
            psi.Environment["PATH"] = refreshedPath;
            if (OperatingSystem.IsWindows())
            {
                psi.Environment["Path"] = refreshedPath;
            }
        }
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
