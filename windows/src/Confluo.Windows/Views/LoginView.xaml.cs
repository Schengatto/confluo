using System.Runtime.InteropServices.WindowsRuntime;
using Confluo.Core.Pairing;
using Confluo.Core.Setup;
using Confluo.Core.ViewModels;
using Confluo.Windows.Services;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.ApplicationModel.DataTransfer;
using Windows.Storage.Streams;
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
            Text = "Avvia il server base (Synapse + PostgreSQL). I singoli bridge (WhatsApp, Telegram, Signal, ecc.) vengono scaricati automaticamente quando li colleghi dalla schermata Sorgenti.",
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
        string targetValue;
        if (isSsh)
        {
            targetValue = sshBox.Text.Trim();
            if (string.IsNullOrWhiteSpace(targetValue))
            {
                ErrorInfoBar.Title = "Configurazione non valida";
                ErrorInfoBar.Message = "Inserisci l'host SSH (es. user@192.168.1.10).";
                ErrorInfoBar.IsOpen = true;
                return;
            }
        }
        else
        {
            var located = BackendSetupRunner.LocateLocalSetupScript();
            if (located is null)
            {
                ErrorInfoBar.Title = "Script backend non trovato";
                ErrorInfoBar.Message = "Impossibile trovare backend/confluo_setup.py accanto all'app o nel repository.";
                ErrorInfoBar.IsOpen = true;
                return;
            }
            targetValue = located;
        }

        var req = new BackendSetupRequest(
            IsSshRemote: isSsh,
            ScriptOrRemoteTarget: targetValue,
            AccessMode: mode,
            Domain: mode == BackendAccessMode.Relay ? string.Empty : domainBox.Text.Trim(),
            AdminUser: userBox.Text.Trim(),
            Profiles: null);

        ErrorInfoBar.IsOpen = false;
        LoginButton.IsEnabled = false;
        SetupWizardButton.IsEnabled = false;
        LoginProgress.IsActive = true;
        LoginProgress.Visibility = Visibility.Visible;
        LoginButtonText.Text = "Configurazione server in corso...";
        BackendSetupEvent? readyEvent = null;
        try
        {
            if (!isSsh)
            {
                LoginButtonText.Text = "Verifica Docker Desktop…";
                var dockerStatus = await BackendSetupRunner.CheckDockerStatusAsync();
                if (dockerStatus != DockerStatus.Ready)
                {
                    var isMissing = dockerStatus == DockerStatus.NotInstalled;
                    var dockerDialog = new ContentDialog
                    {
                        Title = isMissing ? "Docker Desktop non installato" : "Docker Desktop non avviato",
                        Content = new TextBlock
                        {
                            Text = isMissing
                                ? "Per eseguire il server Confluo su questo PC serve Docker Desktop. Vuoi installarlo e avviarlo automaticamente adesso?"
                                : "Docker Desktop è installato ma il demone non è ancora avviato. Vuoi avviarlo automaticamente adesso?",
                            TextWrapping = TextWrapping.Wrap,
                        },
                        PrimaryButtonText = isMissing ? "Installa e avvia Docker" : "Avvia Docker",
                        CloseButtonText = "Annulla",
                        DefaultButton = ContentDialogButton.Primary,
                        XamlRoot = XamlRoot,
                    };
                    if (await dockerDialog.ShowAsync() != ContentDialogResult.Primary)
                    {
                        return;
                    }

                    await BackendSetupRunner.InstallAndStartDockerAsync(msg =>
                        DispatcherQueue.TryEnqueue(() => LoginButtonText.Text = msg));
                }
            }

            await BackendSetupRunner.RunAsync(req, ev =>
            {
                if (ev.Event == "step" && !string.IsNullOrWhiteSpace(ev.Message))
                {
                    var label = ev.Step.HasValue && ev.Total.HasValue
                        ? $"Setup {ev.Step}/{ev.Total}: {ev.Message}"
                        : ev.Message;
                    DispatcherQueue.TryEnqueue(() => LoginButtonText.Text = label);
                }
                else if (ev.Event == "ready" && !string.IsNullOrWhiteSpace(ev.Homeserver))
                {
                    readyEvent = ev;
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

            if (readyEvent is not null)
            {
                var settingsStore = new WindowsSettingsStore();
                var currentSettings = settingsStore.Load();
                settingsStore.Save(currentSettings with
                {
                    BackendIsSsh = isSsh,
                    BackendSshHost = isSsh ? targetValue : string.Empty,
                });
                await ShowSetupReadyDialogAsync(readyEvent);
            }
        }
        catch (Exception ex)
        {
            ErrorInfoBar.Title = "Setup non riuscito";
            ErrorInfoBar.Message = ex.Message;
            ErrorInfoBar.IsOpen = true;
        }
        finally
        {
            LoginButton.IsEnabled = true;
            SetupWizardButton.IsEnabled = true;
            LoginProgress.IsActive = false;
            LoginProgress.Visibility = Visibility.Collapsed;
            LoginButtonText.Text = "Accedi a Confluo";
        }
    }

    private async Task ShowSetupReadyDialogAsync(BackendSetupEvent ready)
    {
        var infoPanel = new StackPanel { Spacing = 8 };
        infoPanel.Children.Add(new TextBlock
        {
            Text = "Il server Confluo è pronto e i campi di accesso sono stati precompilati.",
            TextWrapping = TextWrapping.Wrap,
        });
        infoPanel.Children.Add(new TextBlock
        {
            Text = $"Homeserver: {ready.Homeserver}",
            IsTextSelectionEnabled = true,
            TextWrapping = TextWrapping.Wrap,
        });
        if (!string.IsNullOrWhiteSpace(ready.RelayTrialExpires))
        {
            infoPanel.Children.Add(new TextBlock
            {
                Text = $"Prova Confluo Relay attiva fino al: {ready.RelayTrialExpires}",
                TextWrapping = TextWrapping.Wrap,
            });
        }
        if (!string.IsNullOrWhiteSpace(ready.PairingUri))
        {
            try
            {
                var pngBytes = PairingUri.RenderQrPng(ready.PairingUri);
                using var stream = new InMemoryRandomAccessStream();
                await stream.WriteAsync(pngBytes.AsBuffer());
                stream.Seek(0);
                var bmp = new BitmapImage();
                await bmp.SetSourceAsync(stream);
                infoPanel.Children.Add(new Border
                {
                    HorizontalAlignment = HorizontalAlignment.Center,
                    Background = new SolidColorBrush(Colors.White),
                    CornerRadius = new CornerRadius(12),
                    Padding = new Thickness(10),
                    Child = new Image
                    {
                        Source = bmp,
                        Width = 180,
                        Height = 180,
                        Stretch = Stretch.Uniform,
                    },
                });
            }
            catch
            {
                // Fallback to text box below if QR rendering fails.
            }

            infoPanel.Children.Add(new TextBox
            {
                Header = "Link di pairing mobile (valido 5 minuti)",
                Text = ready.PairingUri,
                IsReadOnly = true,
            });
        }

        var summaryDialog = new ContentDialog
        {
            Title = "Server Confluo configurato",
            Content = infoPanel,
            PrimaryButtonText = !string.IsNullOrWhiteSpace(ready.PairingUri) ? "Copia link pairing" : "OK",
            CloseButtonText = !string.IsNullOrWhiteSpace(ready.PairingUri) ? "Chiudi" : string.Empty,
            DefaultButton = ContentDialogButton.Primary,
            XamlRoot = XamlRoot,
        };

        var result = await summaryDialog.ShowAsync();
        if (result == ContentDialogResult.Primary && !string.IsNullOrWhiteSpace(ready.PairingUri))
        {
            var pkg = new DataPackage();
            pkg.SetText(ready.PairingUri);
            Clipboard.SetContent(pkg);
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
