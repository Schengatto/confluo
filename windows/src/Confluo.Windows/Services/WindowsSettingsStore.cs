using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Confluo.Core.Models;

namespace Confluo.Windows.Services;

public sealed record WindowsUserSettings(
    bool NotificationsEnabled = true,
    bool StartWithWindows = false,
    ThemeMode ThemeMode = ThemeMode.System,
    bool AutoTranscribeAudio = false,
    string SttBaseUrl = "",
    bool IncognitoGlobal = false,
    IReadOnlyList<string>? IncognitoRoomIds = null,
    bool BackendIsSsh = false,
    string BackendSshHost = ""
);

/// <summary>
/// Persists Windows user preferences in %LOCALAPPDATA%\Confluo\settings.json
/// and DPAPI-protected E2EE recovery key in %LOCALAPPDATA%\Confluo\recovery.dat.
/// </summary>
public sealed class WindowsSettingsStore
{
    private static readonly byte[] RecoveryEntropy = Encoding.UTF8.GetBytes("Confluo.Windows.RecoveryKey.v1");

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        WriteIndented = true,
        Converters = { new JsonStringEnumConverter(JsonNamingPolicy.CamelCase) },
    };

    private readonly string _settingsPath;
    private readonly string _recoveryKeyPath;

    public WindowsSettingsStore(string? customDirectory = null)
    {
        var baseDir = customDirectory ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "Confluo");
        _settingsPath = Path.Combine(baseDir, "settings.json");
        _recoveryKeyPath = Path.Combine(baseDir, "recovery.dat");
    }

    public WindowsUserSettings Load()
    {
        try
        {
            if (!File.Exists(_settingsPath))
            {
                return new WindowsUserSettings(
                    NotificationsEnabled: true,
                    StartWithWindows: WindowsStartupService.IsEnabled());
            }

            var json = File.ReadAllText(_settingsPath);
            return JsonSerializer.Deserialize<WindowsUserSettings>(json, JsonOptions) ?? new WindowsUserSettings();
        }
        catch
        {
            return new WindowsUserSettings();
        }
    }

    public void Save(WindowsUserSettings settings)
    {
        try
        {
            var dir = Path.GetDirectoryName(_settingsPath);
            if (!string.IsNullOrEmpty(dir))
            {
                Directory.CreateDirectory(dir);
            }

            var json = JsonSerializer.Serialize(settings, JsonOptions);
            var tempPath = $"{_settingsPath}.{Guid.NewGuid():N}.tmp";
            File.WriteAllText(tempPath, json, Encoding.UTF8);
            File.Move(tempPath, _settingsPath, overwrite: true);
        }
        catch
        {
            // Ignore settings write failures.
        }
    }

    public void SaveRecoveryKey(string normalizedKey)
    {
        var dir = Path.GetDirectoryName(_recoveryKeyPath);
        if (!string.IsNullOrEmpty(dir))
        {
            Directory.CreateDirectory(dir);
        }

        var plainBytes = Encoding.UTF8.GetBytes(normalizedKey);
        byte[] encrypted;
        try
        {
            encrypted = ProtectedData.Protect(plainBytes, RecoveryEntropy, DataProtectionScope.CurrentUser);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(plainBytes);
        }

        var tempPath = $"{_recoveryKeyPath}.{Guid.NewGuid():N}.tmp";
        File.WriteAllBytes(tempPath, encrypted);
        File.Move(tempPath, _recoveryKeyPath, overwrite: true);
    }

    public void ClearRecoveryKey()
    {
        if (File.Exists(_recoveryKeyPath))
        {
            File.Delete(_recoveryKeyPath);
        }
    }
}
