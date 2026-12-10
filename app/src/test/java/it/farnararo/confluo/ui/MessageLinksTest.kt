package it.farnararo.confluo.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageLinksTest {

    @Test
    fun extractsHttpAndHttpsUrls() {
        val text = "Guarda https://example.com/a?x=1&y=2#top e http://localhost:8080/test"
        val links = extractLinks(text)
        assertEquals(2, links.size)
        assertEquals("https://example.com/a?x=1&y=2#top", links[0].url)
        assertEquals(links[0].display, text.substring(links[0].start, links[0].end))
        assertEquals("http://localhost:8080/test", links[1].url)
        assertEquals(links[1].display, text.substring(links[1].start, links[1].end))
    }

    @Test
    fun trimsTrailingSentencePunctuationAndPreservesBalancedParens() {
        val text = "Vedi (https://en.wikipedia.org/wiki/Kotlin_(programming_language))."
        val links = extractLinks(text)
        assertEquals(1, links.size)
        assertEquals("https://en.wikipedia.org/wiki/Kotlin_(programming_language)", links[0].url)
    }

    @Test
    fun extractsMarkdownParenthesizedLinkWithoutTrailingParen() {
        val text = "Apri [qui](https://example.org/docs)!"
        val links = extractLinks(text)
        assertEquals(1, links.size)
        assertEquals("https://example.org/docs", links[0].url)
    }

    @Test
    fun prefixesWwwLinksWithHttps() {
        val text = "Sito: www.example.it/pagina, ok?"
        val links = extractLinks(text)
        assertEquals(1, links.size)
        assertEquals("www.example.it/pagina", links[0].display)
        assertEquals("https://www.example.it/pagina", links[0].url)
    }

    @Test
    fun extractsMailtoAndIgnoresMatrixIdsAndUnsafeSchemes() {
        val text = "Scrivi a @alice:example.com su #room:example.com oppure mailto:info@example.com o javascript:alert(1)"
        val links = extractLinks(text)
        assertEquals(1, links.size)
        assertEquals("mailto:info@example.com", links[0].url)
    }

    @Test
    fun ignoresIncompleteSchemes() {
        assertTrue(extractLinks("Usa https:// oppure http://. o www.solo").isEmpty())
    }

    @Test
    fun normalizesUppercaseSchemeWithoutTouchingPathCase() {
        val links = extractLinks("HTTPS://Example.COM/CaseSensitive")
        assertEquals(1, links.size)
        assertEquals("https://Example.COM/CaseSensitive", links[0].url)
    }

    @Test
    fun buildsAnnotatedStringWithLinkAnnotations() {
        val text = "Link: https://example.com"
        val annotated = buildLinkifiedAnnotatedString(text, Color.White) {}
        assertEquals(text, annotated.text)
        val annotations = annotated.getLinkAnnotations(0, text.length)
        assertEquals(1, annotations.size)
        assertEquals(6, annotations[0].start)
        assertEquals(text.length, annotations[0].end)
    }
}
