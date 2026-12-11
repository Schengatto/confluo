using Confluo.Core.Setup;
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

    private async void SetupWizardButton_Click(object sender, RoutedEventArgs e)
    {
        var accessCombo = new ComboBox
        {
            Header = "Accesso remoto",
            HorizontalAlignment = HorizontalAlignment.Stretch,
            ItemsSource = new[]
            {
                "Confluo Relay (30 gg gratis, poi €2,99/mese o €29/anno)",
                "Tailscale (gratis, richiede app Tailscale)",
                "Dominio proprio (HTTPS/Caddy)",
            },
            SelectedIndex = 0,
        };
        var targetCombo = new ComboBox
        {
            Header = "Destinazione",
            HorizontalAlignment = HorizontalAlignment.Stretch,
            ItemsSource = new[] { "Questo PC (Docker Desktop)", "Server remoto (SSH)" },
            SelectedIndex = 0,
        };
        var sshBox = new TextBox
        {
            Header = "Host SSH",
            PlaceholderText = "es. user@192.168.1.10",
            Visibility = Visibility.Collapsed,
        };
        var domainBox = new TextBox
        {
            Header = "Dominio / Hostname",
            PlaceholderText = "es. pc-casa.tail1234.ts.net",
            Visibility = Visibility.Collapsed,
        };
        var userBox = new TextBox
        {
            Header = "Username admin",
            Text = "lorenzo",
        };
        var statusText = new TextBlock
        {
            TextWrapping = TextWrapping.Wrap,
            Text = "Pronto a configurare Synapse + bridge Mautrix tramite backend/confluo_setup.py.",
        };

        targetCombo.SelectionChanged += (_, _) =>
        {
            sshBox.Visibility = targetCombo.SelectedIndex == 1
                ? Visibility.Visible
                : Visibility.Collapsed;
        };

        accessCombo.SelectionChanged += (_, _) =>
        {
            switch (accessCombo.SelectedIndex)
            {
                case 0:
                    domainBox.Visibility = Visibility.Collapsed;
                    break;
                case 1:
                    domainBox.Header = "Hostname Tailscale";
                    domainBox.PlaceholderText = "es. pc-casa.tail1234.ts.net";
                    domainBox.Visibility = Visibility.Visible;
                    break;
                default:
                    domainBox.Header = "Dominio HTTPS";
                    domainBox.PlaceholderText = "es. matrix.tuodominio.it";
                    domainBox.Visibility = Visibility.Visible;
                    break;
            }
        };

        var panel = new StackPanel { Spacing = 10 };
        panel.Children.Add(targetCombo);
        panel.Children.Add(sshBox);
        panel.Children.Add(accessCombo);
        panel.Children.Add(domainBox);
        panel.Children.Add(userBox);
        panel.Children.Add(statusText);

        var dialog = new ContentDialog
        {
            Title = "Configura server Confluo",
            Content = panel,
            PrimaryButtonText = "Avvia installazione",
            CloseButtonText = "Annulla",
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot,
        };

        if (await dialog.ShowAsync() != ContentDialogResult.Primary)
        {
            return;
        }

        var isSsh = targetCombo.SelectedIndex == 1;
        var mode = accessCombo.SelectedIndex switch
        {
            0 => BackendAccessMode.Relay,
            1 => BackendAccessMode.Tailscale,
            _ => BackendAccessMode.Domain,
        };
        var targetValue = isSsh
            ? sshBox.Text.Trim()
            : Path.Combine(AppContext.BaseDirectory, "backend", "confluo_setup.py");

        var req = new BackendSetupRequest(
            IsSshRemote: isSsh,
            ScriptOrRemoteTarget: targetValue,
            AccessMode: mode,
            Domain: mode == BackendAccessMode.Relay ? string.Empty : domainBox.Text.Trim(),
            AdminUser: userBox.Text.Trim(),
            Profiles: new[] { "whatsapp", "telegram", "push" });

        ErrorInfoBar.IsOpen = false;
        LoginButton.IsEnabled = false;
        try
        {
            await BackendSetupRunner.RunAsync(req, ev =>
            {
                if (ev.Event == "ready" && !string.IsNullOrWhiteSpace(ev.Homeserver))
                {
                    DispatcherQueue.TryEnqueue(() =>
                    {
                        HomeserverBox.Text = ev.Homeserver;
                        if (!string.IsNullOrWhiteSpace(ev.Username))
                        {
                            UsernameBox.Text = ev.Username;
                        }
                        if (!string.IsNullOrWhiteSpace(ev.AdminPassword))
                        {
                            PasswordBox.Password = ev.AdminPassword;
                        }
                    });
                }
            });
        }
        catch (Exception ex)
        {
            ErrorInfoBar.Message = $"Setup non riuscito: {ex.Message}";
            ErrorInfoBar.IsOpen = true;
        }
        finally
        {
            LoginButton.IsEnabled = true;
        }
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
