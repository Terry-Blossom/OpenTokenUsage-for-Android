package com.opentokenusage.android

import android.app.Application
import android.net.Uri
import com.opentokenusage.android.data.auth.AntigravityOAuthClient
import com.opentokenusage.android.data.auth.AntigravityOAuthConfig
import com.opentokenusage.android.data.auth.AntigravityOAuthCoordinator
import com.opentokenusage.android.data.auth.AntigravityOAuthSettingsStore
import com.opentokenusage.android.data.auth.OpenDesignDeviceAuthClient
import com.opentokenusage.android.data.auth.OpenDesignDeviceAuthCoordinator
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderStatusClient
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.clients.ProviderClientRegistry
import com.opentokenusage.android.data.repository.UsageRepository
import com.opentokenusage.android.data.storage.AccountSecretsStore
import com.opentokenusage.android.data.storage.LocalAppStores
import com.opentokenusage.android.data.storage.RateLimitGateStore
import com.opentokenusage.android.data.sync.AndroidCredentialSyncText
import com.opentokenusage.android.data.sync.CredentialSyncCoordinator
import com.opentokenusage.android.data.sync.deleteCredentialSyncDocument
import com.opentokenusage.android.data.sync.readCredentialSyncDocument
import com.opentokenusage.android.data.sync.writeCredentialSyncDocument
import com.opentokenusage.android.data.update.AppUpdater
import com.opentokenusage.android.util.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AppContainer(application: Application) {
    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    val stores by lazy { LocalAppStores(application, ProviderHttpSupport.json) }
    val secretsStore by lazy { AccountSecretsStore(application, ProviderHttpSupport.json) }
    val gateStore by lazy { RateLimitGateStore(application, ProviderHttpSupport.json) }
    val providerStrings: ProviderStrings by lazy { ProviderStrings.from(application) }
    val notificationHelper by lazy { NotificationHelper(application) }
    val appUpdater by lazy { AppUpdater(application, httpClient, strings = providerStrings) }
    val antigravityOAuthSettings by lazy {
        AntigravityOAuthSettingsStore(
            secretsStore = secretsStore,
            defaultClientId = AntigravityOAuthConfig.resolveClientId(),
            defaultClientSecret = AntigravityOAuthConfig.resolveClientSecret(),
        )
    }
    val clientRegistry by lazy {
        ProviderClientRegistry(
            httpClient = httpClient,
            antigravityOAuthClientIdProvider = { antigravityOAuthSettings.current().clientId },
            antigravityOAuthClientSecretProvider = { antigravityOAuthSettings.current().clientSecret },
            claudeResetGrantsCache = stores,
            strings = providerStrings,
        )
    }
    val antigravityOAuthClient by lazy {
        AntigravityOAuthClient(
            http = httpClient,
            clientIdProvider = { antigravityOAuthSettings.current().clientId },
            clientSecretProvider = { antigravityOAuthSettings.current().clientSecret },
            strings = providerStrings,
        )
    }
    val antigravityOAuthCoordinator by lazy {
        AntigravityOAuthCoordinator(application, antigravityOAuthClient, strings = providerStrings)
    }
    val openDesignDeviceAuthClient by lazy {
        OpenDesignDeviceAuthClient(
            http = httpClient,
            strings = providerStrings,
        )
    }
    val openDesignDeviceAuthCoordinator by lazy {
        OpenDesignDeviceAuthCoordinator(
            authClient = openDesignDeviceAuthClient,
            cliVersion = BuildConfig.VERSION_NAME,
            strings = providerStrings,
        )
    }

    val providerStatusClient by lazy { ProviderStatusClient(httpClient) }

    val repository by lazy {
        UsageRepository(
            context = application,
            httpClient = httpClient,
            stores = stores,
            secretsStore = secretsStore,
            antigravityOAuthSettings = antigravityOAuthSettings,
            gateStore = gateStore,
            clientRegistry = clientRegistry,
            notificationHelper = notificationHelper,
            statusClient = providerStatusClient,
            strings = providerStrings,
        )
    }

    private val credentialSyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val credentialSyncCoordinator: CredentialSyncCoordinator<Uri> by lazy {
        CredentialSyncCoordinator(
            scope = credentialSyncScope,
            exportCredentials = { passphrase, includeRotating ->
                repository.exportCredentialSyncFile(passphrase, includeRotating)
            },
            importCredentials = { rawText, passphrase, includeRotating ->
                repository.importCredentialSyncFile(rawText, passphrase, includeRotating)
            },
            writeDocument = { uri, content -> writeCredentialSyncDocument(application, uri, content) },
            readDocument = { uri -> readCredentialSyncDocument(application, uri) },
            deleteDocument = { uri -> deleteCredentialSyncDocument(application, uri) },
            text = AndroidCredentialSyncText(application),
        )
    }
}

class OpenTokenUsageApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notificationHelper.ensureChannels()
    }
}
