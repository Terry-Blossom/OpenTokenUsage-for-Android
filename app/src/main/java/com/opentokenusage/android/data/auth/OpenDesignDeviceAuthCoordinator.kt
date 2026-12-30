package com.opentokenusage.android.data.auth

import android.content.Context
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderErrorKind
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.runCatchingCancellable
import com.opentokenusage.android.domain.model.AccountSecret
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface OpenDesignDeviceAuthUiState {
    data object Idle : OpenDesignDeviceAuthUiState
    data object Starting : OpenDesignDeviceAuthUiState
    data class WaitingForApproval(
        val activationUrl: String,
        val userCode: String,
        val expiresAtMs: Long,
    ) : OpenDesignDeviceAuthUiState

    data class Success(
        val secret: AccountSecret,
        val accountLabelHint: String?,
    ) : OpenDesignDeviceAuthUiState {
        override fun toString(): String =
            "Success(secret=<redacted>, accountLabelHint=$accountLabelHint)"
    }

    data class Error(
        val message: String,
    ) : OpenDesignDeviceAuthUiState
}

/**
 * Coordinates OpenDesign's Device Authorization flow across session creation, browser handoff,
 * bounded polling, cancellation, and secret cleanup.
 */
class OpenDesignDeviceAuthCoordinator(
    private val authClient: OpenDesignDeviceAuthClient,
    private val cliVersion: String = "android",
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val browserOpener: (Context, String) -> Result<Unit> = { context, url ->
        BrowserLauncher.open(context, url, OpenDesignDeviceAuthClient.ALLOWED_ACTIVATION_HOSTS)
    },
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow<OpenDesignDeviceAuthUiState>(OpenDesignDeviceAuthUiState.Idle)
    val state: StateFlow<OpenDesignDeviceAuthUiState> = _state.asStateFlow()

    private var pollJob: Job? = null
    private var currentSession: OpenDesignDeviceAuthorization? = null

    fun startLogin(activityContext: Context) {
        stopActiveSession()
        _state.value = OpenDesignDeviceAuthUiState.Starting

        pollJob = scope.launch {
            val startResult = runCatchingCancellable {
                authClient.startAuthorization(cliVersion = cliVersion)
            }
            if (!isActive) return@launch

            val auth = startResult.getOrElse { err ->
                currentSession = null
                _state.value = OpenDesignDeviceAuthUiState.Error(
                    err.message ?: strings.get(R.string.auth_error_opendesign_start_failed),
                )
                return@launch
            }

            currentSession = auth
            _state.value = OpenDesignDeviceAuthUiState.WaitingForApproval(
                activationUrl = auth.activationUrl,
                userCode = auth.userCode,
                expiresAtMs = auth.expiresAtMs,
            )

            val launchResult = browserOpener(activityContext, auth.activationUrl)
            if (launchResult.isFailure) {
                currentSession = null
                _state.value = OpenDesignDeviceAuthUiState.Error(
                    openBrowserErrorMessage(launchResult.exceptionOrNull()),
                )
                return@launch
            }

            pollUntilDone(auth)
        }
    }

    fun reopenBrowser(activityContext: Context) {
        val session = currentSession ?: return
        browserOpener(activityContext, session.activationUrl).onFailure { err ->
            stopActiveSession()
            _state.value = OpenDesignDeviceAuthUiState.Error(openBrowserErrorMessage(err))
        }
    }

    fun cancel() {
        stopActiveSession()
        _state.value = OpenDesignDeviceAuthUiState.Idle
    }

    fun reset() {
        stopActiveSession()
        _state.value = OpenDesignDeviceAuthUiState.Idle
    }

    private suspend fun pollUntilDone(auth: OpenDesignDeviceAuthorization) {
        val baseDelayMs = auth.pollIntervalSeconds * 1000L
        var nextDelayMs = baseDelayMs
        var consecutiveTransientFailures = 0

        while (currentSession === auth) {
            if (nowMsProvider() >= auth.expiresAtMs) {
                currentSession = null
                _state.value = OpenDesignDeviceAuthUiState.Error(
                    strings.get(R.string.auth_error_opendesign_expired),
                )
                return
            }

            delay(nextDelayMs)
            if (currentSession !== auth) return

            if (nowMsProvider() >= auth.expiresAtMs) {
                currentSession = null
                _state.value = OpenDesignDeviceAuthUiState.Error(
                    strings.get(R.string.auth_error_opendesign_expired),
                )
                return
            }

            nextDelayMs = baseDelayMs
            val pollResult = runCatchingCancellable {
                authClient.pollAuthorization(
                    deviceId = auth.deviceId,
                    deviceSecret = auth.deviceSecret,
                )
            }
            if (currentSession !== auth) return

            pollResult.fold(
                onSuccess = { result ->
                    when (result) {
                        OpenDesignDevicePollResult.Pending -> {
                            consecutiveTransientFailures = 0
                        }
                        is OpenDesignDevicePollResult.RetryLater -> {
                            consecutiveTransientFailures++
                            if (consecutiveTransientFailures >= MAX_CONSECUTIVE_TRANSIENT_FAILURES) {
                                currentSession = null
                                _state.value = OpenDesignDeviceAuthUiState.Error(
                                    strings.get(R.string.auth_error_opendesign_poll_failed),
                                )
                                return
                            }
                            nextDelayMs = result.retryAfterMs.coerceIn(
                                baseDelayMs,
                                OpenDesignDeviceAuthClient.MAX_RETRY_AFTER_MS,
                            )
                        }
                        OpenDesignDevicePollResult.Denied -> {
                            currentSession = null
                            _state.value = OpenDesignDeviceAuthUiState.Error(
                                strings.get(R.string.auth_error_opendesign_denied),
                            )
                            return
                        }
                        OpenDesignDevicePollResult.Expired -> {
                            currentSession = null
                            _state.value = OpenDesignDeviceAuthUiState.Error(
                                strings.get(R.string.auth_error_opendesign_expired),
                            )
                            return
                        }
                        is OpenDesignDevicePollResult.Approved -> {
                            currentSession = null
                            _state.value = OpenDesignDeviceAuthUiState.Success(
                                secret = AccountSecret(apiKey = result.controlKey),
                                accountLabelHint = result.accountLabelHint,
                            )
                            return
                        }
                    }
                },
                onFailure = { err ->
                    if (isTransientPollFailure(err)) {
                        consecutiveTransientFailures++
                        if (consecutiveTransientFailures >= MAX_CONSECUTIVE_TRANSIENT_FAILURES) {
                            currentSession = null
                            _state.value = OpenDesignDeviceAuthUiState.Error(
                                err.message ?: strings.get(R.string.auth_error_opendesign_poll_failed),
                            )
                            return
                        }
                        val multiplier = 1L shl (consecutiveTransientFailures - 1).coerceAtMost(3)
                        nextDelayMs = (baseDelayMs * multiplier)
                            .coerceAtMost(OpenDesignDeviceAuthClient.MAX_RETRY_AFTER_MS)
                    } else {
                        currentSession = null
                        _state.value = OpenDesignDeviceAuthUiState.Error(
                            err.message ?: strings.get(R.string.auth_error_opendesign_poll_failed),
                        )
                        return
                    }
                },
            )
        }
    }

    private fun stopActiveSession() {
        pollJob?.cancel()
        pollJob = null
        currentSession = null
    }

    private fun openBrowserErrorMessage(err: Throwable?): String =
        strings.get(
            R.string.auth_error_open_browser_format,
            err?.message ?: strings.get(R.string.auth_error_no_browser),
        )

    companion object {
        internal const val MAX_CONSECUTIVE_TRANSIENT_FAILURES = 5

        internal fun isTransientPollFailure(err: Throwable): Boolean {
            if (err !is ProviderProbeException) return false
            return err.errorKind == ProviderErrorKind.NETWORK ||
                err.errorKind == ProviderErrorKind.RATE_LIMIT ||
                (err.statusCode != null && err.statusCode in 500..599)
        }
    }
}
