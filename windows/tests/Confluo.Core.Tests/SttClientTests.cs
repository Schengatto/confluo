using System.Net;
using System.Text;
using Confluo.Core.STT;
using Xunit;

namespace Confluo.Core.Tests;

public sealed class SttClientTests
{
    [Fact]
    public void ResolveBaseUrl_UsesHomeserverOrOverride()
    {
        Assert.Equal(
            "https://matrix.example.com/_confluo/stt",
            SttClient.ResolveBaseUrl("https://matrix.example.com/"));
        Assert.Equal(
            "http://192.168.1.10:8092",
            SttClient.ResolveBaseUrl("https://matrix.example.com", "http://192.168.1.10:8092/"));
    }

    [Theory]
    [InlineData("https://stt.thirdparty.com")]
    [InlineData("http://matrix.example.com/_confluo/stt")]
    [InlineData("https://user@matrix.example.com")]
    [InlineData("ftp://192.168.1.10")]
    [InlineData("http://8.8.8.8:8092")]
    [InlineData("https://matrix.example.com.evil.com")]
    [InlineData("https://box.tail1234.ts.net")]
    public void ResolveBaseUrl_RejectsOverridesThatWouldLeakTheToken(string overrideUrl)
    {
        Assert.Equal(string.Empty, SttClient.ResolveBaseUrl("https://matrix.example.com", overrideUrl));
    }

    [Theory]
    [InlineData("https://matrix.example.com:8443/stt")]
    [InlineData("http://10.0.0.5:8092")]
    [InlineData("http://100.100.1.2:8092")]
    [InlineData("http://localhost:8092")]
    [InlineData("http://[fd00::1]:8092")]
    public void ResolveBaseUrl_AcceptsHomeserverHostAndLocalNetwork(string overrideUrl)
    {
        Assert.Equal(overrideUrl, SttClient.ResolveBaseUrl("https://matrix.example.com", overrideUrl));
    }

    [Fact]
    public async Task GetCachedAndTranscribe_RoundTrip()
    {
        var handler = new FakeSttHandler();
        using var http = new HttpClient(handler);
        using var stt = new SttClient(http);

        var miss = await stt.GetCachedAsync("https://hs.test/_confluo/stt", "tok123", "$miss");
        Assert.Null(miss);

        var hit = await stt.GetCachedAsync("https://hs.test/_confluo/stt", "tok123", "$cached");
        Assert.Equal("Ciao dalla cache", hit);

        var text = await stt.TranscribeAsync(
            "https://hs.test/_confluo/stt",
            "tok123",
            Encoding.UTF8.GetBytes("audio-bytes"),
            "voice.ogg",
            "audio/ogg",
            "$ev1");
        Assert.Equal("Trascrizione di prova", text);
        Assert.Equal("Bearer tok123", handler.LastAuth);
    }

    private sealed class FakeSttHandler : HttpMessageHandler
    {
        public string? LastAuth { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            LastAuth = request.Headers.Authorization?.ToString();
            var path = request.RequestUri?.AbsolutePath ?? string.Empty;
            if (request.Method == HttpMethod.Get && path.EndsWith("cached", StringComparison.Ordinal))
            {
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
                {
                    Content = new StringContent("""{"event_id":"$cached","text":"Ciao dalla cache","cached":true}""", Encoding.UTF8, "application/json"),
                });
            }

            if (request.Method == HttpMethod.Post && path.EndsWith("/transcribe", StringComparison.Ordinal))
            {
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
                {
                    Content = new StringContent("""{"event_id":"$ev1","text":"Trascrizione di prova","cached":false}""", Encoding.UTF8, "application/json"),
                });
            }

            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.NotFound));
        }
    }
}
