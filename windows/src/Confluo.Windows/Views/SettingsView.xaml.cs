using System.ComponentModel;
using Confluo.Core.Models;
using Confluo.Core.ViewModels;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;

namespace Confluo.Windows.Views;

public sealed partial class SettingsView : UserControl
{
    private ConfluoViewModel? _viewModel;
    private bool _isUpdatingToggles;

    public SettingsView()
    {
        InitializeComponent();
    }

    public void Bind(ConfluoViewModel viewModel)
    {
        if (_viewModel is not null)
        {
            _viewModel.PropertyChanged -= ViewModel_PropertyChanged;
        }

        _viewModel = viewModel;
        _viewModel.PropertyChanged += ViewModel_PropertyChanged;
        RefreshState();
    }

    private void ViewModel_PropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(ConfluoViewModel.CurrentUserId)
            or nameof(ConfluoViewModel.HomeserverUrl)
            or nameof(ConfluoViewModel.DeviceId)
            or nameof(ConfluoViewModel.SyncStatus)
            or nameof(ConfluoViewModel.SyncStatusLabel)
            or nameof(ConfluoViewModel.NotificationsEnabled)
            or nameof(ConfluoViewModel.StartWithWindows))
        {
            RefreshState();
        }
    }

    private void RefreshState()
    {
        if (_viewModel is null)
        {
            return;
        }

        UserIdText.Text = string.IsNullOrWhiteSpace(_viewModel.CurrentUserId) ? "—" : _viewModel.CurrentUserId;
        HomeserverText.Text = string.IsNullOrWhiteSpace(_viewModel.HomeserverUrl) ? "—" : _viewModel.HomeserverUrl;
        DeviceIdText.Text = string.IsNullOrWhiteSpace(_viewModel.DeviceId) ? "—" : _viewModel.DeviceId;
        SyncLabelText.Text = _viewModel.SyncStatusLabel;

        SyncDot.Fill = _viewModel.SyncStatus switch
        {
            SyncStatus.Running => (Brush)Application.Current.Resources["ConfluoSuccessBrush"],
            SyncStatus.Connecting => (Brush)Application.Current.Resources["ConfluoWarningBrush"],
            SyncStatus.Offline or SyncStatus.Error => (Brush)Application.Current.Resources["ConfluoErrorBrush"],
            _ => (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
        };

        _isUpdatingToggles = true;
        NotificationsToggle.IsOn = _viewModel.NotificationsEnabled;
        StartupToggle.IsOn = _viewModel.StartWithWindows;
        _isUpdatingToggles = false;
    }

    private void NotificationsToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (_isUpdatingToggles || _viewModel is null)
        {
            return;
        }

        _viewModel.NotificationsEnabled = NotificationsToggle.IsOn;
    }

    private void StartupToggle_Toggled(object sender, RoutedEventArgs e)
    {
        if (_isUpdatingToggles || _viewModel is null)
        {
            return;
        }

        _viewModel.StartWithWindows = StartupToggle.IsOn;
    }

    private void SaveRecoveryKey_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel is null)
        {
            return;
        }

        var key = RecoveryKeyBox.Password.Trim();
        if (string.IsNullOrWhiteSpace(key))
        {
            RecoveryInfoBar.Severity = InfoBarSeverity.Warning;
            RecoveryInfoBar.Title = "Chiave vuota";
            RecoveryInfoBar.Message = "Inserisci una Security Key valida.";
            RecoveryInfoBar.IsOpen = true;
            return;
        }

        _viewModel.RecoveryKeyInput = key;
        RecoveryKeyBox.Password = string.Empty;
        RecoveryInfoBar.Severity = InfoBarSeverity.Success;
        RecoveryInfoBar.Title = "Chiave registrata";
        RecoveryInfoBar.Message = "La Recovery Key è stata memorizzata in memoria per questa sessione.";
        RecoveryInfoBar.IsOpen = true;
    }

    private async void LogoutButton_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel is null)
        {
            return;
        }

        var dialog = new ContentDialog
        {
            Title = "Disconnetti da Confluo?",
            Content = "Dovrai inserire nuovamente le credenziali Matrix per accedere su questo PC.",
            PrimaryButtonText = "Disconnetti",
            CloseButtonText = "Annulla",
            DefaultButton = ContentDialogButton.Close,
            RequestedTheme = ElementTheme.Dark,
            XamlRoot = XamlRoot,
        };

        var result = await dialog.ShowAsync();
        if (result == ContentDialogResult.Primary)
        {
            await _viewModel.LogoutAsync();
        }
    }
}
