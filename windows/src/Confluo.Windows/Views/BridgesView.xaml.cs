using System.Collections.Specialized;
using Confluo.Core.Models;
using Confluo.Core.ViewModels;
using Confluo.Windows.Converters;
using Microsoft.UI;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.UI;

namespace Confluo.Windows.Views;

public sealed partial class BridgesView : UserControl
{
    private static readonly BridgeCategory[] DisplayCategories =
    {
        BridgeCategory.Messaging,
        BridgeCategory.Social,
        BridgeCategory.Marketplace,
        BridgeCategory.Ai,
    };

    private static readonly string[] QuickCommands =
    {
        "help",
        "login",
        "login-qr",
        "list-logins",
        "ping",
    };

    private ConfluoViewModel? _viewModel;
    private BridgeCategory? _selectedCategory;

    public BridgesView()
    {
        InitializeComponent();
        BuildCategoryFilters();
    }

    public void Bind(ConfluoViewModel viewModel)
    {
        if (_viewModel is not null)
        {
            _viewModel.Bridges.CollectionChanged -= Bridges_CollectionChanged;
        }

        _viewModel = viewModel;
        _viewModel.Bridges.CollectionChanged += Bridges_CollectionChanged;
        RebuildSections();
    }

    private void Bridges_CollectionChanged(object? sender, NotifyCollectionChangedEventArgs e)
    {
        RebuildSections();
    }

    private void BuildCategoryFilters()
    {
        CategoryFilterBar.Children.Clear();
        CategoryFilterBar.Children.Add(CreateFilterChip("Tutti", null));
        foreach (var cat in DisplayCategories)
        {
            CategoryFilterBar.Children.Add(CreateFilterChip(cat.GetLabel(), cat));
        }
    }

    private Button CreateFilterChip(string label, BridgeCategory? category)
    {
        var isSelected = _selectedCategory == category;
        var button = new Button
        {
            Content = label,
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(14, 6, 14, 6),
            FontSize = 12,
            FontWeight = isSelected ? FontWeights.SemiBold : FontWeights.Normal,
            Background = isSelected
                ? (Brush)Application.Current.Resources["ConfluoPrimaryContainerBrush"]
                : (Brush)Application.Current.Resources["ConfluoSurfaceElevatedBrush"],
            Foreground = isSelected
                ? (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"]
                : (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
            BorderBrush = isSelected
                ? (Brush)Application.Current.Resources["ConfluoPrimaryBrush"]
                : (Brush)Application.Current.Resources["ConfluoBorderBrush"],
            BorderThickness = new Thickness(1),
        };

        button.Click += (_, _) =>
        {
            _selectedCategory = category;
            BuildCategoryFilters();
            RebuildSections();
        };

        return button;
    }

    private void RebuildSections()
    {
        CategoriesHost.Children.Clear();
        if (_viewModel is null)
        {
            return;
        }

        var categoriesToShow = _selectedCategory.HasValue
            ? new[] { _selectedCategory.Value }
            : DisplayCategories;

        foreach (var category in categoriesToShow)
        {
            var items = _viewModel.Bridges.Where(b => b.Category == category).ToList();
            if (items.Count == 0)
            {
                continue;
            }

            var sectionPanel = new StackPanel { Spacing = 12 };
            sectionPanel.Children.Add(new TextBlock
            {
                Text = category.GetLabel(),
                FontSize = 16,
                FontWeight = FontWeights.SemiBold,
                Foreground = (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"],
            });

            var grid = new Grid { ColumnSpacing = 14, RowSpacing = 14 };
            const int columns = 3;
            for (var c = 0; c < columns; c++)
            {
                grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            }

            var rows = (int)Math.Ceiling(items.Count / (double)columns);
            for (var r = 0; r < rows; r++)
            {
                grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            }

            for (var i = 0; i < items.Count; i++)
            {
                var card = BuildBridgeCard(items[i]);
                Grid.SetRow(card, i / columns);
                Grid.SetColumn(card, i % columns);
                grid.Children.Add(card);
            }

            sectionPanel.Children.Add(grid);
            CategoriesHost.Children.Add(sectionPanel);
        }
    }

    private Border BuildBridgeCard(BridgeStatus bridge)
    {
        var brandColor = ColorParser.ParseHex(bridge.BadgeColorHex, Color.FromArgb(255, 0x7B, 0x61, 0xFF));
        var statusBrush = bridge.IsConnected
            ? (Brush)Application.Current.Resources["ConfluoSuccessBrush"]
            : bridge.IsWorkInProgress
                ? (Brush)Application.Current.Resources["ConfluoWarningBrush"]
                : (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"];

        var card = new Border
        {
            Background = (Brush)Application.Current.Resources["ConfluoSurfaceElevatedBrush"],
            BorderBrush = (Brush)Application.Current.Resources["ConfluoBorderBrush"],
            BorderThickness = new Thickness(1),
            CornerRadius = new CornerRadius(14),
            Padding = new Thickness(16),
            MinWidth = 280,
        };

        var root = new StackPanel { Spacing = 12 };

        // Top row: brand badge + title + status pill
        var header = new Grid { ColumnSpacing = 12 };
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

        var badge = new Border
        {
            Width = 40,
            Height = 40,
            CornerRadius = new CornerRadius(12),
            Background = new SolidColorBrush(brandColor),
            Child = new TextBlock
            {
                Text = bridge.ShortLabel,
                Foreground = new SolidColorBrush(Colors.White),
                FontWeight = FontWeights.Bold,
                FontSize = 13,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Center,
            },
        };
        Grid.SetColumn(badge, 0);
        header.Children.Add(badge);

        var titleStack = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        titleStack.Children.Add(new TextBlock
        {
            Text = bridge.DisplayName,
            FontSize = 14,
            FontWeight = FontWeights.SemiBold,
            Foreground = (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"],
            TextTrimming = TextTrimming.CharacterEllipsis,
        });
        titleStack.Children.Add(new TextBlock
        {
            Text = bridge.BotUserId,
            FontSize = 11,
            Foreground = (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
            TextTrimming = TextTrimming.CharacterEllipsis,
        });
        Grid.SetColumn(titleStack, 1);
        header.Children.Add(titleStack);

        var statusPill = new Border
        {
            CornerRadius = new CornerRadius(10),
            Padding = new Thickness(8, 3, 8, 3),
            Background = (Brush)Application.Current.Resources["ConfluoSurfaceBrush"],
            BorderBrush = statusBrush,
            BorderThickness = new Thickness(1),
            VerticalAlignment = VerticalAlignment.Top,
            Child = new TextBlock
            {
                Text = bridge.StatusLabel,
                FontSize = 11,
                FontWeight = FontWeights.SemiBold,
                Foreground = statusBrush,
            },
        };
        Grid.SetColumn(statusPill, 2);
        header.Children.Add(statusPill);

        root.Children.Add(header);

        // Summary text
        root.Children.Add(new TextBlock
        {
            Text = bridge.Summary,
            FontSize = 12,
            Foreground = (Brush)Application.Current.Resources["ConfluoTextSecondaryBrush"],
            TextWrapping = TextWrapping.Wrap,
        });

        // Quick command chips
        var cmdRow1 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
        var cmdRow2 = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };

        for (var i = 0; i < QuickCommands.Length; i++)
        {
            var cmd = QuickCommands[i];
            var chip = new Button
            {
                Content = cmd,
                FontSize = 11,
                Padding = new Thickness(9, 4, 9, 4),
                CornerRadius = new CornerRadius(8),
                Background = (Brush)Application.Current.Resources["ConfluoSurfaceBrush"],
                Foreground = (Brush)Application.Current.Resources["ConfluoTextPrimaryBrush"],
                BorderBrush = (Brush)Application.Current.Resources["ConfluoBorderBrush"],
                BorderThickness = new Thickness(1),
            };
            chip.Click += async (_, _) =>
            {
                if (_viewModel is not null)
                {
                    await _viewModel.SendBridgeCommandAsync(bridge, cmd);
                }
            };

            if (i < 3)
            {
                cmdRow1.Children.Add(chip);
            }
            else
            {
                cmdRow2.Children.Add(chip);
            }
        }

        root.Children.Add(cmdRow1);
        root.Children.Add(cmdRow2);

        // Optional WebView login button for Marketplace bridges
        if (bridge.SupportsWebViewLogin && !string.IsNullOrWhiteSpace(bridge.WebViewLoginUrl))
        {
            var webBtn = new Button
            {
                Content = $"Accedi a {bridge.DisplayName} nel browser",
                Style = (Style)Application.Current.Resources["ConfluoPrimaryButtonStyle"],
                HorizontalAlignment = HorizontalAlignment.Stretch,
                FontSize = 12,
                Padding = new Thickness(12, 7, 12, 7),
            };
            webBtn.Click += async (_, _) =>
            {
                var dialog = new BridgeWebViewDialog(bridge.Network, bridge.WebViewLoginUrl)
                {
                    XamlRoot = XamlRoot,
                };
                await dialog.ShowAsync();
            };
            root.Children.Add(webBtn);
        }

        card.Child = root;
        return card;
    }
}
