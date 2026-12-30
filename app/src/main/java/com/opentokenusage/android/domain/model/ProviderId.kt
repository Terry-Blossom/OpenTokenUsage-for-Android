package com.opentokenusage.android.domain.model

import androidx.annotation.StringRes
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings

/** How the user supplies credentials for a provider on Android. */
enum class ProviderAuthMode {
    API_KEY,
    OAUTH_OR_JSON,
    SESSION_OR_OAUTH,
    NONE,
}

/** Partitioned provider catalog separating standard, voice AI, and custom balance entries. */
data class ProviderCatalogPartition(
    val standard: List<ProviderId>,
    val voiceAi: List<ProviderId>,
    val custom: List<ProviderId>,
)

/** Supported AI service providers with direct Android API or OAuth access. */
enum class ProviderId(
    val id: String,
    val displayName: String,
    val brandColorRgb: Long,
    val authMode: ProviderAuthMode,
    val keyHelpUrl: String,
    val localFileHint: String = "",
    @StringRes val localFileHintResId: Int = 0,
    val supportsRegion: Boolean = false,
    val supportsCustomHost: Boolean = false,
    val statusPageUrl: String? = null,
    val isVoiceAi: Boolean = false,
) {
    CLAUDE(
        id = "claude",
        displayName = "Claude",
        brandColorRgb = 0xFFDE7356,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://claude.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_claude),
        localFileHintResId = R.string.provider_hint_claude,
        statusPageUrl = "https://status.claude.com",
    ),
    CODEX(
        id = "codex",
        displayName = "Codex",
        brandColorRgb = 0xFF10A37F,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://chatgpt.com/codex",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_codex),
        localFileHintResId = R.string.provider_hint_codex,
        statusPageUrl = "https://status.openai.com",
    ),
    CURSOR(
        id = "cursor",
        displayName = "Cursor",
        brandColorRgb = 0xFF2563EB,
        authMode = ProviderAuthMode.SESSION_OR_OAUTH,
        keyHelpUrl = "https://cursor.com/settings",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_cursor),
        localFileHintResId = R.string.provider_hint_cursor,
        statusPageUrl = "https://status.cursor.com",
    ),
    COPILOT(
        id = "copilot",
        displayName = "GitHub Copilot",
        brandColorRgb = 0xFFA855F7,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://github.com/settings/tokens",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_copilot),
        localFileHintResId = R.string.provider_hint_copilot,
        supportsCustomHost = true,
        statusPageUrl = "https://www.githubstatus.com",
    ),
    ANTIGRAVITY(
        id = "antigravity",
        displayName = "Antigravity",
        brandColorRgb = 0xFF4285F4,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_antigravity),
        localFileHintResId = R.string.provider_hint_antigravity,
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        brandColorRgb = 0xFF6467F2,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://openrouter.ai/settings/keys",
    ),
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        brandColorRgb = 0xFF4D6BFE,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://platform.deepseek.com/api_keys",
        statusPageUrl = "https://status.deepseek.com",
    ),
    ZAI(
        id = "zai",
        displayName = "Z.ai",
        brandColorRgb = 0xFF4B5563,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://z.ai/manage-apikey/apikey-list",
    ),
    MINIMAX(
        id = "minimax",
        displayName = "MiniMax",
        brandColorRgb = 0xFFF5433C,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://platform.minimax.io/user-center/basic-information/interface-key",
        supportsRegion = true,
    ),
    SYNTHETIC(
        id = "synthetic",
        displayName = "Synthetic",
        brandColorRgb = 0xFF14B8A6,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://synthetic.new/settings",
    ),
    OPENCODE_GO(
        id = "opencode-go",
        displayName = "OpenCode",
        brandColorRgb = 0xFF38BDF8,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://opencode.ai/console",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_opencode_go),
        localFileHintResId = R.string.provider_hint_opencode_go,
    ),
    OPENKODO(
        id = "openkodo",
        displayName = "OpenKodo",
        brandColorRgb = 0xFF6366F1,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://openkodo.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_openkodo),
        localFileHintResId = R.string.provider_hint_openkodo,
        supportsCustomHost = true,
    ),
    AMP(
        id = "amp",
        displayName = "Amp",
        brandColorRgb = 0xFFF34E3F,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://ampcode.com/settings",
    ),
    KIMI(
        id = "kimi",
        displayName = "Kimi Code",
        brandColorRgb = 0xFF3B82F6,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://www.kimi.com/code",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_kimi),
        localFileHintResId = R.string.provider_hint_kimi,
    ),
    KIMI_API(
        id = "kimi-api",
        displayName = "Kimi API",
        brandColorRgb = 0xFF3B82F6,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://platform.moonshot.ai/console/api-keys",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_kimi_api),
        localFileHintResId = R.string.provider_hint_kimi_api,
    ),
    KILO(
        id = "kilo",
        displayName = "Kilo",
        brandColorRgb = 0xFFF59E0B,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://app.kilo.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_kilo),
        localFileHintResId = R.string.provider_hint_kilo,
    ),
    CODEBUFF(
        id = "codebuff",
        displayName = "Codebuff",
        brandColorRgb = 0xFF10B981,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://www.codebuff.com",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_codebuff),
        localFileHintResId = R.string.provider_hint_codebuff,
    ),
    GROK(
        id = "grok",
        displayName = "Grok",
        brandColorRgb = 0xFF6B7280,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://accounts.x.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_grok),
        localFileHintResId = R.string.provider_hint_grok,
        statusPageUrl = "https://status.x.ai",
    ),
    MUSE(
        id = "muse",
        displayName = "Muse Code",
        brandColorRgb = 0xFF0668E1,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://meta.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_muse),
        localFileHintResId = R.string.provider_hint_muse,
    ),
    FACTORY(
        id = "factory",
        displayName = "Factory / Droid",
        brandColorRgb = 0xFF52525B,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://app.factory.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_factory),
        localFileHintResId = R.string.provider_hint_factory,
    ),
    DEVIN(
        id = "devin",
        displayName = "Devin",
        brandColorRgb = 0xFF22C55E,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://app.devin.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_devin),
        localFileHintResId = R.string.provider_hint_devin,
    ),
    KIRO(
        id = "kiro",
        displayName = "Kiro",
        brandColorRgb = 0xFFC09CFF,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://kiro.dev",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_kiro),
        localFileHintResId = R.string.provider_hint_kiro,
    ),
    CUSTOM_BALANCE(
        id = "custom-balance",
        displayName = "Custom balances",
        brandColorRgb = 0xFF0EA5E9,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_custom_balance),
        localFileHintResId = R.string.provider_hint_custom_balance,
        supportsCustomHost = true,
    ),
    OLLAMA(
        id = "ollama",
        displayName = "Ollama",
        brandColorRgb = 0xFF71717A,
        authMode = ProviderAuthMode.NONE,
        keyHelpUrl = "https://ollama.com",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_ollama),
        localFileHintResId = R.string.provider_hint_ollama,
        supportsCustomHost = true,
    ),
    COMMAND_CODE(
        id = "commandcode",
        displayName = "Command Code",
        brandColorRgb = 0xFF10B981,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://commandcode.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_command_code),
        localFileHintResId = R.string.provider_hint_command_code,
    ),
    CEREBRAS(
        id = "cerebras",
        displayName = "Cerebras",
        brandColorRgb = 0xFFF15A24,
        authMode = ProviderAuthMode.SESSION_OR_OAUTH,
        keyHelpUrl = "https://cloud.cerebras.ai",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_cerebras),
        localFileHintResId = R.string.provider_hint_cerebras,
    ),
    SONIOX(
        id = "soniox",
        displayName = "Soniox",
        brandColorRgb = 0xFF6366F1,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://console.soniox.com",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_soniox),
        localFileHintResId = R.string.provider_hint_soniox,
        isVoiceAi = true,
    ),
    ELEVENLABS(
        id = "elevenlabs",
        displayName = "ElevenLabs",
        brandColorRgb = 0xFF18181B,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://elevenlabs.io/app/settings/api-keys",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_elevenlabs),
        localFileHintResId = R.string.provider_hint_elevenlabs,
        isVoiceAi = true,
    ),
    DEEPGRAM(
        id = "deepgram",
        displayName = "Deepgram",
        brandColorRgb = 0xFF13EF93,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://console.deepgram.com",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_deepgram),
        localFileHintResId = R.string.provider_hint_deepgram,
        isVoiceAi = true,
    ),
    SPEECHMATICS(
        id = "speechmatics",
        displayName = "Speechmatics",
        brandColorRgb = 0xFF0072CE,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://portal.speechmatics.com/manage-access",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_speechmatics),
        localFileHintResId = R.string.provider_hint_speechmatics,
        supportsCustomHost = true,
        isVoiceAi = true,
    ),
    GROQ(
        id = "groq",
        displayName = "Groq",
        brandColorRgb = 0xFFF55036,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://console.groq.com/keys",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_groq),
        localFileHintResId = R.string.provider_hint_groq,
    ),
    SAMBANOVA(
        id = "sambanova",
        displayName = "SambaNova",
        brandColorRgb = 0xFFEE6C2E,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://cloud.sambanova.ai/apis",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_sambanova),
        localFileHintResId = R.string.provider_hint_sambanova,
    ),
    SILICONFLOW(
        id = "siliconflow",
        displayName = "SiliconFlow",
        brandColorRgb = 0xFF6D28D9,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://cloud.siliconflow.com/account/ak",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_siliconflow),
        localFileHintResId = R.string.provider_hint_siliconflow,
        supportsRegion = true,
    ),
    OPENAI_API(
        id = "openai-api",
        displayName = "OpenAI API",
        brandColorRgb = 0xFF10A37F,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://platform.openai.com/settings/organization/admin-keys",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_openai_api),
        localFileHintResId = R.string.provider_hint_openai_api,
        statusPageUrl = "https://status.openai.com",
    ),
    ANTHROPIC_API(
        id = "anthropic-api",
        displayName = "Anthropic API",
        brandColorRgb = 0xFFD97757,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://console.anthropic.com/settings/admin-keys",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_anthropic_api),
        localFileHintResId = R.string.provider_hint_anthropic_api,
        statusPageUrl = "https://status.claude.com",
    ),
    OPENDESIGN(
        id = "opendesign",
        displayName = "OpenDesign",
        brandColorRgb = 0xFF111827,
        authMode = ProviderAuthMode.SESSION_OR_OAUTH,
        keyHelpUrl = "https://open-design.ai/cloud/dashboard",
        localFileHint = ProviderStrings.JAPANESE_FALLBACK.get(R.string.provider_hint_opendesign),
        localFileHintResId = R.string.provider_hint_opendesign,
    );

    companion object {
        fun fromId(raw: String): ProviderId? =
            entries.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) }

        fun displayOrdered(): List<ProviderId> =
            entries.sortedBy { it.displayName.lowercase() }

        fun searchOrdered(query: String): List<ProviderId> {
            val ordered = displayOrdered()
            val q = query.trim().lowercase()
            if (q.isEmpty()) return ordered
            return ordered.filter {
                it.displayName.lowercase().contains(q) || it.id.lowercase().contains(q)
            }
        }

        fun partitionForCatalog(query: String): ProviderCatalogPartition {
            val matched = searchOrdered(query)
            return ProviderCatalogPartition(
                standard = matched.filter { it != CUSTOM_BALANCE && !it.isVoiceAi },
                voiceAi = matched.filter { it.isVoiceAi },
                custom = matched.filter { it == CUSTOM_BALANCE },
            )
        }
    }
}
