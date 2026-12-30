package com.opentokenusage.android.data.auth

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import java.net.URI
import java.util.Locale

/**
 * Shared helper for opening external authentication URLs in the user's default browser
 * (with Custom Tabs hint, without requiring the androidx.browser dependency).
 */
object BrowserLauncher {
    /**
     * Strictly validates that [rawUrl] is an `https://` URL with no userinfo, no non-default port
     * (only omitted or 443), and a valid host matching [allowedHosts] when provided.
     */
    fun isAllowedHttpsUrl(
        rawUrl: String,
        allowedHosts: Set<String>? = null,
    ): Boolean {
        if (rawUrl.isBlank() || rawUrl != rawUrl.trim()) return false
        if (rawUrl.any { it.isWhitespace() || it.isISOControl() }) return false
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.rawUserInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return false
        if (allowedHosts != null) {
            val normalizedAllowed = allowedHosts.map { it.lowercase(Locale.ROOT) }.toSet()
            if (host !in normalizedAllowed) return false
        }
        return true
    }

    /**
     * Opens [url] in the system browser after verifying it passes [isAllowedHttpsUrl].
     */
    fun open(
        context: Context,
        url: String,
        allowedHosts: Set<String>? = null,
    ): Result<Unit> {
        if (!isAllowedHttpsUrl(url, allowedHosts)) {
            return Result.failure(IllegalArgumentException("Disallowed browser URL"))
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            // Hint Custom Tabs support when available without requiring androidx.browser dependency.
            putExtra("android.support.customtabs.extra.SESSION", null as Bundle?)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching { context.startActivity(intent) }
    }
}
