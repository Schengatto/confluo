using System.Security.Cryptography;
using System.Text;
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
            notification.Group = ToNotificationGroup(room.Id);

            AppNotificationManager.Default.Show(notification);
        }
        catch
        {
            // Never crash the app if a desktop toast fails to display.
        }
    }

    public async Task ClearRoomNotificationsAsync(string roomId)
    {
        if (!_registered || string.IsNullOrWhiteSpace(roomId))
        {
            return;
        }

        try
        {
            await AppNotificationManager.Default.RemoveByGroupAsync(ToNotificationGroup(roomId));
        }
        catch
        {
            // Ignore shell cleanup failures.
        }
    }

    private static string ToNotificationGroup(string roomId)
    {
        var hash = SHA256.HashData(Encoding.UTF8.GetBytes(roomId));
        return Convert.ToHexString(hash, 0, 16);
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
