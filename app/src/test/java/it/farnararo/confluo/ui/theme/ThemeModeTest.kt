package it.farnararo.confluo.ui.theme

import it.farnararo.confluo.data.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeModeTest {

    @Test
    fun systemThemeFollowsSystemSetting() {
        assertTrue(resolveDarkTheme(ThemeMode.SYSTEM, systemIsDark = true))
        assertFalse(resolveDarkTheme(ThemeMode.SYSTEM, systemIsDark = false))
    }

    @Test
    fun explicitLightAndDarkOverrideSystemSetting() {
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemIsDark = true))
        assertFalse(resolveDarkTheme(ThemeMode.LIGHT, systemIsDark = false))
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemIsDark = false))
        assertTrue(resolveDarkTheme(ThemeMode.DARK, systemIsDark = true))
    }

    @Test
    fun defaultEnumOrderHasSystemFirst() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.entries.first())
        assertEquals(listOf("Sistema", "Chiaro", "Scuro"), ThemeMode.entries.map { it.label })
    }
}
