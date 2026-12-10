package it.farnararo.confluo.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackUrlTest {
    @Test
    fun buildFeedbackBody_includesDeviceInfoWhenRequested() {
        val body = buildFeedbackBody(
            description = "WhatsApp sync lenta",
            includeDeviceInfo = true,
            appVersion = "1.0.2 (3)",
            androidInfo = "Android 15 (API 35)",
            deviceInfo = "Google Pixel 9a",
        )
        assertTrue(body.contains("WhatsApp sync lenta"))
        assertTrue(body.contains("Confluo 1.0.2 (3)"))
        assertTrue(body.contains("Android 15 (API 35)"))
        assertTrue(body.contains("Google Pixel 9a"))
    }

    @Test
    fun buildFeedbackBody_omitsDeviceInfoWhenUnchecked() {
        val body = buildFeedbackBody(
            description = "Idea per tema chiaro",
            includeDeviceInfo = false,
            appVersion = "1.0.2 (3)",
            androidInfo = "Android 15 (API 35)",
            deviceInfo = "Google Pixel 9a",
        )
        assertTrue(body.contains("Idea per tema chiaro"))
        assertFalse(body.contains("Pixel 9a"))
    }

    @Test
    fun buildGitHubIssueUrl_encodesCategoryTitleAndBody() {
        val url = buildGitHubIssueUrl(
            category = FeedbackCategory.BUG,
            title = "Crash su avvio",
            body = "Dettagli test",
        )
        assertTrue(url.startsWith("https://github.com/baldarn/confluo/issues/new?"))
        assertTrue(url.contains("labels=bug"))
        assertTrue(url.contains("title=%5BBug%5D+Crash+su+avvio"))
        assertTrue(url.contains("body=Dettagli+test"))
    }
}
