package com.opentokenusage.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Issue #23: guards the English default resources and Japanese translations against
 * regressions (missing keys, Japanese leaking into the default file, mismatched placeholders).
 */
class LocalizationResourcesTest {
    private val japaneseRegex = Regex("[\\u3040-\\u30ff\\u4e00-\\u9fff]")
    private val formatTokenRegex = Regex("""%(?:\d+\$)?[sd%]""")

    private fun resolve(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath (cwd=${File("").absolutePath})")
    }

    private fun parseStrings(relativePath: String): Map<String, Element> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resolve(relativePath))
        val nodes = doc.documentElement.getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("name") to element
        }
    }

    @Test
    fun englishAndJapaneseStringFilesHaveParityOnEveryKey() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val japanese = parseStrings("src/main/res/values-ja/strings.xml")

        assertEquals(emptySet<String>(), english.keys - japanese.keys)
        assertEquals(emptySet<String>(), japanese.keys - english.keys)
        assertTrue("Expected a substantial string set, got ${english.size}", english.size > 100)
    }

    @Test
    fun defaultStringsAreEnglishAndContainNoJapanese() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val offenders = english.filterValues { element ->
            japaneseRegex.containsMatchIn(element.textContent)
        }.keys
        assertEquals("Default strings must not contain Japanese text", emptySet<String>(), offenders)

        val providerIcon = english.getValue("usage_provider_icon")
        assertEquals("Provider", providerIcon.textContent)
        assertFalse(providerIcon.getAttribute("translatable") == "false")

        val japanese = parseStrings("src/main/res/values-ja/strings.xml")
        assertEquals("プロバイダー", japanese.getValue("usage_provider_icon").textContent)
    }

    @Test
    fun japaneseValuesKeepLegacyWordingAndAllValuesAreNonBlank() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val japanese = parseStrings("src/main/res/values-ja/strings.xml")
        for ((name, element) in english) {
            assertTrue("English string $name is blank", element.textContent.isNotBlank())
        }
        for ((name, element) in japanese) {
            assertTrue("Japanese string $name is blank", element.textContent.isNotBlank())
        }
        assertEquals("AI使用率", japanese.getValue("qs_tile_label").textContent)
        assertEquals("今すぐ更新", japanese.getValue("notification_action_refresh_now").textContent)
        assertEquals("設定", japanese.getValue("settings_title").textContent)
    }

    @Test
    fun formatPlaceholdersMatchBetweenEnglishAndJapanese() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val japanese = parseStrings("src/main/res/values-ja/strings.xml")
        for ((name, enElement) in english) {
            val jaElement = japanese.getValue(name)
            val enTokens = formatTokenRegex.findAll(enElement.textContent).map { it.value }.toList()
            val jaTokens = formatTokenRegex.findAll(jaElement.textContent).map { it.value }.toList()
            assertEquals("Format placeholders differ for $name", enTokens, jaTokens)
        }
    }
}
