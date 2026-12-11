using Confluo.Core.ViewModels;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Windows.System;

namespace Confluo.Windows.Views;

public sealed partial class LoginView : UserControl
{
    private ConfluoViewModel? _viewModel;

    public LoginView()
    {
        InitializeComponent();
    }

    public void Bind(ConfluoViewModel viewModel)
    {
        _viewModel = viewModel;
    }

    private async void LoginButton_Click(object sender, RoutedEventArgs e)
    {
        await SubmitLoginAsync();
    }

    private async void Input_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == VirtualKey.Enter)
        {
            e.Handled = true;
            await SubmitLoginAsync();
        }
    }

    private async Task SubmitLoginAsync()
    {
        if (_viewModel is null)
        {
            return;
        }

        ErrorInfoBar.IsOpen = false;
        LoginButton.IsEnabled = false;
        LoginProgress.IsActive = true;
        LoginProgress.Visibility = Visibility.Visible;
        LoginButtonText.Text = "Accesso in corso...";

        try
        {
            var ok = await _viewModel.LoginAsync(
                HomeserverBox.Text,
                UsernameBox.Text,
                PasswordBox.Password);

            if (!ok)
            {
                ErrorInfoBar.Message = _viewModel.ErrorMessage ?? "Credenziali non valide o server irraggiungibile.";
                ErrorInfoBar.IsOpen = true;
            }
            else
            {
                PasswordBox.Password = string.Empty;
            }
        }
        finally
        {
            LoginButton.IsEnabled = true;
            LoginProgress.IsActive = false;
            LoginProgress.Visibility = Visibility.Collapsed;
            LoginButtonText.Text = "Accedi a Confluo";
        }
    }
}
