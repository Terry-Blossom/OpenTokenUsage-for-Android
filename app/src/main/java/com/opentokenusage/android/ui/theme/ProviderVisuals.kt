package com.opentokenusage.android.ui.theme

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import com.opentokenusage.android.R
import com.opentokenusage.android.domain.model.ProviderId

object ProviderVisuals {
    @DrawableRes
    fun iconRes(providerId: String): Int = when (providerId.lowercase()) {
        "amp" -> R.drawable.ic_provider_amp
        "anthropic-api" -> R.drawable.ic_provider_anthropic_api
        "antigravity" -> R.drawable.ic_provider_antigravity
        "cerebras" -> R.drawable.ic_provider_cerebras
        "claude" -> R.drawable.ic_provider_claude
        "codebuff" -> R.drawable.ic_provider_codebuff
        "codex" -> R.drawable.ic_provider_codex
        "commandcode" -> R.drawable.ic_provider_commandcode
        "copilot" -> R.drawable.ic_provider_copilot
        "cursor" -> R.drawable.ic_provider_cursor
        "custom-balance" -> R.drawable.ic_provider_custom_balance
        "deepgram" -> R.drawable.ic_provider_deepgram
        "deepseek" -> R.drawable.ic_provider_deepseek
        "devin" -> R.drawable.ic_provider_devin
        "elevenlabs" -> R.drawable.ic_provider_elevenlabs
        "factory" -> R.drawable.ic_provider_factory
        "grok" -> R.drawable.ic_provider_grok
        "groq" -> R.drawable.ic_provider_groq
        "kilo" -> R.drawable.ic_provider_kilo
        "kimi", "kimi-api" -> R.drawable.ic_provider_kimi
        "kiro" -> R.drawable.ic_provider_kiro
        "minimax" -> R.drawable.ic_provider_minimax
        "muse" -> R.drawable.ic_provider_muse
        "ollama" -> R.drawable.ic_provider_ollama
        "openai-api" -> R.drawable.ic_provider_openai_api
        "opencode-go" -> R.drawable.ic_provider_opencode_go
        "opendesign" -> R.drawable.ic_provider_opendesign
        "openkodo" -> R.drawable.ic_provider_openkodo
        "openrouter" -> R.drawable.ic_provider_openrouter
        "sambanova" -> R.drawable.ic_provider_sambanova
        "siliconflow" -> R.drawable.ic_provider_siliconflow
        "soniox" -> R.drawable.ic_provider_soniox
        "speechmatics" -> R.drawable.ic_provider_speechmatics
        "synthetic" -> R.drawable.ic_provider_synthetic
        "zai" -> R.drawable.ic_provider_zai
        else -> R.drawable.ic_launcher_foreground
    }

    fun barColor(providerId: String, isDark: Boolean): Color {
        val raw = ProviderId.fromId(providerId)?.brandColorRgb ?: 0xFF0078D4
        val c = Color(raw)
        // Ensure monochrome or near-black brand colors stay crisp against dark OLED surfaces
        return when {
            isDark && raw == 0xFF4B5563 -> Color(0xFF9CA3AF)
            isDark && raw == 0xFF111827 -> Color(0xFFE5E7EB)
            else -> c
        }
    }

    fun iconTint(providerId: String, isDark: Boolean): Color =
        when (providerId.lowercase()) {
            "grok", "opencode-go" -> Color(0xFF000000)
            "codex", "cursor", "devin", "elevenlabs", "factory", "kimi", "kimi-api", "ollama", "opendesign", "synthetic", "zai" ->
                if (isDark) Color(0xFFF3F4F6) else Color(0xFF18181B)
            else -> barColor(providerId, isDark)
        }
}
