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
            "http://192.0.2.10:8092",
            SttClient.ResolveBaseUrl("https://matrix.example.com", "http://192.0.2.10:8092/"));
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
