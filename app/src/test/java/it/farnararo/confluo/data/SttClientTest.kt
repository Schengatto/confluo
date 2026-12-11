package it.farnararo.confluo.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class SttClientTest {

    @Test
    fun resolveBaseUrl_usesHomeserverOrOverride() {
        assertEquals(
            "https://matrix.example.com/_confluo/stt",
            SttClient.resolveBaseUrl("https://matrix.example.com/"),
        )
        assertEquals(
            "https://stt.internal:8092",
            SttClient.resolveBaseUrl("https://matrix.example.com", "https://stt.internal:8092/"),
        )
    }

    @Test
    fun resolveBaseUrl_rejectsOverridesThatWouldLeakTheAccessToken() {
        val hs = "https://matrix.example.com"
        assertEquals("", SttClient.resolveBaseUrl(hs, "https://stt.thirdparty.com"))
        assertEquals("", SttClient.resolveBaseUrl(hs, "http://matrix.example.com/_confluo/stt"))
        assertEquals("", SttClient.resolveBaseUrl(hs, "https://user@evil.com@matrix.example.com"))
        assertEquals("", SttClient.resolveBaseUrl(hs, "ftp://192.168.1.10"))
        assertEquals("", SttClient.resolveBaseUrl(hs, "http://8.8.8.8:8092"))
        assertEquals("", SttClient.resolveBaseUrl(hs, "https://matrix.example.com.evil.com"))
        assertEquals("", SttClient.resolveBaseUrl(hs, "https://box.tail1234.ts.net"))
    }

    @Test
    fun resolveBaseUrl_acceptsHomeserverHostAndLocalNetwork() {
        val hs = "https://matrix.example.com"
        assertEquals("https://matrix.example.com:8443/stt", SttClient.resolveBaseUrl(hs, "https://matrix.example.com:8443/stt/"))
        assertEquals("http://192.168.1.10:8092", SttClient.resolveBaseUrl(hs, "http://192.168.1.10:8092"))
        assertEquals("http://10.0.0.5:8092", SttClient.resolveBaseUrl(hs, "http://10.0.0.5:8092"))
        assertEquals("http://100.100.1.2:8092", SttClient.resolveBaseUrl(hs, "http://100.100.1.2:8092"))
        assertEquals("http://localhost:8092", SttClient.resolveBaseUrl(hs, "http://localhost:8092"))
        assertEquals("http://[fd00::1]:8092", SttClient.resolveBaseUrl(hs, "http://[fd00::1]:8092"))
    }

    @Test
    fun buildMultipartBody_includesEventIdAndBytes() {
        val body = SttClient.buildMultipartBody(
            boundary = "TESTB",
            audioBytes = "hello-audio".toByteArray(),
            filename = "voice.ogg",
            mimeType = "audio/ogg",
            eventId = "\$ev1",
        ).toString(Charsets.UTF_8)

        assertTrue(body.contains("name=\"event_id\""))
        assertTrue(body.contains("\$ev1"))
        assertTrue(body.contains("filename=\"voice.ogg\""))
        assertTrue(body.contains("Content-Type: audio/ogg"))
        assertTrue(body.contains("hello-audio"))
    }

    @Test
    fun getCached_and_transcribe_roundTrip() {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        var running = true
        val worker = thread(isDaemon = true) {
            while (running) {
                val sock = try {
                    server.accept()
                } catch (_: Exception) {
                    break
                }
                sock.use { s ->
                    val input = BufferedInputStream(s.getInputStream())
                    val headerBuf = StringBuilder()
                    var prev = -1
                    var crlfCount = 0
                    while (true) {
                        val b = input.read()
                        if (b == -1) break
                        headerBuf.append(b.toChar())
                        if (prev == '\r'.code && b == '\n'.code) {
                            crlfCount++
                            if (headerBuf.endsWith("\r\n\r\n")) break
                        }
                        prev = b
                    }
                    val headers = headerBuf.toString()
                    val firstLine = headers.lineSequence().firstOrNull().orEmpty()
                    val contentLength = headers.lineSequence()
                        .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                    if (contentLength > 0) {
                        val bodyBytes = ByteArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = input.read(bodyBytes, read, contentLength - read)
                            if (n <= 0) break
                            read += n
                        }
                    }

                    val (status, json) = when {
                        firstLine.startsWith("GET /transcriptions/") && firstLine.contains("cached") ->
                            "200 OK" to """{"event_id":"${'$'}cached","text":"Ciao dalla cache","cached":true}"""
                        firstLine.startsWith("GET /transcriptions/") ->
                            "404 Not Found" to """{"error":"not found"}"""
                        firstLine.startsWith("POST /transcribe") ->
                            "200 OK" to """{"event_id":"${'$'}ev1","text":"Trascrizione di prova","cached":false}"""
                        else ->
                            "404 Not Found" to "{}"
                    }
                    val respBytes = json.toByteArray(Charsets.UTF_8)
                    val resp = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${respBytes.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    s.getOutputStream().write(respBytes)
                    s.getOutputStream().flush()
                }
            }
        }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            runBlocking {
                assertNull(SttClient.getCached(base, "tok123", "\$miss"))
                assertEquals("Ciao dalla cache", SttClient.getCached(base, "tok123", "\$cached"))

                val res = SttClient.transcribe(
                    baseUrl = base,
                    accessToken = "tok123",
                    audioBytes = "fake-audio-bytes".toByteArray(),
                    filename = "note.ogg",
                    mimeType = "audio/ogg",
                    eventId = "\$ev1",
                )
                assertTrue(res.isSuccess)
                assertEquals("Trascrizione di prova", res.getOrNull())
            }
        } finally {
            running = false
            server.close()
            worker.join(1000)
        }
    }
}
