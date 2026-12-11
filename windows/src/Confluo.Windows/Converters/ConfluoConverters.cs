using System.Globalization;
using Confluo.Core.Models;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Data;
using Microsoft.UI.Xaml.Media;
using Windows.UI;

namespace Confluo.Windows.Converters;

public static class ColorParser
{
    public static Color ParseHex(string? hex, Color fallback)
    {
        if (string.IsNullOrWhiteSpace(hex))
        {
            return fallback;
        }

        var clean = hex.Trim().TrimStart('#');
        if (clean.Length == 6 &&
            byte.TryParse(clean[0..2], NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var r) &&
            byte.TryParse(clean[2..4], NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var g) &&
            byte.TryParse(clean[4..6], NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var b))
        {
            return Color.FromArgb(255, r, g, b);
        }

        if (clean.Length == 8 &&
            byte.TryParse(clean[0..2], NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var a) &&
            byte.TryParse(clean[2..4], NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var r8) &&
            byte.TryParse(clean[4..6], NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var g8) &&
            byte.TryParse(clean[6..8], NumberStyles.HexNumber, CultureInfo.InvariantCulture, out var b8))
        {
            return Color.FromArgb(a, r8, g8, b8);
        }

        return fallback;
    }
}

public sealed class HexToBrushConverter : IValueConverter
{
    private static readonly Color DefaultViolet = Color.FromArgb(255, 0x7B, 0x61, 0xFF);

    public object Convert(object value, Type targetType, object parameter, string language)
    {
        var hex = value as string;
        return new SolidColorBrush(ColorParser.ParseHex(hex, DefaultViolet));
    }

    public object ConvertBack(object value, Type targetType, object parameter, string language) =>
        throw new NotSupportedException();
}

public sealed class BoolToVisibilityConverter : IValueConverter
{
    public object Convert(object value, Type targetType, object parameter, string language)
    {
        var flag = value is bool b && b;
        var invert = string.Equals(parameter as string, "Invert", StringComparison.OrdinalIgnoreCase);
        if (invert)
        {
            flag = !flag;
        }

        return flag ? Visibility.Visible : Visibility.Collapsed;
    }

    public object ConvertBack(object value, Type targetType, object parameter, string language) =>
        value is Visibility v && v == Visibility.Visible;
}

public sealed class StringToVisibilityConverter : IValueConverter
{
    public object Convert(object value, Type targetType, object parameter, string language)
    {
        var hasText = !string.IsNullOrWhiteSpace(value as string);
        var invert = string.Equals(parameter as string, "Invert", StringComparison.OrdinalIgnoreCase);
        if (invert)
        {
            hasText = !hasText;
        }

        return hasText ? Visibility.Visible : Visibility.Collapsed;
    }

    public object ConvertBack(object value, Type targetType, object parameter, string language) =>
        throw new NotSupportedException();
}

public sealed class MessageAlignmentConverter : IValueConverter
{
    public object Convert(object value, Type targetType, object parameter, string language) =>
        value is bool isOwn && isOwn ? HorizontalAlignment.Right : HorizontalAlignment.Left;

    public object ConvertBack(object value, Type targetType, object parameter, string language) =>
        throw new NotSupportedException();
}

public sealed class MessageBubbleBrushConverter : IValueConverter
{
    private static readonly SolidColorBrush FallbackOwnBrush = new(Color.FromArgb(255, 0x7B, 0x61, 0xFF));
    private static readonly SolidColorBrush FallbackIncomingBrush = new(Color.FromArgb(255, 0x1F, 0x24, 0x30));

    public object Convert(object value, Type targetType, object parameter, string language)
    {
        var isOwn = value is bool b && b;
        var key = isOwn ? "ConfluoPrimaryBrush" : "ConfluoSurfaceElevatedBrush";
        if (Application.Current?.Resources.TryGetValue(key, out var resource) == true && resource is Brush brush)
        {
            return brush;
        }
        return isOwn ? FallbackOwnBrush : FallbackIncomingBrush;
    }

    public object ConvertBack(object value, Type targetType, object parameter, string language) =>
        throw new NotSupportedException();
}

public sealed class SyncStatusBrushConverter : IValueConverter
{
    private static readonly SolidColorBrush RunningBrush = new(Color.FromArgb(255, 0x22, 0xC5, 0x5E));
    private static readonly SolidColorBrush ConnectingBrush = new(Color.FromArgb(255, 0xF5, 0x9E, 0x0B));
    private static readonly SolidColorBrush ErrorBrush = new(Color.FromArgb(255, 0xEF, 0x44, 0x44));
    private static readonly SolidColorBrush IdleBrush = new(Color.FromArgb(255, 0x9C, 0xA3, 0xAF));

    public object Convert(object value, Type targetType, object parameter, string language) => value switch
    {
        SyncStatus.Running => RunningBrush,
        SyncStatus.Connecting => ConnectingBrush,
        SyncStatus.Offline or SyncStatus.Error => ErrorBrush,
        _ => IdleBrush,
    };

    public object ConvertBack(object value, Type targetType, object parameter, string language) =>
        throw new NotSupportedException();
}
