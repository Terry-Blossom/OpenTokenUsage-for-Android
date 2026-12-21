package com.opentokenusage.android

import android.content.ContextWrapper
import com.opentokenusage.android.data.auth.AntigravityOAuthSettingsStore
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.storage.AccountSecretsStore
import com.opentokenusage.android.domain.logic.CredentialInputParser
import com.opentokenusage.android.domain.logic.PaceResult
import com.opentokenusage.android.domain.logic.PaceTier
import com.opentokenusage.android.domain.logic.SettingsBackupCodec
import com.opentokenusage.android.domain.logic.UsageDisplayFormatter
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.AppThemeMode
import com.opentokenusage.android.domain.model.CustomBalanceAuthHeader
import com.opentokenusage.android.domain.model.CustomBalancePreset
import com.opentokenusage.android.domain.model.FetchFailureCause
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.MiniMaxRegion
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderServiceStatus
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.domain.model.ResetCreditItem
import com.opentokenusage.android.domain.model.ResetTimerMode
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.domain.model.diagnoseFetchFailure
import com.opentokenusage.android.util.evaluateAlertNotifications
import com.opentokenusage.android.util.isMonthlyStatusLine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.time.ZoneOffset
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Issue #23 PART 2B: domain formatters, enum option labels, provider hints, detected
 * credential notes, backup errors and fetch-failure diagnostics resolve Japanese legacy
 * output by default and English output through [ProviderStrings] backed by resources.
 */
class DomainLocalizationTest {
    private val japaneseRegex = Regex("[\\u3040-\\u30ff\\u4e00-\\u9fff]")

    private class ResourceStrings(
        private val templatesById: Map<Int, String>,
        override val locale: Locale,
    ) : ProviderStrings {
        override fun get(resId: Int, vararg args: Any): String {
            val template = templatesById[resId]
                ?: error("No template registered for string resource id $resId")
            return if (args.isEmpty()) template else String.format(Locale.ROOT, template, *args)
        }
    }

    private fun resolveResource(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("app/$relativePath"))
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath (cwd=${File("").absolutePath})")
    }

    private fun parseStrings(relativePath: String): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resolveResource(relativePath))
        val nodes = doc.documentElement.getElementsByTagName("string")
        return (0 until nodes.length).associate { index ->
            val element = nodes.item(index) as Element
            element.getAttribute("name") to element.textContent
        }
    }

    private fun resourceNamesById(): Map<Int, String> =
        R.string::class.java.declaredFields.associate { field ->
            field.isAccessible = true
            field.getInt(null) to field.name
        }

    private fun resourceStrings(relativePath: String, locale: Locale): ProviderStrings {
        val values = parseStrings(relativePath)
        val names = resourceNamesById()
        return ResourceStrings(
            templatesById = names.mapValues { (_, name) -> values.getValue(name) },
            locale = locale,
        )
    }

    private fun nameOf(id: Int): String = resourceNamesById().getValue(id)

    @Test
    fun englishFormatterResourcesProduceEnglishWording() {
        val english = resourceStrings("src/main/res/values/strings.xml", Locale.ENGLISH)
        val left = AppSettings(displayMode = UsageDisplayMode.LEFT, resetTimerMode = ResetTimerMode.RELATIVE)
        val used = AppSettings(displayMode = UsageDisplayMode.USED)

        assertEquals(
            "75% remaining",
            UsageDisplayFormatter.formatMetricValue(25.0, 100.0, MetricFormat.Percent, left, strings = english),
        )
        assertEquals(
            "25% used",
            UsageDisplayFormatter.formatMetricValue(25.0, 100.0, MetricFormat.Percent, used, strings = english),
        )
        val dollarText = UsageDisplayFormatter.formatMetricValue(
            12.5,
            100.0,
            MetricFormat.Dollars,
            left,
            strings = english,
        )
        assertTrue(dollarText.endsWith(" (remaining)"))
        assertFalse(japaneseRegex.containsMatchIn(dollarText))
        val countText = UsageDisplayFormatter.formatMetricValue(
            12.5,
            100.0,
            MetricFormat.Count(),
            used,
            strings = english,
        )
        assertTrue(countText.endsWith(" (used)"))
        assertFalse(japaneseRegex.containsMatchIn(countText))

        assertEquals("less than 1 min", UsageDisplayFormatter.formatDurationJa(30_000L, english))
        assertEquals("2d3h", UsageDisplayFormatter.formatDurationJa((2L * 24L + 3L) * 3_600_000L, english))
        assertEquals("30m", UsageDisplayFormatter.formatDurationJa(30L * 60_000L, english))

        val nowMs = 1_700_000_000_000L
        assertEquals(
            "Resetting soon",
            UsageDisplayFormatter.formatResetTime(nowMs - 1L, nowMs, ResetTimerMode.RELATIVE, true, ZoneOffset.UTC, english),
        )
        assertEquals(
            "in 2d3h",
            UsageDisplayFormatter.formatResetTime(
                nowMs + (2L * 24L + 3L) * 3_600_000L,
                nowMs,
                ResetTimerMode.RELATIVE,
                true,
                ZoneOffset.UTC,
                english,
            ),
        )
        assertEquals(
            "Resets at 23:13",
            UsageDisplayFormatter.formatResetTime(
                nowMs + 3_600_000L,
                nowMs,
                ResetTimerMode.ABSOLUTE,
                true,
                ZoneOffset.UTC,
                english,
            ),
        )
        assertEquals(
            "23:13",
            UsageDisplayFormatter.formatTimeHm(nowMs + 3_600_000L, true, ZoneOffset.UTC, english),
        )
        val english12h = UsageDisplayFormatter.formatResetTime(
            nowMs + 3_600_000L,
            nowMs,
            ResetTimerMode.ABSOLUTE,
            false,
            ZoneOffset.UTC,
            english,
        )
        assertEquals("Resets at 11:13 PM", english12h)
        assertFalse(english12h!!.contains("午"))

        val ahead = PaceResult(PaceTier.AHEAD, 50.0, 0.5, null, null)
        assertEquals(
            "Comfortable",
            UsageDisplayFormatter.formatPaceDetailJa(ahead, 100.0, MetricFormat.Percent, left, strings = english),
        )
        val onTrack = PaceResult(PaceTier.ON_TRACK, 100.0, 0.5, null, null)
        assertEquals(
            "On track",
            UsageDisplayFormatter.formatPaceDetailJa(onTrack, 100.0, MetricFormat.Percent, left, strings = english),
        )
        val behind = PaceResult(
            tier = PaceTier.BEHIND,
            projectedUsage = 150.0,
            elapsedFraction = 0.5,
            deficit = 10.0,
            etaToLimitMs = 5L * 3_600_000L,
        )
        val paceText = UsageDisplayFormatter.formatPaceDetailJa(
            behind,
            100.0,
            MetricFormat.Percent,
            left,
            strings = english,
        )
        assertTrue(paceText!!.startsWith("Over pace ("))
        assertTrue(paceText.contains("+10% over"))
        assertTrue(paceText.contains("Limit in ~5h"))
        assertFalse(japaneseRegex.containsMatchIn(paceText))

        assertEquals("Fable reset", UsageDisplayFormatter.resetCreditKindLabelJa("fable", english))
        assertEquals("5-hour window reset", UsageDisplayFormatter.resetCreditKindLabelJa("session", english))
        assertEquals("Weekly window reset", UsageDisplayFormatter.resetCreditKindLabelJa("weekly", english))
        assertEquals("Full reset", UsageDisplayFormatter.resetCreditKindLabelJa("full", english))
        assertEquals("Reset", UsageDisplayFormatter.resetCreditKindLabelJa(null, english))
        assertEquals(
            "Resets the 5-hour and Fable windows (only Fable usage is returned to the weekly window)",
            UsageDisplayFormatter.resetCreditKindDescriptionJa("fable", english),
        )
        assertNull(UsageDisplayFormatter.resetCreditKindDescriptionJa("weekly", english))
        assertEquals(
            "Unknown expiry",
            UsageDisplayFormatter.formatResetCreditExpiryJa(null, nowMs, clock24h = true, zoneId = ZoneOffset.UTC, strings = english),
        )
        assertEquals(
            "Expired",
            UsageDisplayFormatter.formatResetCreditExpiryJa(nowMs - 1L, nowMs, clock24h = true, zoneId = ZoneOffset.UTC, strings = english),
        )
        val expiryText = UsageDisplayFormatter.formatResetCreditExpiryJa(
            nowMs + (2L * 24L + 3L) * 3_600_000L,
            nowMs,
            clock24h = true,
            zoneId = ZoneOffset.UTC,
            strings = english,
        )
        assertTrue(expiryText.startsWith("2d3h left ("))
        assertTrue(expiryText.endsWith(")"))
        assertFalse(japaneseRegex.containsMatchIn(expiryText))
    }

    @Test
    fun defaultFormattersKeepLegacyJapaneseOutput() {
        val left = AppSettings(displayMode = UsageDisplayMode.LEFT)
        assertEquals(
            "残り 75%",
            UsageDisplayFormatter.formatMetricValue(25.0, 100.0, MetricFormat.Percent, left),
        )
        assertEquals("1分未満", UsageDisplayFormatter.formatDurationJa(30_000L))
        val nowMs = 1_700_000_000_000L
        assertEquals(
            "2日3時間",
            UsageDisplayFormatter.formatDurationJa((2L * 24L + 3L) * 3_600_000L),
        )
        val expiryText = UsageDisplayFormatter.formatResetCreditExpiryJa(
            nowMs + (2L * 24L + 3L) * 3_600_000L,
            nowMs,
            clock24h = true,
            zoneId = ZoneOffset.UTC,
        )
        assertTrue(expiryText.startsWith("あと2日3時間 ("))
        assertTrue(expiryText.endsWith(" まで)"))
    }

    @Test
    fun enumOptionLabelsResolveJapaneseLegacyAndEnglishResources() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val japanese = parseStrings("src/main/res/values-ja/strings.xml")
        val names = resourceNamesById()

        RefreshIntervalOption.entries.forEach { option ->
            val name = names.getValue(option.labelResId)
            assertEquals("labelJa drifted from values-ja for $name", japanese.getValue(name), option.labelJa)
            assertFalse("English label contains Japanese for $name", japaneseRegex.containsMatchIn(english.getValue(name)))
        }
        UsageDisplayMode.entries.forEach { mode ->
            val name = names.getValue(mode.labelResId)
            assertEquals(japanese.getValue(name), mode.labelJa)
        }
        ResetTimerMode.entries.forEach { mode ->
            val name = names.getValue(mode.labelResId)
            assertEquals(japanese.getValue(name), mode.labelJa)
        }
        AppThemeMode.entries.forEach { theme ->
            val name = names.getValue(theme.labelResId)
            assertEquals(japanese.getValue(name), theme.labelJa)
        }
        MiniMaxRegion.entries.forEach { region ->
            val name = names.getValue(region.labelResId)
            assertEquals(japanese.getValue(name), region.label)
        }
        CustomBalancePreset.entries.forEach { preset ->
            val name = names.getValue(preset.labelResId)
            assertEquals(japanese.getValue(name), preset.label)
            assertFalse(japaneseRegex.containsMatchIn(english.getValue(name)))
        }
        CustomBalanceAuthHeader.entries.forEach { header ->
            val name = names.getValue(header.labelResId)
            assertEquals(japanese.getValue(name), header.label)
        }

        val englishStrings = resourceStrings("src/main/res/values/strings.xml", Locale.ENGLISH)
        assertEquals("New API (API key)", englishStrings.get(CustomBalancePreset.NEW_API_TOKEN.labelResId))
        assertEquals("Custom endpoint", englishStrings.get(CustomBalancePreset.CUSTOM.labelResId))
        assertEquals("Every 15 min", englishStrings.get(RefreshIntervalOption.MIN_15.labelResId))
        assertEquals("Follow system", englishStrings.get(AppThemeMode.SYSTEM.labelResId))
    }

    @Test
    fun providerHintsAndCredentialNotesResolveResources() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val japanese = parseStrings("src/main/res/values-ja/strings.xml")
        val names = resourceNamesById()

        for (provider in ProviderId.entries) {
            if (provider.localFileHint.isBlank()) {
                assertEquals("Unexpected hint res id for ${provider.id}", 0, provider.localFileHintResId)
            } else {
                assertTrue("Missing hint res id for ${provider.id}", provider.localFileHintResId != 0)
                val name = names.getValue(provider.localFileHintResId)
                assertEquals(japanese.getValue(name), provider.localFileHint)
                assertTrue(english.getValue(name).isNotBlank())
            }
        }
        assertFalse(japaneseRegex.containsMatchIn(english.getValue(names.getValue(ProviderId.CUSTOM_BALANCE.localFileHintResId))))
        assertFalse(japaneseRegex.containsMatchIn(english.getValue(names.getValue(ProviderId.OLLAMA.localFileHintResId))))

        val cursorApiKey = CredentialInputParser.parse(ProviderId.CURSOR, "crsr_test_key")
        val cursorResId = cursorApiKey.detectedNoteResId ?: error("Missing detected note res id")
        val cursorName = names.getValue(cursorResId)
        assertEquals(japanese.getValue(cursorName), cursorApiKey.detectedNote)
        assertEquals("Recognized a Cursor API key", english.getValue(cursorName))

        val commandCodeCookie = CredentialInputParser.parse(ProviderId.COMMAND_CODE, "Cookie: __Secure-session=xyz; Path=/")
        val cookieName = names.getValue(commandCodeCookie.detectedNoteResId ?: error("Missing detected note res id"))
        assertEquals(japanese.getValue(cookieName), commandCodeCookie.detectedNote)
        assertFalse(japaneseRegex.containsMatchIn(english.getValue(cookieName)))

        val claudeJson = CredentialInputParser.parse(
            ProviderId.CLAUDE,
            """{"claudeAiOauth":{"accessToken":"a","refreshToken":"r"}}""",
        )
        val claudeName = names.getValue(claudeJson.detectedNoteResId ?: error("Missing detected note res id"))
        assertEquals(japanese.getValue(claudeName), claudeJson.detectedNote)

        // Plain API keys do not show a detected hint.
        val plain = CredentialInputParser.parse(ProviderId.OPENROUTER, "sk-plain")
        assertNull(plain.detectedNote)
        assertNull(plain.detectedNoteResId)
    }

    @Test
    fun fetchFailureDiagnosisExposesLocalizedSummaryAndClassifiesEnglishMessages() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val japanese = parseStrings("src/main/res/values-ja/strings.xml")
        val names = resourceNamesById()
        val outage = ProviderServiceStatus(indicator = "major", description = "API Outage")
        val operational = ProviderServiceStatus(indicator = "none", description = "All Systems Operational")

        val outageDiag = diagnoseFetchFailure("Claude fetch failed (HTTP 503)", outage, false, 503)!!
        assertEquals(FetchFailureCause.SERVICE_OUTAGE, outageDiag.cause)
        assertEquals(R.string.diagnosis_service_outage, outageDiag.summaryResId)
        assertEquals(japanese.getValue(names.getValue(outageDiag.summaryResId)), outageDiag.summaryJa)
        assertEquals("Possible service-side outage", english.getValue(names.getValue(outageDiag.summaryResId)))

        val authDiag = diagnoseFetchFailure("Session expired. Please sign in again.", operational, false, null)!!
        assertEquals(FetchFailureCause.AUTH, authDiag.cause)
        val authName = names.getValue(authDiag.summaryResId)
        assertEquals(japanese.getValue(authName), authDiag.summaryJa)
        assertFalse(japaneseRegex.containsMatchIn(english.getValue(authName)))

        val networkDiag = diagnoseFetchFailure("Cannot connect to the server", null, false, null)!!
        assertEquals(FetchFailureCause.NETWORK, networkDiag.cause)
        assertEquals(japanese.getValue(names.getValue(networkDiag.summaryResId)), networkDiag.summaryJa)
        assertEquals("Network error (check your device connection)", english.getValue(names.getValue(networkDiag.summaryResId)))

        val otherDiag = diagnoseFetchFailure("Failed to parse response (HTTP 500)", operational, false, 500)!!
        assertEquals(FetchFailureCause.LOCAL_OR_OTHER, otherDiag.cause)
        assertEquals(japanese.getValue(names.getValue(otherDiag.summaryResId)), otherDiag.summaryJa)
        assertEquals("Fetch error (check authentication, network, and other settings)", english.getValue(names.getValue(otherDiag.summaryResId)))

        // Legacy Japanese messages keep classifying the same way.
        val authJa = diagnoseFetchFailure("トークンが期限切れです", operational, false, null)!!
        assertEquals(FetchFailureCause.AUTH, authJa.cause)
        val networkJa = diagnoseFetchFailure("通信エラー: Unable to resolve host", null, false, null)!!
        assertEquals(FetchFailureCause.NETWORK, networkJa.cause)
        assertFalse(japaneseRegex.containsMatchIn(english.getValue(names.getValue(otherDiag.summaryResId))))
    }

    @Test
    fun settingsBackupErrorsUseInjectedResolverAndKeepJapaneseFallback() {
        val english = resourceStrings("src/main/res/values/strings.xml", Locale.ENGLISH)

        assertEquals(
            "The settings file is empty.",
            SettingsBackupCodec.importJson("", english).exceptionOrNull()!!.message,
        )
        assertEquals(
            "The JSON format is invalid.",
            SettingsBackupCodec.importJson("not-json", english).exceptionOrNull()!!.message,
        )
        assertEquals(
            "The settings backup version (schemaVersion) is missing.",
            SettingsBackupCodec.importJson("""{"settings":{}}""", english).exceptionOrNull()!!.message,
        )
        assertEquals(
            "Invalid backup version (v0).",
            SettingsBackupCodec.importJson("""{"schemaVersion":0}""", english).exceptionOrNull()!!.message,
        )
        assertEquals(
            "This file was created with a newer version (v99). Update the app before importing.",
            SettingsBackupCodec.importJson("""{"schemaVersion":99}""", english).exceptionOrNull()!!.message,
        )

        // Legacy Japanese messages remain the default for existing JVM callers/tests.
        assertEquals(
            "設定ファイルが空です。",
            SettingsBackupCodec.importJson("").exceptionOrNull()!!.message,
        )
        assertEquals(
            "JSON の形式が正しくありません。",
            SettingsBackupCodec.importJson("not-json").exceptionOrNull()!!.message,
        )
        assertEquals(
            "設定バックアップのバージョン情報 (schemaVersion) が見つかりません。",
            SettingsBackupCodec.importJson("""{"settings":{}}""").exceptionOrNull()!!.message,
        )
        assertEquals(
            "不正なバックアップバージョンです (v0)。",
            SettingsBackupCodec.importJson("""{"schemaVersion":0}""").exceptionOrNull()!!.message,
        )
    }

    @Test
    fun antigravityOAuthClientSettingsMessageIsLocalized() {
        val english = parseStrings("src/main/res/values/strings.xml")
        val japanese = parseStrings("src/main/res/values-ja/strings.xml")
        val name = nameOf(R.string.auth_error_oauth_client_settings_incomplete)
        assertEquals(japanese.getValue(name), ProviderStrings.JAPANESE_FALLBACK.get(R.string.auth_error_oauth_client_settings_incomplete))
        assertEquals("OAuth Client ID と Client Secret を入力してください。", japanese.getValue(name))
        assertEquals("Enter both the OAuth Client ID and Client Secret.", english.getValue(name))
    }

    @Test
    fun antigravityOAuthSettingsStoreRejectsIncompleteSettingsInEnglish() = runTest {
        val english = resourceStrings("src/main/res/values/strings.xml", Locale.ENGLISH)
        val store = AntigravityOAuthSettingsStore(
            AccountSecretsStore(ContextWrapper(null), ProviderHttpSupport.json),
        )

        val englishError = runCatching { store.save("", "", english) }.exceptionOrNull()
        assertTrue(englishError is IllegalArgumentException)
        assertEquals("Enter both the OAuth Client ID and Client Secret.", englishError?.message)

        val japaneseError = runCatching { store.save("", "") }.exceptionOrNull()
        assertEquals("OAuth Client ID と Client Secret を入力してください。", japaneseError?.message)
    }

    @Test
    fun resetExpiryAlertUsesInjectedFormatterStrings() {
        val english = resourceStrings("src/main/res/values/strings.xml", Locale.ENGLISH)
        val nowMs = 1_790_000_000_000L
        val snapshot = ProviderSnapshot(
            accountId = "acc1",
            providerId = "claude",
            displayName = "Claude",
            fetchedAtMs = 1_780_000_000_000L,
            lines = listOf(
                MetricLine.ResetCredit(
                    label = "Reset credits",
                    availableCount = 1,
                    items = listOf(
                        ResetCreditItem(count = 1, expiresAtMs = nowMs + 12L * 3_600_000L, kind = "fable"),
                    ),
                ),
            ),
        )
        val settings = AppSettings(
            notifyThresholdAlerts = false,
            notifyPaceAlerts = false,
            notifyResetAlerts = false,
            notifyResetExpiryAlerts = true,
        )

        val result = evaluateAlertNotifications(
            previous = null,
            current = snapshot,
            settings = settings,
            dedupeMap = emptyMap(),
            texts = japaneseAlertNotificationTexts,
            nowMs = nowMs,
            formatterStrings = english,
        )
        assertEquals(1, result.notifications.size)
        val body = result.notifications.single().body
        assertTrue(body.contains("Fable reset"))
        assertTrue(body.contains("12h"))
    }

    @Test
    fun monthlyStatusDetectionMatchesEnglishAndJapaneseLabels() {
        assertTrue(isMonthlyStatusLine(MetricLine.Progress("Monthly total", 10.0, 100.0)))
        assertTrue(isMonthlyStatusLine(MetricLine.Progress("Monthly plan (30d)", 10.0, 100.0)))
        assertTrue(isMonthlyStatusLine(MetricLine.Progress("月間合計", 10.0, 100.0)))
        assertTrue(isMonthlyStatusLine(MetricLine.Progress("月間プラン (30d)", 10.0, 100.0)))
        assertTrue(isMonthlyStatusLine(MetricLine.Progress("月次クレジット", 10.0, 100.0)))
        assertFalse(isMonthlyStatusLine(MetricLine.Progress("Weekly", 10.0, 100.0)))
        assertFalse(isMonthlyStatusLine(MetricLine.Progress("週間枠 (7d)", 10.0, 100.0)))
        assertFalse(isMonthlyStatusLine(MetricLine.Progress("Session (5h)", 10.0, 100.0)))
    }
}
