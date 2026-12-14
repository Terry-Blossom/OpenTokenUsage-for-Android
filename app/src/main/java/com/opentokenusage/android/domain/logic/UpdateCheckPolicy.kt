package com.opentokenusage.android.domain.logic

/**
 * Pure decisions for the once-per-day startup "new version available" check and the
 * dismissible overview banner that follows it.
 */
object UpdateCheckPolicy {
    const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L

    /**
     * True when the setting is enabled and the previous check is older than
     * [CHECK_INTERVAL_MS]. A never-checked state (`<= 0`) and a clock rollback
     * (`nowMs` earlier than the stored stamp) both count as due.
     */
    fun shouldAutoCheck(enabled: Boolean, lastCheckedAtMs: Long, nowMs: Long): Boolean =
        enabled && (
            lastCheckedAtMs <= 0L ||
                nowMs - lastCheckedAtMs >= CHECK_INTERVAL_MS ||
                nowMs < lastCheckedAtMs
        )

    /** True when a non-blank version is available and the user has not dismissed that exact version. */
    fun shouldShowBanner(availableVersion: String?, dismissedVersion: String?): Boolean =
        !availableVersion.isNullOrBlank() && availableVersion != dismissedVersion
}
