package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.domain.model.AppSettings
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Backward compatibility for the v0.3.6 settings fields: existing settings.json files that
 * lack the new keys must keep the documented defaults, and both values must round-trip.
 */
class AppSettingsDefaultsTest {

    @Test
    fun legacyJsonWithoutNewKeysUsesSafeDefaults() {
        val legacy = ProviderHttpSupport.json.decodeFromString<AppSettings>(
            """{"refreshInterval":"MIN_15","persistentNotificationEnabled":true,"showMonthlyUsage":true}""",
        )

        assertTrue(legacy.autoCheckAppUpdates)
        assertFalse(legacy.wifiOnlyRefresh)
        assertTrue(legacy.showMonthlyUsage)
    }

    @Test
    fun emptyJsonUsesNewFieldDefaults() {
        val decoded = ProviderHttpSupport.json.decodeFromString<AppSettings>("{}")

        assertTrue(decoded.autoCheckAppUpdates)
        assertFalse(decoded.wifiOnlyRefresh)
    }

    @Test
    fun newValuesRoundTrip() {
        val settings = AppSettings(
            autoCheckAppUpdates = false,
            wifiOnlyRefresh = true,
        )

        val json = ProviderHttpSupport.json.encodeToString(settings)
        val roundTripped = ProviderHttpSupport.json.decodeFromString<AppSettings>(json)

        assertFalse(roundTripped.autoCheckAppUpdates)
        assertTrue(roundTripped.wifiOnlyRefresh)
    }

    @Test
    fun newValuesRoundTripWhenDifferentFromDefaults() {
        val json = ProviderHttpSupport.json.encodeToString(
            AppSettings(autoCheckAppUpdates = true, wifiOnlyRefresh = false),
        )
        val roundTripped = ProviderHttpSupport.json.decodeFromString<AppSettings>(json)

        assertTrue(roundTripped.autoCheckAppUpdates)
        assertFalse(roundTripped.wifiOnlyRefresh)
    }
}
