using System.Text.Json;
using Confluo.Core.Models;

namespace Confluo.Core.Security;

/// <summary>
/// Cross-platform JSON file credential store (used in tests and non-DPAPI environments).
/// On Windows, the WinUI 3 app uses DpapiCredentialStore backed by ProtectedData.
/// </summary>
public sealed class FileCredentialStore : ICredentialStore
{
    private static readonly JsonSerializerOptions JsonOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        WriteIndented = true,
    };

    private readonly string _filePath;

    public FileCredentialStore(string filePath)
    {
        _filePath = filePath;
    }

    public async Task<SessionCredentials?> LoadAsync(CancellationToken cancellationToken = default)
    {
        if (!File.Exists(_filePath))
        {
            return null;
        }

        try
        {
            await using var stream = File.OpenRead(_filePath);
            return await JsonSerializer.DeserializeAsync<SessionCredentials>(stream, JsonOptions, cancellationToken);
        }
        catch
        {
            return null;
        }
    }

    public async Task SaveAsync(SessionCredentials credentials, CancellationToken cancellationToken = default)
    {
        var directory = Path.GetDirectoryName(_filePath);
        if (!string.IsNullOrEmpty(directory))
        {
            Directory.CreateDirectory(directory);
        }

        await using var stream = File.Create(_filePath);
        await JsonSerializer.SerializeAsync(stream, credentials, JsonOptions, cancellationToken);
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
