using Confluo.Core.Matrix;
using Confluo.Core.ViewModels;
using Confluo.Windows.Services;
using Confluo.Windows.Views;
using Microsoft.UI.Xaml;

namespace Confluo.Windows;

public partial class App : Application
{
    private MainWindow? _mainWindow;
    private WindowsNotificationService? _notificationService;

    public App()
    {
        InitializeComponent();
    }

    public ConfluoViewModel? ViewModel { get; private set; }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        var matrixClient = new MatrixHttpClient();
        var credentialStore = new DpapiCredentialStore();
        ViewModel = new ConfluoViewModel(matrixClient, credentialStore);

        _notificationService = new WindowsNotificationService();
        _notificationService.Initialize();
        ViewModel.NewIncomingMessage += (room, msg) =>
            _notificationService.ShowMessageNotification(room, msg);
        ViewModel.RoomRead += roomId =>
            _ = _notificationService.ClearRoomNotificationsAsync(roomId);

        _mainWindow = new MainWindow(ViewModel);
        _mainWindow.Closed += (_, _) =>
        {
            _notificationService?.Dispose();
            ViewModel?.Dispose();
        };
        _mainWindow.Activate();
    }
}
