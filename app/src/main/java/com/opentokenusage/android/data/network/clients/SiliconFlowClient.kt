package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.MiniMaxRegion
import okhttp3.OkHttpClient

class SiliconFlowClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    private data class Endpoint(
        val baseUrl: String,
        val currencySymbol: String,
        val regionLabel: String,
    )

    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val key = requireApiKey(secret, "SiliconFlow", strings)
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "Accept" to "application/json",
        )
        val endpoint = if (overrides.baseUrls.containsKey("siliconflow")) {
            Endpoint(
                baseUrl = overrides.resolve("siliconflow", "https://api.siliconflow.com"),
                currencySymbol = "$",
                regionLabel = "Global",
            )
        } else {
            when (account.region) {
                MiniMaxRegion.CN -> Endpoint(
                    baseUrl = overrides.resolve("siliconflow-cn", "https://api.siliconflow.cn"),
                    currencySymbol = "¥",
                    regionLabel = "CN",
                )
                MiniMaxRegion.GLOBAL -> Endpoint(
                    baseUrl = overrides.resolve("siliconflow-global", "https://api.siliconflow.com"),
                    currencySymbol = "$",
                    regionLabel = "Global",
                )
            }
        }

        val resp = ProviderHttpSupport.get(http, "${endpoint.baseUrl}/v1/user/info", headers, strings = strings)
        checkHttpErrors(resp.statusCode, "SiliconFlow", resp.firstHeader("Retry-After"), strings)
        val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
            ?: throw ProviderProbeException(strings.get(R.string.client_error_siliconflow_parse))
        val data = root.objOrNull("data") ?: root
        val totalBalance = data.doubleOrNull("totalBalance")
            ?: throw ProviderProbeException(strings.get(R.string.client_error_siliconflow_parse))

        val lines = mutableListOf<MetricLine>(
            MetricLine.Text(
                label = strings.get(R.string.client_label_balance),
                value = formatCurrency(endpoint.currencySymbol, totalBalance),
                scope = "overview",
            ),
        )
        data.doubleOrNull("chargeBalance")?.let { chargeBalance ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_topped_up_balance),
                value = formatCurrency(endpoint.currencySymbol, chargeBalance),
                scope = "detail",
            )
        }
        data.doubleOrNull("balance")?.let { grantedBalance ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_granted_credits),
                value = formatCurrency(endpoint.currencySymbol, grantedBalance),
                scope = "detail",
            )
        }
        data.strOrNull("status")?.let { status ->
            lines += MetricLine.Text(
                label = strings.get(R.string.client_label_status),
                value = status,
                scope = "detail",
            )
        }
        return ProbeResult(plan = endpoint.regionLabel, lines = lines)
    }
}
