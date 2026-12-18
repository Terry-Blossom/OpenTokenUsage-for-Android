package com.opentokenusage.android.domain.model

/** How the user supplies credentials for a provider on Android. */
enum class ProviderAuthMode {
    API_KEY,
    OAUTH_OR_JSON,
    SESSION_OR_OAUTH,
    NONE,
}

/** Supported AI service providers with direct Android API or OAuth access. */
enum class ProviderId(
    val id: String,
    val displayName: String,
    val brandColorRgb: Long,
    val authMode: ProviderAuthMode,
    val keyHelpUrl: String,
    val localFileHint: String = "",
    val supportsRegion: Boolean = false,
    val supportsCustomHost: Boolean = false,
    val statusPageUrl: String? = null,
) {
    CLAUDE(
        id = "claude",
        displayName = "Claude",
        brandColorRgb = 0xFFDE7356,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://claude.ai",
        localFileHint = "~/.claude/.credentials.json",
        statusPageUrl = "https://status.claude.com",
    ),
    CODEX(
        id = "codex",
        displayName = "Codex",
        brandColorRgb = 0xFF10A37F,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://chatgpt.com/codex",
        localFileHint = "~/.codex/auth.json",
        statusPageUrl = "https://status.openai.com",
    ),
    CURSOR(
        id = "cursor",
        displayName = "Cursor",
        brandColorRgb = 0xFF2563EB,
        authMode = ProviderAuthMode.SESSION_OR_OAUTH,
        keyHelpUrl = "https://cursor.com/settings",
        localFileHint = "Cursor API Key (crsr_...)、cursorAuth/accessToken、または WorkosCursorSessionToken Cookie",
        statusPageUrl = "https://status.cursor.com",
    ),
    COPILOT(
        id = "copilot",
        displayName = "GitHub Copilot",
        brandColorRgb = 0xFFA855F7,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://github.com/settings/tokens",
        localFileHint = "`gh auth token` または GitHub PAT (copilot/read:user)",
        supportsCustomHost = true,
        statusPageUrl = "https://www.githubstatus.com",
    ),
    ANTIGRAVITY(
        id = "antigravity",
        displayName = "Antigravity",
        brandColorRgb = 0xFF4285F4,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "",
        localFileHint = "Google ログイン、または OAuth トークン / antigravity-accounts.json",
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
        localFileHint = "OpenCode API キー / OpenCode Go",
    ),
    OPENKODO(
        id = "openkodo",
        displayName = "OpenKodo",
        brandColorRgb = 0xFF6366F1,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://openkodo.ai",
        localFileHint = "OPENKODO_API_KEY (ok_live_...)",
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
        localFileHint = "~/.kimi/credentials/kimi-code.json",
    ),
    KIMI_API(
        id = "kimi-api",
        displayName = "Kimi API",
        brandColorRgb = 0xFF3B82F6,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://platform.moonshot.ai/console/api-keys",
        localFileHint = "Moonshot プラットフォーム API キー（MOONSHOT_API_KEY）。グローバル (.ai) と中国 (.cn) を自動判定します（Kimi Code とは別）。",
    ),
    KILO(
        id = "kilo",
        displayName = "Kilo",
        brandColorRgb = 0xFFF59E0B,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://app.kilo.ai",
        localFileHint = "Kilo API キー（KILO_API_KEY）、または ~/.local/share/kilo/auth.json の JSON を貼り付けてください。",
    ),
    CODEBUFF(
        id = "codebuff",
        displayName = "Codebuff",
        brandColorRgb = 0xFF10B981,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://www.codebuff.com",
        localFileHint = "Codebuff API キー（CODEBUFF_API_KEY）、または ~/.config/manicode/credentials.json の JSON を貼り付けてください。",
    ),
    GROK(
        id = "grok",
        displayName = "Grok",
        brandColorRgb = 0xFF6B7280,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://accounts.x.ai",
        localFileHint = "~/.grok/auth.json または Cursor API Key (crsr_...)",
        statusPageUrl = "https://status.x.ai",
    ),
    MUSE(
        id = "muse",
        displayName = "Muse Code",
        brandColorRgb = 0xFF0668E1,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://meta.ai",
        localFileHint = "~/.config/muse/auth.json",
    ),
    FACTORY(
        id = "factory",
        displayName = "Factory / Droid",
        brandColorRgb = 0xFF52525B,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://app.factory.ai",
        localFileHint = "~/.factory/auth.json",
    ),
    DEVIN(
        id = "devin",
        displayName = "Devin",
        brandColorRgb = 0xFF22C55E,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://app.devin.ai",
        localFileHint = "~/.local/share/devin/credentials.toml (api_key / apiKey)",
    ),
    KIRO(
        id = "kiro",
        displayName = "Kiro",
        brandColorRgb = 0xFFC09CFF,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://kiro.dev",
        localFileHint = "~/.aws/sso/cache/kiro-auth-token.json (+ profileArn)",
    ),
    CUSTOM_BALANCE(
        id = "custom-balance",
        displayName = "Custom balances",
        brandColorRgb = 0xFF0EA5E9,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "",
        localFileHint = "New API / One API / Sub2API / 独自エンドポイントのベース URL と API キーを入力してください（複数アカウント登録可）。",
        supportsCustomHost = true,
    ),
    OLLAMA(
        id = "ollama",
        displayName = "Ollama",
        brandColorRgb = 0xFF71717A,
        authMode = ProviderAuthMode.NONE,
        keyHelpUrl = "https://ollama.com",
        localFileHint = "同一 LAN 内の Ollama サーバー URL（例: http://192.168.1.100:11434）を入力してください。PC 側で OLLAMA_HOST=0.0.0.0:11434 として ollama serve を起動する必要があります。認証キーは不要です。",
        supportsCustomHost = true,
    ),
    COMMAND_CODE(
        id = "commandcode",
        displayName = "Command Code",
        brandColorRgb = 0xFF10B981,
        authMode = ProviderAuthMode.OAUTH_OR_JSON,
        keyHelpUrl = "https://commandcode.ai",
        localFileHint = "~/.commandcode/auth.json、API Key、または Session Cookie",
    ),
    GEMINI_API(
        id = "gemini-api",
        displayName = "Gemini API",
        brandColorRgb = 0xFF4285F4,
        authMode = ProviderAuthMode.API_KEY,
        keyHelpUrl = "https://aistudio.google.com/billing",
        localFileHint = "AI Studio（aistudio.google.com）にログインしたブラウザの Cookie を貼り付けてください。取得手順: https://aistudio.google.com/billing を開く → 開発者ツールの Network で再読み込み → 「BatchGetCredits」リクエストの Request Headers にある cookie ヘッダーの値を全部コピー（Cookie: 接頭辞付きでも可）→ この欄に貼り付け。SAPISID が含まれている必要があります。ログイン期限が切れたら再取得・再設定が必要です。",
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
    }
}
