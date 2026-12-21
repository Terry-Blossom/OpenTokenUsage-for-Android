package com.opentokenusage.android.data.network

import android.content.Context
import java.util.Locale

/**
 * Resolves data-layer user-facing strings (provider clients, HTTP support, OAuth, updater,
 * repository) from Android string resources in production, while keeping a deterministic
 * Japanese fallback for JVM unit tests that construct clients without an Android Context.
 */
interface ProviderStrings {
    /**
     * Returns the localized string for [resId]. When [args] is non-empty the template is
     * formatted as an Android format string (`%1$s`, `%2$d`, `%%`, ...).
     */
    fun get(resId: Int, vararg args: Any): String

    /**
     * Locale used for locale-sensitive date/time patterns. The Japanese fallback never reads
     * [Locale.getDefault]; production overrides this with the device resource locale.
     */
    val locale: Locale get() = Locale.JAPAN

    companion object {
        /** Original Japanese wording, used when no Android Context is available (unit tests). */
        val JAPANESE_FALLBACK: ProviderStrings = JapaneseFallbackProviderStrings

        /** Production resolver backed by the application's resources / device locale. */
        fun from(context: Context): ProviderStrings = AndroidProviderStrings(context.applicationContext)
    }
}

private class AndroidProviderStrings(private val context: Context) : ProviderStrings {
    override val locale: Locale
        get() = context.resources.configuration.locales[0]

    override fun get(resId: Int, vararg args: Any): String =
        if (args.isEmpty()) {
            context.getString(resId)
        } else {
            context.getString(resId, *args)
        }
}

internal object JapaneseFallbackProviderStrings : ProviderStrings {
    override fun get(resId: Int, vararg args: Any): String {
        val template = JAPANESE_FALLBACK_TEMPLATES[resId]
            ?: error("No Japanese fallback template registered for string resource id $resId")
        return if (args.isEmpty()) template else String.format(Locale.ROOT, template, *args)
    }
}
