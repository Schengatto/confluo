using Confluo.Core.Models;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class ThemeModeTests
{
    [Fact]
    public void DefaultThemeModeIsSystem()
    {
        Assert.Equal(ThemeMode.System, default(ThemeMode));
    }

    [Fact]
    public void EnumContainsSystemLightAndDark()
    {
        var values = Enum.GetValues<ThemeMode>();
        Assert.Equal(new[] { ThemeMode.System, ThemeMode.Light, ThemeMode.Dark }, values);
    }
}
