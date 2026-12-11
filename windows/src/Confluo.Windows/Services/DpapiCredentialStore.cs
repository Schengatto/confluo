using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Confluo.Core.Models;
using Confluo.Core.Security;

namespace Confluo.Windows.Services;

/// <summary>
/// Persists Matrix session credentials encrypted with Windows DPAPI (ProtectedData, CurrentUser scope)
/// under %LOCALAPPDATA%\Confluo\session.dat.
/// </summary>
public sealed class DpapiCredentialStore : ICredentialStore
{
    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("Confluo.Windows.Session.v1");

    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
    };

    private readonly string _filePath;

    public DpapiCredentialStore(string? customDirectory = null)
    {
        var baseDir = customDirectory ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "Confluo");
        _filePath = Path.Combine(baseDir, "session.dat");
    }

    public async Task<SessionCredentials?> LoadAsync(CancellationToken cancellationToken = default)
    {
        if (!File.Exists(_filePath))
        {
            return null;
        }

        try
        {
            var encrypted = await File.ReadAllBytesAsync(_filePath, cancellationToken);
            var decrypted = ProtectedData.Unprotect(encrypted, Entropy, DataProtectionScope.CurrentUser);
            try
            {
                return JsonSerializer.Deserialize<SessionCredentials>(decrypted, JsonOptions);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(decrypted);
            }
        }
        catch
        {
            return null;
        }
    }

    public async Task SaveAsync(SessionCredentials credentials, CancellationToken cancellationToken = default)
    {
        var dir = Path.GetDirectoryName(_filePath);
        if (!string.IsNullOrEmpty(dir))
        {
            Directory.CreateDirectory(dir);
        }

        var plainBytes = JsonSerializer.SerializeToUtf8Bytes(credentials, JsonOptions);
        byte[] encrypted;
        try
        {
            encrypted = ProtectedData.Protect(plainBytes, Entropy, DataProtectionScope.CurrentUser);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(plainBytes);
        }

        var tempPath = $"{_filePath}.{Guid.NewGuid():N}.tmp";
        await File.WriteAllBytesAsync(tempPath, encrypted, cancellationToken);
        File.Move(tempPath, _filePath, overwrite: true);
    }

    public Task ClearAsync(CancellationToken cancellationToken = default)
    {
        if (File.Exists(_filePath))
        {
            File.Delete(_filePath);
        }

        return Task.CompletedTask;
    }
}
