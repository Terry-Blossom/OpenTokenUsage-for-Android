package com.opentokenusage.android.data.network.clients

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderProbeException
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.arrOrNull
import com.opentokenusage.android.data.network.boolOrNull
import com.opentokenusage.android.data.network.doubleOrNull
import com.opentokenusage.android.data.network.objOrNull
import com.opentokenusage.android.data.network.strOrNull
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MetricLine
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset

internal const val MAX_COST_REPORT_PAGES = 5

private fun utcMonthStart(nowMs: Long) =
    Instant.ofEpochMilli(nowMs)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .withDayOfMonth(1)
        .atStartOfDay(ZoneOffset.UTC)

class OpenAiApiClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val key = requireApiKey(secret, "OpenAI API", strings)
        val base = overrides.resolve("openai-api", "https://api.openai.com")
        val headers = mapOf(
            "Authorization" to "Bearer $key",
            "Accept" to "application/json",
        )
        val startTimeSec = utcMonthStart(nowMs).toEpochSecond()

        var totalUsd = 0.0
        var nextPage: String? = null
        repeat(MAX_COST_REPORT_PAGES) {
            val pageQuery = nextPage?.let {
                "&page=${URLEncoder.encode(it, StandardCharsets.UTF_8.name())}"
            }.orEmpty()
            val url = "$base/v1/organization/costs?start_time=$startTimeSec&limit=31$pageQuery"
            val resp = ProviderHttpSupport.get(http, url, headers, strings = strings)
            checkHttpErrors(resp.statusCode, "OpenAI API", resp.firstHeader("Retry-After"), strings)
            val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_openai_api_parse))
            val buckets = root.arrOrNull("data")
                ?: throw ProviderProbeException(strings.get(R.string.client_error_openai_api_parse))

            for (bucket in buckets) {
                val results = (bucket as? JsonObject)?.arrOrNull("results") ?: continue
                for (result in results) {
                    val value = (result as? JsonObject)?.objOrNull("amount")?.doubleOrNull("value") ?: continue
                    totalUsd += value
                }
            }

            val hasMore = root.boolOrNull("has_more") == true
            val cursor = root.strOrNull("next_page")
            if (!hasMore || cursor == null) {
                return ProbeResult(
                    plan = "API",
                    lines = listOf(
                        MetricLine.Text(
                            label = strings.get(R.string.client_label_usage_this_month),
                            value = formatCurrency("$", totalUsd),
                        ),
                    ),
                )
            }
            nextPage = cursor
        }

        return ProbeResult(
            plan = "API",
            lines = listOf(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_usage_this_month),
                    value = formatCurrency("$", totalUsd),
                ),
                MetricLine.Text(
                    label = strings.get(R.string.client_label_note),
                    value = strings.get(R.string.client_value_partial_cost_limit_format, MAX_COST_REPORT_PAGES),
                    scope = "detail",
                ),
            ),
        )
    }
}

class AnthropicApiClient(
    private val http: OkHttpClient,
    private val overrides: ProviderEndpointOverrides,
    private val strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) : ProviderClient {
    override suspend fun probe(
        account: ConfiguredAccount,
        secret: AccountSecret,
        nowMs: Long,
    ): ProbeResult {
        val key = requireApiKey(secret, "Anthropic API", strings)
        val base = overrides.resolve("anthropic-api", "https://api.anthropic.com")
        val headers = mapOf(
            "x-api-key" to key,
            "anthropic-version" to "2023-06-01",
            "Accept" to "application/json",
        )
        val startingAt = utcMonthStart(nowMs).toInstant().toString()

        var totalCents = 0.0
        var nextPage: String? = null
        repeat(MAX_COST_REPORT_PAGES) {
            val pageQuery = nextPage?.let {
                "&page=${URLEncoder.encode(it, StandardCharsets.UTF_8.name())}"
            }.orEmpty()
            val url = "$base/v1/organizations/cost_report?starting_at=$startingAt&limit=31$pageQuery"
            val resp = ProviderHttpSupport.get(http, url, headers, strings = strings)
            checkHttpErrors(resp.statusCode, "Anthropic API", resp.firstHeader("Retry-After"), strings)
            val root = ProviderHttpSupport.tryParseObject(resp.bodyText)
                ?: throw ProviderProbeException(strings.get(R.string.client_error_anthropic_api_parse))
            val buckets = root.arrOrNull("data")
                ?: throw ProviderProbeException(strings.get(R.string.client_error_anthropic_api_parse))

            for (bucket in buckets) {
                val results = (bucket as? JsonObject)?.arrOrNull("results") ?: continue
                for (result in results) {
                    val amountCents = (result as? JsonObject)?.doubleOrNull("amount") ?: continue
                    totalCents += amountCents
                }
            }

            val hasMore = root.boolOrNull("has_more") == true
            val cursor = root.strOrNull("next_page")
            if (!hasMore || cursor == null) {
                return ProbeResult(
                    plan = "API",
                    lines = listOf(
                        MetricLine.Text(
                            label = strings.get(R.string.client_label_usage_this_month),
                            value = formatCurrency("$", totalCents / 100.0),
                        ),
                    ),
                )
            }
            nextPage = cursor
        }

        return ProbeResult(
            plan = "API",
            lines = listOf(
                MetricLine.Text(
                    label = strings.get(R.string.client_label_usage_this_month),
                    value = formatCurrency("$", totalCents / 100.0),
                ),
                MetricLine.Text(
                    label = strings.get(R.string.client_label_note),
                    value = strings.get(R.string.client_value_partial_cost_limit_format, MAX_COST_REPORT_PAGES),
                    scope = "detail",
                ),
            ),
        )
    }
}
