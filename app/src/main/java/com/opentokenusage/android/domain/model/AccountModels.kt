package com.opentokenusage.android.domain.model

import androidx.annotation.StringRes
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
enum class MiniMaxRegion(val label: String, val baseUrl: String, @StringRes val labelResId: Int) {
    GLOBAL(
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_region_global),
        "https://www.minimax.io/v1/token_plan/remains",
        R.string.account_option_region_global,
    ),
    CN(
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_region_cn),
        "https://api.minimaxi.com/v1/token_plan/remains",
        R.string.account_option_region_cn,
    ),
}

@Serializable
enum class CustomBalancePreset(val id: String, val label: String, @StringRes val labelResId: Int) {
    @SerialName("newapi")
    NEW_API(
        "newapi",
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_preset_new_api),
        R.string.account_option_preset_new_api,
    ),

    @SerialName("newapi-token")
    NEW_API_TOKEN(
        "newapi-token",
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_preset_new_api_token),
        R.string.account_option_preset_new_api_token,
    ),

    @SerialName("sub2api")
    SUB2API(
        "sub2api",
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_preset_sub2api),
        R.string.account_option_preset_sub2api,
    ),

    @SerialName("custom")
    CUSTOM(
        "custom",
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_preset_custom),
        R.string.account_option_preset_custom,
    ),
}

@Serializable
enum class CustomBalanceAuthHeader(val id: String, val label: String, @StringRes val labelResId: Int) {
    @SerialName("bearer")
    BEARER(
        "bearer",
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_auth_bearer),
        R.string.account_option_auth_bearer,
    ),

    @SerialName("x-api-key")
    X_API_KEY(
        "x-api-key",
        ProviderStrings.JAPANESE_FALLBACK.get(R.string.account_option_auth_x_api_key),
        R.string.account_option_auth_x_api_key,
    ),
}

@Serializable
data class CustomBalanceConfig(
    val preset: CustomBalancePreset = CustomBalancePreset.NEW_API,
    val userId: String = "",
    val path: String = "",
    val authHeader: CustomBalanceAuthHeader = CustomBalanceAuthHeader.BEARER,
    val remainingPath: String = "",
    val usedPath: String = "",
    val totalPath: String = "",
    val divisor: Double = 1.0,
    val currency: String = "USD",
)

@Serializable
data class ConfiguredAccount(
    val id: String,
    val providerId: String,
    val label: String = "",
    val enabled: Boolean = true,
    val region: MiniMaxRegion = MiniMaxRegion.GLOBAL,
    val customHost: String = "",
    val sortOrder: Int = 0,
    val createdAtMs: Long = 0L,
    val customBalance: CustomBalanceConfig? = null,
) {
    fun effectiveTitle(provider: ProviderId?): String {
        val base = provider?.displayName ?: providerId
        return if (label.isBlank()) base else "$base ($label)"
    }
}

@Serializable
data class AccountSecret(
    val apiKey: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long? = null,
    val accountId: String = "",
    val sessionCookie: String = "",
    val profileArn: String = "",
    val awsRegion: String = "us-east-1",
    // Preserve Devin's saved api_server_url under the former serialized property name.
    @SerialName("syncBearerToken") val apiServerUrl: String = "",
)
