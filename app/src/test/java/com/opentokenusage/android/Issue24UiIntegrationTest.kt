package com.opentokenusage.android

import androidx.compose.ui.graphics.toArgb
import com.opentokenusage.android.domain.logic.PaceTier
import com.opentokenusage.android.domain.model.AppThemeMode
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.ui.theme.LightOtuColors
import com.opentokenusage.android.ui.theme.OledDarkOtuColors
import com.opentokenusage.android.ui.theme.isDarkTheme
import com.opentokenusage.android.widget.WidgetPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Issue #24: UI/UX resource, theme, widget and README guards. */
class Issue24UiIntegrationTest {
    private fun resolve(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
            File("../$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath (cwd=${File("").absolutePath})")
    }

    private fun parseXml(relativePath: String): Element {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(resolve(relativePath))
        return doc.documentElement
    }

    private fun styleItems(relativePath: String, styleName: String): Map<String, String> {
        val root = parseXml(relativePath)
        val styles = root.getElementsByTagName("style")
        for (index in 0 until styles.length) {
            val style = styles.item(index) as Element
            if (style.getAttribute("name") == styleName) {
                val items = style.getElementsByTagName("item")
                return (0 until items.length).associate { itemIndex ->
                    val item = items.item(itemIndex) as Element
                    item.getAttribute("name") to item.textContent.trim()
                }
            }
        }
        error("Style $styleName not found in $relativePath")
    }

    @Test
    fun themeModeResolvesDarkStateForForcedAndSystemThemes() {
        assertTrue(AppThemeMode.OLED_DARK.isDarkTheme(systemInDark = false))
        assertTrue(AppThemeMode.OLED_DARK.isDarkTheme(systemInDark = true))
        assertFalse(AppThemeMode.LIGHT.isDarkTheme(systemInDark = true))
        assertFalse(AppThemeMode.LIGHT.isDarkTheme(systemInDark = false))
        assertTrue(AppThemeMode.SYSTEM.isDarkTheme(systemInDark = true))
        assertFalse(AppThemeMode.SYSTEM.isDarkTheme(systemInDark = false))
    }

    @Test
    fun widgetPaletteUsesSharedThemeTokens() {
        assertEquals(LightOtuColors.background.toArgb(), WidgetPalette.backgroundArgb(AppThemeMode.LIGHT, false))
        assertEquals(OledDarkOtuColors.background.toArgb(), WidgetPalette.backgroundArgb(AppThemeMode.OLED_DARK, true))
        assertEquals(
            OledDarkOtuColors.background.toArgb(),
            WidgetPalette.backgroundArgb(AppThemeMode.SYSTEM, true),
        )
        assertEquals(
            LightOtuColors.background.toArgb(),
            WidgetPalette.backgroundArgb(AppThemeMode.SYSTEM, false),
        )
        assertEquals(OledDarkOtuColors.textPrimary.toArgb(), WidgetPalette.baseTextColor(true))
        assertEquals(LightOtuColors.textPrimary.toArgb(), WidgetPalette.baseTextColor(false))
        assertEquals(OledDarkOtuColors.track.toArgb(), WidgetPalette.trackColor(true))
        assertEquals(LightOtuColors.track.toArgb(), WidgetPalette.trackColor(false))
        assertEquals(OledDarkOtuColors.paceRed, WidgetPalette.paceColor(PaceTier.BEHIND, true))
        assertEquals(LightOtuColors.paceGreen, WidgetPalette.paceColor(PaceTier.AHEAD, false))
        assertEquals(OledDarkOtuColors.textMuted, WidgetPalette.paceColor(null, true))
        assertEquals(LightOtuColors.textMuted, WidgetPalette.paceColor(null, false))
    }

    @Test
    fun lightAndNightLaunchThemesSetMatchingWindowBackgrounds() {
        val lightItems = styleItems("src/main/res/values/themes.xml", "Theme.OpenTokenUsage")
        val nightItems = styleItems("src/main/res/values-night/themes.xml", "Theme.OpenTokenUsage")
        assertEquals("#FFF3F3F3", lightItems["android:windowBackground"])
        assertEquals("#FF000000", nightItems["android:windowBackground"])
        assertEquals("true", lightItems["android:windowLightStatusBar"])
        assertEquals("false", nightItems["android:windowLightStatusBar"])
    }

    @Test
    fun mainActivityTracksThemeForSystemBarsAndInitializesRepositoryOnce() {
        val source = resolve("src/main/java/com/opentokenusage/android/MainActivity.kt").readText()
        assertFalse("Root systemBarsPadding must stay removed", source.contains(".systemBarsPadding()"))
        assertTrue(source.contains("isAppearanceLightStatusBars"))
        assertTrue(source.contains("isAppearanceLightNavigationBars"))
        assertTrue(source.contains("isDarkTheme("))
        assertEquals(1, Regex("""repo\.initialize\(\)""").findAll(source).count())
    }

    @Test
    fun screensApplyImePaddingForKeyboardAwareLayout() {
        val addProvider = resolve("src/main/java/com/opentokenusage/android/ui/screens/AddProviderScreen.kt").readText()
        val settings = resolve("src/main/java/com/opentokenusage/android/ui/screens/SettingsScreen.kt").readText()
        val overview = resolve("src/main/java/com/opentokenusage/android/ui/screens/OverviewScreen.kt").readText()
        val detail = resolve("src/main/java/com/opentokenusage/android/ui/screens/ProviderDetailScreen.kt").readText()
        assertTrue(addProvider.contains(".imePadding()"))
        assertTrue(settings.contains(".imePadding()"))
        assertTrue(overview.contains("snackbarHost"))
        assertTrue(detail.contains("snackbarHost"))
        assertTrue(settings.contains("snackbarHost"))
    }

    @Test
    fun statusStripWidgetInfoAllowsHorizontalResizeToFourByOne() {
        val root = parseXml("src/main/res/xml/widget_status_strip_info.xml")
        assertEquals("appwidget-provider", root.tagName)
        assertEquals("horizontal", root.getAttribute("android:resizeMode"))
        assertEquals("3", root.getAttribute("android:targetCellWidth"))
        assertEquals("1", root.getAttribute("android:targetCellHeight"))
        assertEquals("180dp", root.getAttribute("android:minResizeWidth"))
        assertEquals("40dp", root.getAttribute("android:minResizeHeight"))
    }

    @Test
    fun readmesListEveryProviderIdIncludingVoiceAiProviders() {
        val expectedNames = ProviderId.entries.map { it.displayName }
        assertEquals(36, expectedNames.size)
        assertTrue(expectedNames.contains("OpenDesign"))
        assertTrue(expectedNames.contains("OpenKodo"))
        assertTrue(expectedNames.contains("Command Code"))
        assertTrue(expectedNames.contains("Cerebras"))
        assertTrue(expectedNames.contains("Soniox"))
        assertTrue(expectedNames.contains("ElevenLabs"))
        assertTrue(expectedNames.contains("Deepgram"))
        assertTrue(expectedNames.contains("Speechmatics"))
        assertTrue(expectedNames.contains("Groq"))
        assertTrue(expectedNames.contains("SambaNova"))
        assertTrue(expectedNames.contains("SiliconFlow"))
        assertTrue(expectedNames.contains("OpenAI API"))
        assertTrue(expectedNames.contains("Anthropic API"))

        for ((path, heading) in listOf(
            "README.md" to "## Supported Providers",
            "README.ja.md" to "## 対応プロバイダー",
        )) {
            val text = resolve(path).readText()
            assertTrue("$path is missing $heading", text.contains(heading))
            val section = text.substringAfter(heading).substringBefore("\n## ")
            val rows = section.lines()
                .map { it.trim() }
                .filter { it.startsWith("|") }
                .drop(2) // header + separator
                .filter { it.isNotEmpty() }
            assertEquals("$path should list 36 providers", 36, rows.size)
            val table = rows.joinToString("\n")
            for (name in expectedNames) {
                assertTrue("$path is missing provider '$name'", table.contains("| $name |"))
            }
            assertTrue("$path is missing OpenKodo", table.contains("| OpenKodo |"))
            assertTrue("$path is missing Command Code", table.contains("| Command Code |"))
            assertTrue("$path is missing Cerebras", table.contains("| Cerebras |"))
            assertTrue("$path is missing Soniox", table.contains("| Soniox |"))
            assertTrue("$path is missing ElevenLabs", table.contains("| ElevenLabs |"))
            assertTrue("$path is missing Deepgram", table.contains("| Deepgram |"))
            assertTrue("$path is missing Speechmatics", table.contains("| Speechmatics |"))
            assertTrue("$path is missing Groq", table.contains("| Groq |"))
            assertTrue("$path is missing SambaNova", table.contains("| SambaNova |"))
            assertTrue("$path is missing SiliconFlow", table.contains("| SiliconFlow |"))
            assertTrue("$path is missing OpenAI API", table.contains("| OpenAI API |"))
            assertTrue("$path is missing Anthropic API", table.contains("| Anthropic API |"))
            assertTrue("$path is missing OpenDesign", table.contains("| OpenDesign |"))
        }
    }
}
