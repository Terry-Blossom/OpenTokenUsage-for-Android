package com.opentokenusage.android.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * Thin wrapper over [ConnectivityManager] used to honour the Wi-Fi-only refresh option.
 * Any lookup failure, missing capabilities, or an offline device reports "metered" so
 * automatic refreshes stay skipped rather than burning mobile data.
 */
object NetworkStatus {
    fun isUnmetered(context: Context): Boolean = runCatching {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val activeNetwork = cm.activeNetwork ?: return@runCatching false
        val capabilities = cm.getNetworkCapabilities(activeNetwork)
        if (capabilities != null) {
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } else {
            !cm.isActiveNetworkMetered
        }
    }.getOrDefault(false)
}
