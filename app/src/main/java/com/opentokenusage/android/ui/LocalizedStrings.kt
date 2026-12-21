package com.opentokenusage.android.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.opentokenusage.android.data.network.ProviderStrings

/**
 * Context-backed [ProviderStrings] for Compose screens/components so domain formatters
 * follow the device language instead of the legacy Japanese fallback.
 */
@Composable
fun rememberProviderStrings(): ProviderStrings {
    val context = LocalContext.current
    return remember(context) { ProviderStrings.from(context) }
}
