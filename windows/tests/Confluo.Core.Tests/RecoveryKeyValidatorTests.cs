using Confluo.Core.Security;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class RecoveryKeyValidatorTests
{
    [Fact]
    public void NormalizeAndValidate_AcceptsValidMatrixKey()
    {
        const string valid = "EsTb 2345 6789 ABCD EFGH JKLM NPQR STUV WXYZ abcd efgh ijkm";
        var normalized = RecoveryKeyValidator.NormalizeAndValidate(valid);

        Assert.NotNull(normalized);
        Assert.Equal(48, normalized!.Length);
        Assert.Equal(valid, RecoveryKeyValidator.FormatGrouped(normalized));
    }

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData("too-short")]
    [InlineData("XxTb23456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkm")]
    [InlineData("Es0OIl456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkm")]
    public void NormalizeAndValidate_RejectsInvalidKeys(string candidate)
    {
        Assert.Null(RecoveryKeyValidator.NormalizeAndValidate(candidate));
    }
}
