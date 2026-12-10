using Confluo.Core.Models;

namespace Confluo.Core.Security;

public interface ICredentialStore
{
    Task<SessionCredentials?> LoadAsync(CancellationToken cancellationToken = default);

    Task SaveAsync(SessionCredentials credentials, CancellationToken cancellationToken = default);

    Task ClearAsync(CancellationToken cancellationToken = default);
}
