package com.opentokenusage.android.util

internal enum class PersistentNotificationAction { NONE, CANCEL, POST }

/**
 * Deduplicates persistent notification work: cancels at most once per disabled period and
 * skips re-posting identical content.
 */
internal class PersistentNotificationState {
    private var lastSignature: String? = null
    private var cancelled = false

    fun decide(enabled: Boolean, hasRows: Boolean, signature: String?): PersistentNotificationAction {
        if (!enabled || !hasRows || signature == null) {
            lastSignature = null
            if (cancelled) return PersistentNotificationAction.NONE
            cancelled = true
            return PersistentNotificationAction.CANCEL
        }
        cancelled = false
        if (signature == lastSignature) return PersistentNotificationAction.NONE
        lastSignature = signature
        return PersistentNotificationAction.POST
    }
}
