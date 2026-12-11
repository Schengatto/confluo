using Confluo.Core.Models;
using Microsoft.Windows.AppNotifications;
using Microsoft.Windows.AppNotifications.Builder;

namespace Confluo.Windows.Services;

/// <summary>
/// Displays native Windows App Notifications via Windows App SDK's AppNotificationManager.
/// </summary>
public sealed class WindowsNotificationService : IDisposable
{
    private bool _registered;

    public void Initialize()
    {
        if (_registered)
        {
            return;
        }

        try
        {
            AppNotificationManager.Default.Register();
            _registered = true;
        }
        catch
        {
            // Ignore registration errors in environments without notification shell support.
        }
    }

    public void ShowMessageNotification(ChatRoomSummary room, ChatMessage message)
    {
        if (!_registered)
        {
            return;
        }

        try
        {
            var title = $"{room.DisplayName} · {room.NetworkDisplayName}";
            var body = string.IsNullOrWhiteSpace(message.Body) ? "Nuovo messaggio" : message.Body;
            if (body.Length > 180)
            {
                body = body[..177] + "...";
            }

            var notification = new AppNotificationBuilder()
                .AddText(title)
                .AddText(body)
                .BuildNotification();

            AppNotificationManager.Default.Show(notification);
        }
        catch
        {
            // Never crash the app if a desktop toast fails to display.
        }
    }

    public void Dispose()
    {
        if (_registered)
        {
            try
            {
                AppNotificationManager.Default.Unregister();
            }
            catch
            {
                // Ignore cleanup errors on shutdown.
            }

            _registered = false;
        }
    }
}
