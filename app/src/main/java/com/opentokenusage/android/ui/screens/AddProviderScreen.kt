package com.opentokenusage.android.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opentokenusage.android.R
import com.opentokenusage.android.data.auth.AntigravityOAuthCoordinator
import com.opentokenusage.android.data.auth.AntigravityOAuthClientSettings
import com.opentokenusage.android.data.auth.AntigravityOAuthConfig
import com.opentokenusage.android.data.auth.AntigravityOAuthUiState
import com.opentokenusage.android.data.auth.OpenDesignDeviceAuthCoordinator
import com.opentokenusage.android.data.auth.OpenDesignDeviceAuthUiState
import com.opentokenusage.android.data.network.clients.SonioxRegion
import com.opentokenusage.android.domain.logic.CredentialInputParser
import java.util.Locale
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.CustomBalanceAuthHeader
import com.opentokenusage.android.domain.model.CustomBalanceConfig
import com.opentokenusage.android.domain.model.CustomBalancePreset
import com.opentokenusage.android.domain.model.MiniMaxRegion
import com.opentokenusage.android.domain.model.ProviderAuthMode
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.ui.theme.LocalOtuColors
import com.opentokenusage.android.ui.theme.OtuDisplayFont
import com.opentokenusage.android.ui.theme.OtuMonoFont
import com.opentokenusage.android.ui.theme.OtuShapes
import com.opentokenusage.android.ui.theme.ProviderVisuals
import com.opentokenusage.android.ui.theme.otuCardShadow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddProviderScreen(
    preselectedProviderId: String?,
    editingAccount: ConfiguredAccount?,
    initialSecret: AccountSecret?,
    antigravityOAuth: AntigravityOAuthCoordinator? = null,
    openDesignDeviceAuth: OpenDesignDeviceAuthCoordinator? = null,
    antigravityOAuthSettings: AntigravityOAuthClientSettings = AntigravityOAuthClientSettings(),
    onSaveAntigravityOAuthSettings: suspend (String, String) -> Unit = { _, _ -> },
    onTestAndSaveNew: suspend (ProviderId, String, MiniMaxRegion, String, AccountSecret, Boolean, CustomBalanceConfig?) -> Result<ConfiguredAccount>,
    onUpdateExisting: suspend (String, String, MiniMaxRegion, String, AccountSecret?, CustomBalanceConfig?) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalOtuColors.current
    var selectedProvider by remember(preselectedProviderId, editingAccount) {
        mutableStateOf(
            editingAccount?.let { ProviderId.fromId(it.providerId) }
                ?: preselectedProviderId?.let { ProviderId.fromId(it) },
        )
    }
    var searchQuery by remember { mutableStateOf("") }

    if (selectedProvider == null) {
        val catalog = remember(searchQuery) {
            ProviderId.partitionForCatalog(searchQuery)
        }
        Scaffold(
            containerColor = colors.background,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            stringResource(R.string.add_provider_title),
                            color = colors.textPrimary,
                            fontFamily = OtuDisplayFont,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = colors.textPrimary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .imePadding()
                    .padding(horizontal = 14.dp),
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text(stringResource(R.string.add_provider_search_placeholder), fontSize = 13.sp) },
                    singleLine = true,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                )
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(catalog.standard, key = { it.id }) { p ->
                        ProviderCatalogCard(p) { selectedProvider = p }
                    }
                    catalogSection(
                        keyPrefix = "voice_ai",
                        titleRes = R.string.add_provider_section_voice_ai,
                        providers = catalog.voiceAi,
                        showDivider = catalog.standard.isNotEmpty(),
                        onSelect = { selectedProvider = it },
                    )
                    catalogSection(
                        keyPrefix = "custom",
                        titleRes = R.string.add_provider_section_custom,
                        providers = catalog.custom,
                        showDivider = catalog.standard.isNotEmpty() || catalog.voiceAi.isNotEmpty(),
                        onSelect = { selectedProvider = it },
                    )
                }
            }
        }
    } else {
        val provider = selectedProvider!!
        ProviderCredentialForm(
            provider = provider,
            editingAccount = editingAccount,
            initialSecret = initialSecret,
            antigravityOAuth = antigravityOAuth,
            openDesignDeviceAuth = openDesignDeviceAuth,
            antigravityOAuthSettings = antigravityOAuthSettings,
            onSaveAntigravityOAuthSettings = onSaveAntigravityOAuthSettings,
            onBack = {
                if (provider == ProviderId.ANTIGRAVITY) antigravityOAuth?.cancel()
                if (provider == ProviderId.OPENDESIGN) openDesignDeviceAuth?.cancel()
                if (editingAccount != null || preselectedProviderId != null) onBack() else selectedProvider = null
            },
            onSave = onTestAndSaveNew,
            onUpdate = onUpdateExisting,
        )
    }
}

private fun LazyListScope.catalogSection(
    keyPrefix: String,
    titleRes: Int,
    providers: List<ProviderId>,
    showDivider: Boolean,
    onSelect: (ProviderId) -> Unit,
) {
    if (providers.isEmpty()) return
    if (showDivider) {
        item(key = "section_${keyPrefix}_divider") {
            val colors = LocalOtuColors.current
            HorizontalDivider(
                modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                color = colors.border,
            )
        }
    }
    item(key = "section_${keyPrefix}_header") {
        val colors = LocalOtuColors.current
        Text(
            text = stringResource(titleRes),
            color = colors.textMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(
                top = if (showDivider) 4.dp else 0.dp,
                start = 2.dp,
                bottom = 2.dp,
            ),
        )
    }
    items(providers, key = { it.id }) { p ->
        ProviderCatalogCard(p) { onSelect(p) }
    }
}

@Composable
private fun ProviderCatalogCard(
    provider: ProviderId,
    onClick: () -> Unit,
) {
    val colors = LocalOtuColors.current
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .otuCardShadow(colors, OtuShapes.cardCompact)
            .clickable(onClick = onClick),
        shape = OtuShapes.cardCompact,
        color = colors.card,
        border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                painter = painterResource(ProviderVisuals.iconRes(provider.id)),
                contentDescription = null,
                tint = ProviderVisuals.iconTint(provider.id, colors.isDark),
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(provider.displayName, color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                val sub = when {
                    provider == ProviderId.ANTIGRAVITY -> stringResource(R.string.add_provider_sub_antigravity)
                    provider == ProviderId.CUSTOM_BALANCE -> stringResource(R.string.add_provider_sub_custom_balance)
                    provider == ProviderId.KIMI_API -> stringResource(R.string.add_provider_sub_kimi)
                    provider == ProviderId.KILO || provider == ProviderId.CODEBUFF -> stringResource(R.string.add_provider_sub_kilo_codebuff)
                    provider == ProviderId.CURSOR || provider == ProviderId.GROK -> stringResource(R.string.add_provider_sub_cursor_grok)
                    provider == ProviderId.COMMAND_CODE -> stringResource(R.string.add_provider_sub_command_code)
                    provider == ProviderId.CEREBRAS -> stringResource(R.string.add_provider_sub_cerebras)
                    provider == ProviderId.OPENDESIGN -> stringResource(R.string.add_provider_sub_opendesign)
                    provider.authMode == ProviderAuthMode.NONE -> stringResource(R.string.add_provider_sub_none)
                    provider.authMode == ProviderAuthMode.API_KEY -> stringResource(R.string.add_provider_sub_api_key)
                    provider.authMode == ProviderAuthMode.OAUTH_OR_JSON -> stringResource(R.string.add_provider_sub_oauth_or_json)
                    else -> stringResource(R.string.add_provider_sub_else)
                }
                Text(sub, color = colors.textMuted, fontSize = 11.sp)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderCredentialForm(
    provider: ProviderId,
    editingAccount: ConfiguredAccount?,
    initialSecret: AccountSecret?,
    antigravityOAuth: AntigravityOAuthCoordinator?,
    openDesignDeviceAuth: OpenDesignDeviceAuthCoordinator?,
    antigravityOAuthSettings: AntigravityOAuthClientSettings,
    onSaveAntigravityOAuthSettings: suspend (String, String) -> Unit,
    onBack: () -> Unit,
    onSave: suspend (ProviderId, String, MiniMaxRegion, String, AccountSecret, Boolean, CustomBalanceConfig?) -> Result<ConfiguredAccount>,
    onUpdate: suspend (String, String, MiniMaxRegion, String, AccountSecret?, CustomBalanceConfig?) -> Unit,
) {
    val colors = LocalOtuColors.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    var alias by remember(editingAccount) { mutableStateOf(editingAccount?.label.orEmpty()) }
    var primaryInput by remember(initialSecret) {
        mutableStateOf(
            when {
                provider == ProviderId.CEREBRAS && !initialSecret?.sessionCookie.isNullOrBlank() ->
                    initialSecret?.sessionCookie.orEmpty()
                provider == ProviderId.OPENDESIGN && !initialSecret?.sessionCookie.isNullOrBlank() ->
                    initialSecret?.sessionCookie.orEmpty()
                !initialSecret?.apiKey.isNullOrBlank() -> initialSecret?.apiKey.orEmpty()
                else -> initialSecret?.accessToken.orEmpty()
            },
        )
    }
    var refreshTokenInput by remember(initialSecret) { mutableStateOf(initialSecret?.refreshToken.orEmpty()) }
    var accountIdOrArn by remember(initialSecret) {
        mutableStateOf(initialSecret?.accountId?.ifBlank { initialSecret.profileArn }.orEmpty())
    }
    var awsRegion by remember(initialSecret) { mutableStateOf(initialSecret?.awsRegion?.ifBlank { "us-east-1" } ?: "us-east-1") }
    var customHost by remember(editingAccount) {
        mutableStateOf(
            editingAccount?.customHost.orEmpty().ifBlank {
                if (provider == ProviderId.COPILOT) "github.com" else ""
            },
        )
    }
    var region by remember(editingAccount) { mutableStateOf(editingAccount?.region ?: MiniMaxRegion.GLOBAL) }
    val initialCustom = editingAccount?.customBalance
    var customPreset by remember(editingAccount) { mutableStateOf(initialCustom?.preset ?: CustomBalancePreset.NEW_API) }
    var customUserId by remember(editingAccount) { mutableStateOf(initialCustom?.userId.orEmpty()) }
    var customPath by remember(editingAccount) { mutableStateOf(initialCustom?.path.orEmpty()) }
    var customAuthHeader by remember(editingAccount) { mutableStateOf(initialCustom?.authHeader ?: CustomBalanceAuthHeader.BEARER) }
    var customRemainingPath by remember(editingAccount) { mutableStateOf(initialCustom?.remainingPath.orEmpty()) }
    var customUsedPath by remember(editingAccount) { mutableStateOf(initialCustom?.usedPath.orEmpty()) }
    var customTotalPath by remember(editingAccount) { mutableStateOf(initialCustom?.totalPath.orEmpty()) }
    var customDivisor by remember(editingAccount) {
        mutableStateOf(
            initialCustom?.divisor?.let { d -> if (d % 1.0 == 0.0) d.toLong().toString() else d.toString() } ?: "1",
        )
    }
    var customCurrency by remember(editingAccount) { mutableStateOf(initialCustom?.currency?.ifBlank { "USD" } ?: "USD") }
    var detectedHintResId by remember { mutableStateOf<Int?>(null) }
    var detectedHintFallback by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }
    var manualCallbackInput by remember { mutableStateOf("") }
    var showManualInputs by remember(provider, editingAccount) {
        mutableStateOf(
            (provider != ProviderId.ANTIGRAVITY && provider != ProviderId.OPENDESIGN) ||
                editingAccount != null,
        )
    }
    // Credentials are masked by default; the eye toggle reveals them on explicit request.
    var primaryCredentialVisible by remember(provider, editingAccount) { mutableStateOf(false) }
    var refreshTokenVisible by remember(provider, editingAccount) { mutableStateOf(false) }

    val oauthState by if (provider == ProviderId.ANTIGRAVITY && antigravityOAuth != null) {
        antigravityOAuth.state.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf<AntigravityOAuthUiState>(AntigravityOAuthUiState.Idle) }
    }

    val openDesignAuthState by if (provider == ProviderId.OPENDESIGN && openDesignDeviceAuth != null) {
        openDesignDeviceAuth.state.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf<OpenDesignDeviceAuthUiState>(OpenDesignDeviceAuthUiState.Idle) }
    }

    if (provider == ProviderId.ANTIGRAVITY) {
        BackHandler {
            antigravityOAuth?.cancel()
            onBack()
        }
    } else if (provider == ProviderId.OPENDESIGN) {
        BackHandler {
            openDesignDeviceAuth?.cancel()
            onBack()
        }
    }

    LaunchedEffect(openDesignAuthState) {
        if (provider != ProviderId.OPENDESIGN || openDesignDeviceAuth == null) return@LaunchedEffect
        when (val st = openDesignAuthState) {
            is OpenDesignDeviceAuthUiState.Success -> {
                primaryInput = st.secret.apiKey
                val labelHint = st.accountLabelHint.orEmpty()
                val effectiveAlias = alias.trim().ifBlank { labelHint }
                if (alias.isBlank() && labelHint.isNotBlank()) {
                    alias = labelHint
                }
                errorMsg = null
                isSubmitting = true
                try {
                    if (editingAccount == null) {
                        val res = onSave(provider, effectiveAlias, region, customHost.trim(), st.secret, true, null)
                        openDesignDeviceAuth.reset()
                        if (res.isSuccess) {
                            onBack()
                        } else {
                            showManualInputs = true
                            errorMsg = res.exceptionOrNull()?.message ?: context.getString(R.string.add_provider_connection_test_failed)
                        }
                    } else {
                        onUpdate(editingAccount.id, effectiveAlias, region, customHost.trim(), st.secret, null)
                        openDesignDeviceAuth.reset()
                        onBack()
                    }
                } finally {
                    isSubmitting = false
                }
            }
            is OpenDesignDeviceAuthUiState.Error -> {
                errorMsg = st.message
            }
            else -> Unit
        }
    }

    LaunchedEffect(oauthState) {
        if (provider != ProviderId.ANTIGRAVITY || antigravityOAuth == null) return@LaunchedEffect
        when (val st = oauthState) {
            is AntigravityOAuthUiState.Success -> {
                primaryInput = st.secret.accessToken
                refreshTokenInput = st.secret.refreshToken
                accountIdOrArn = st.secret.accountId
                val effectiveAlias = alias.trim().ifBlank { st.email.orEmpty() }
                if (alias.isBlank() && !st.email.isNullOrBlank()) {
                    alias = st.email
                }
                errorMsg = null
                isSubmitting = true
                try {
                    if (editingAccount == null) {
                        val res = onSave(provider, effectiveAlias, region, customHost.trim(), st.secret, true, null)
                        antigravityOAuth.reset()
                        if (res.isSuccess) {
                            onBack()
                        } else {
                            showManualInputs = true
                            errorMsg = res.exceptionOrNull()?.message ?: context.getString(R.string.add_provider_connection_test_failed)
                        }
                    } else {
                        onUpdate(editingAccount.id, effectiveAlias, region, customHost.trim(), st.secret, null)
                        antigravityOAuth.reset()
                        onBack()
                    }
                } finally {
                    isSubmitting = false
                }
            }
            is AntigravityOAuthUiState.Error -> {
                errorMsg = st.message
            }
            else -> Unit
        }
    }

    LaunchedEffect(primaryInput) {
        val trimmed = primaryInput.trim()
        if (trimmed.startsWith("{") ||
            trimmed.startsWith("1//") ||
            trimmed.contains("%3A%3A") ||
            (provider == ProviderId.CEREBRAS && trimmed.isNotEmpty()) ||
            (provider == ProviderId.OPENDESIGN && trimmed.isNotEmpty()) ||
            (provider == ProviderId.DEVIN && trimmed.contains("="))
        ) {
            val parsed = runCatching {
                CredentialInputParser.parse(provider, trimmed, refreshTokenInput, accountIdOrArn, awsRegion)
            }.getOrNull()
            detectedHintResId = parsed?.detectedNoteResId
            detectedHintFallback = parsed?.detectedNote
        } else {
            detectedHintResId = null
            detectedHintFallback = null
        }
    }

    Scaffold(
        containerColor = colors.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            painter = painterResource(ProviderVisuals.iconRes(provider.id)),
                            contentDescription = null,
                            tint = ProviderVisuals.iconTint(provider.id, colors.isDark),
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = if (editingAccount == null) {
                                stringResource(R.string.add_provider_form_title_add_format, provider.displayName)
                            } else {
                                stringResource(R.string.add_provider_form_title_edit_format, provider.displayName)
                            },
                            color = colors.textPrimary,
                            fontFamily = OtuDisplayFont,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = colors.textPrimary)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val showSourceGuide = provider != ProviderId.ANTIGRAVITY &&
                (provider != ProviderId.OPENDESIGN || showManualInputs) &&
                (provider.localFileHint.isNotBlank() || provider.keyHelpUrl.isNotBlank())
            if (showSourceGuide) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .otuCardShadow(colors, OtuShapes.card),
                    shape = OtuShapes.card,
                    color = colors.card,
                    border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.add_provider_source_guide_title),
                            color = colors.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val hint = if (provider.localFileHintResId != 0) {
                            stringResource(provider.localFileHintResId)
                        } else {
                            provider.localFileHint
                        }
                        val guide = when (provider) {
                            ProviderId.CLAUDE ->
                                stringResource(R.string.add_provider_guide_claude_format, hint)
                            ProviderId.CODEX ->
                                stringResource(R.string.add_provider_guide_codex_format, hint)
                            else -> hint.ifBlank {
                                stringResource(R.string.add_provider_guide_default)
                            }
                        }
                        Text(guide, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
                        if (provider.keyHelpUrl.isNotBlank()) {
                            OutlinedButton(
                                onClick = { runCatching { uriHandler.openUri(provider.keyHelpUrl) } },
                                shape = OtuShapes.control,
                                border = BorderStroke(1.dp, colors.border),
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.add_provider_open_key_page), fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = alias,
                onValueChange = { alias = it },
                label = { Text(stringResource(R.string.add_provider_alias_label)) },
                placeholder = {
                    Text(
                        if (provider == ProviderId.ANTIGRAVITY) {
                            stringResource(R.string.add_provider_alias_placeholder_antigravity)
                        } else {
                            stringResource(R.string.add_provider_alias_placeholder)
                        },
                    )
                },
                singleLine = true,
                shape = OtuShapes.control,
                modifier = Modifier.fillMaxWidth(),
            )

            if (provider == ProviderId.ANTIGRAVITY && antigravityOAuth != null) {
                AntigravityGoogleLoginCard(
                    oauthState = oauthState,
                    clientSettings = antigravityOAuthSettings,
                    isEditing = editingAccount != null,
                    isSubmitting = isSubmitting,
                    manualCallbackInput = manualCallbackInput,
                    onManualCallbackChange = { manualCallbackInput = it },
                    onSaveClientSettings = onSaveAntigravityOAuthSettings,
                    onStartLogin = {
                        errorMsg = null
                        manualCallbackInput = ""
                        antigravityOAuth.startLogin(context)
                    },
                    onReopenBrowser = { antigravityOAuth.reopenBrowser(context) },
                    onCancelLogin = {
                        manualCallbackInput = ""
                        antigravityOAuth.cancel()
                    },
                    onSubmitManualCallback = {
                        errorMsg = null
                        antigravityOAuth.submitManualCallback(manualCallbackInput)
                    },
                    onPasteManualCallback = {
                        val pasted = clipboard.getText()?.text.orEmpty()
                        if (pasted.isNotBlank()) manualCallbackInput = pasted
                    },
                )

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showManualInputs = !showManualInputs },
                    shape = OtuShapes.cardCompact,
                    color = colors.card,
                    border = BorderStroke(0.75.dp, colors.border),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.add_provider_manual_input_toggle),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Icon(
                            imageVector = if (showManualInputs) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (provider == ProviderId.OPENDESIGN && openDesignDeviceAuth != null) {
                OpenDesignBrowserLoginCard(
                    authState = openDesignAuthState,
                    isEditing = editingAccount != null,
                    isSubmitting = isSubmitting,
                    onStartLogin = {
                        errorMsg = null
                        openDesignDeviceAuth.startLogin(context)
                    },
                    onReopenBrowser = { openDesignDeviceAuth.reopenBrowser(context) },
                    onCancelLogin = { openDesignDeviceAuth.cancel() },
                )

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showManualInputs = !showManualInputs },
                    shape = OtuShapes.cardCompact,
                    color = colors.card,
                    border = BorderStroke(0.75.dp, colors.border),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.add_provider_manual_input_toggle),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        Icon(
                            imageVector = if (showManualInputs) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            tint = colors.textMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }

            if (provider == ProviderId.CUSTOM_BALANCE) {
                Text(stringResource(R.string.add_provider_preset_label), color = colors.textSecondary, fontSize = 12.sp)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    CustomBalancePreset.entries.chunked(2).forEach { rowPresets ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowPresets.forEach { preset ->
                                FilterChip(
                                    selected = customPreset == preset,
                                    onClick = { customPreset = preset },
                                    label = { Text(stringResource(preset.labelResId), fontSize = 11.sp) },
                                )
                            }
                        }
                    }
                }
            }

            if (provider.supportsCustomHost) {
                OutlinedTextField(
                    value = customHost,
                    onValueChange = { customHost = it },
                    label = {
                        Text(
                            when (provider) {
                                ProviderId.CUSTOM_BALANCE -> stringResource(R.string.add_provider_base_url_label)
                                ProviderId.OLLAMA -> stringResource(R.string.add_provider_ollama_url_label)
                                ProviderId.SPEECHMATICS -> stringResource(R.string.add_provider_speechmatics_host_label)
                                else -> stringResource(R.string.add_provider_host_label)
                            },
                        )
                    },
                    placeholder = {
                        Text(
                            when (provider) {
                                ProviderId.CUSTOM_BALANCE -> stringResource(R.string.add_provider_base_url_placeholder)
                                ProviderId.OLLAMA -> stringResource(R.string.add_provider_ollama_url_placeholder)
                                ProviderId.SPEECHMATICS -> stringResource(R.string.add_provider_speechmatics_host_placeholder)
                                else -> stringResource(R.string.add_provider_host_placeholder)
                            },
                        )
                    },
                    singleLine = true,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (provider == ProviderId.CUSTOM_BALANCE && customPreset == CustomBalancePreset.NEW_API) {
                OutlinedTextField(
                    value = customUserId,
                    onValueChange = { customUserId = it },
                    label = { Text(stringResource(R.string.add_provider_new_api_user_label)) },
                    placeholder = { Text(stringResource(R.string.add_provider_new_api_user_placeholder)) },
                    singleLine = true,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (provider == ProviderId.CUSTOM_BALANCE && customPreset == CustomBalancePreset.CUSTOM) {
                OutlinedTextField(
                    value = customPath,
                    onValueChange = { customPath = it },
                    label = { Text(stringResource(R.string.add_provider_endpoint_path_label)) },
                    placeholder = { Text(stringResource(R.string.add_provider_endpoint_path_placeholder)) },
                    singleLine = true,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.add_provider_auth_header_label), color = colors.textSecondary, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CustomBalanceAuthHeader.entries.forEach { header ->
                        FilterChip(
                            selected = customAuthHeader == header,
                            onClick = { customAuthHeader = header },
                            label = { Text(stringResource(header.labelResId), fontSize = 11.sp) },
                        )
                    }
                }
                OutlinedTextField(
                    value = customRemainingPath,
                    onValueChange = { customRemainingPath = it },
                    label = { Text(stringResource(R.string.add_provider_remaining_path_label)) },
                    placeholder = { Text(stringResource(R.string.add_provider_remaining_path_placeholder)) },
                    singleLine = true,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = customUsedPath,
                    onValueChange = { customUsedPath = it },
                    label = { Text(stringResource(R.string.add_provider_used_path_label)) },
                    placeholder = { Text(stringResource(R.string.add_provider_used_path_placeholder)) },
                    singleLine = true,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = customTotalPath,
                    onValueChange = { customTotalPath = it },
                    label = { Text(stringResource(R.string.add_provider_total_path_label)) },
                    placeholder = { Text(stringResource(R.string.add_provider_total_path_placeholder)) },
                    singleLine = true,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = customDivisor,
                        onValueChange = { customDivisor = it },
                        label = { Text(stringResource(R.string.add_provider_divisor_label)) },
                        placeholder = { Text(stringResource(R.string.add_provider_divisor_placeholder)) },
                        singleLine = true,
                        shape = OtuShapes.control,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = customCurrency,
                        onValueChange = { customCurrency = it },
                        label = { Text(stringResource(R.string.add_provider_currency_label)) },
                        placeholder = { Text(stringResource(R.string.add_provider_currency_placeholder)) },
                        singleLine = true,
                        shape = OtuShapes.control,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (provider.supportsRegion) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MiniMaxRegion.entries.forEach { reg ->
                        val labelResId = when {
                            provider == ProviderId.SILICONFLOW && reg == MiniMaxRegion.GLOBAL ->
                                R.string.account_option_region_siliconflow_global
                            provider == ProviderId.SILICONFLOW && reg == MiniMaxRegion.CN ->
                                R.string.account_option_region_siliconflow_cn
                            else -> reg.labelResId
                        }
                        FilterChip(
                            selected = region == reg,
                            onClick = { region = reg },
                            label = { Text(stringResource(labelResId), fontSize = 12.sp) },
                        )
                    }
                }
            }

            if (provider == ProviderId.SONIOX) {
                val selectedSonioxHost = normalizeSonioxHost(customHost)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.add_provider_soniox_region_label),
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                    SonioxRegion.entries.chunked(2).forEach { rowRegions ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rowRegions.forEach { sonioxRegion ->
                                FilterChip(
                                    selected = selectedSonioxHost == sonioxRegion.host,
                                    onClick = { customHost = sonioxRegion.host },
                                    label = { Text(stringResource(sonioxRegion.labelResId()), fontSize = 12.sp) },
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.add_provider_soniox_region_note),
                        color = colors.textMuted,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
            }

            if (showManualInputs && provider.authMode != ProviderAuthMode.NONE) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = when {
                                provider == ProviderId.CURSOR || provider == ProviderId.GROK -> stringResource(R.string.add_provider_primary_label_cursor_grok)
                                provider == ProviderId.COMMAND_CODE -> stringResource(R.string.add_provider_sub_command_code)
                                provider == ProviderId.CEREBRAS -> stringResource(R.string.add_provider_primary_label_cerebras)
                                provider == ProviderId.OPENDESIGN -> stringResource(R.string.add_provider_primary_label_opendesign)
                                provider.authMode == ProviderAuthMode.API_KEY -> stringResource(R.string.add_provider_primary_label_api_key)
                                else -> stringResource(R.string.add_provider_primary_label_token_or_json)
                            },
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                        )
                        OutlinedButton(
                            onClick = {
                                val text = clipboard.getText()?.text.orEmpty()
                                if (text.isNotBlank()) primaryInput = text
                            },
                            shape = OtuShapes.control,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.add_provider_paste), fontSize = 11.sp)
                        }
                    }

                    OutlinedTextField(
                        value = primaryInput,
                        onValueChange = { primaryInput = it },
                        placeholder = {
                            Text(
                                when (provider) {
                                    ProviderId.CURSOR, ProviderId.GROK -> stringResource(R.string.add_provider_primary_placeholder_cursor_grok)
                                    ProviderId.COMMAND_CODE -> stringResource(R.string.add_provider_primary_placeholder_command_code)
                                    ProviderId.CEREBRAS -> stringResource(R.string.add_provider_primary_placeholder_cerebras)
                                    ProviderId.OPENDESIGN -> stringResource(R.string.add_provider_primary_placeholder_opendesign)
                                    else -> stringResource(R.string.add_provider_primary_placeholder_default)
                                },
                                fontSize = 12.sp,
                            )
                        },
                        maxLines = 5,
                        visualTransformation = if (primaryCredentialVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { primaryCredentialVisible = !primaryCredentialVisible }) {
                                Icon(
                                    imageVector = if (primaryCredentialVisible) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = if (primaryCredentialVisible) {
                                        stringResource(R.string.add_provider_hide_credentials)
                                    } else {
                                        stringResource(R.string.add_provider_show_credentials)
                                    },
                                    tint = colors.textSecondary,
                                )
                            }
                        },
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                val detectedHintText = detectedHintResId?.let { stringResource(it) } ?: detectedHintFallback
                if (detectedHintText != null) {
                    Text(
                        text = detectedHintText,
                        color = colors.paceGreen,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                if (provider.authMode == ProviderAuthMode.OAUTH_OR_JSON || provider.authMode == ProviderAuthMode.SESSION_OR_OAUTH) {
                    OutlinedTextField(
                        value = refreshTokenInput,
                        onValueChange = { refreshTokenInput = it },
                        label = { Text(stringResource(R.string.add_provider_refresh_token_label)) },
                        singleLine = true,
                        visualTransformation = if (refreshTokenVisible) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { refreshTokenVisible = !refreshTokenVisible }) {
                                Icon(
                                    imageVector = if (refreshTokenVisible) {
                                        Icons.Outlined.VisibilityOff
                                    } else {
                                        Icons.Outlined.Visibility
                                    },
                                    contentDescription = if (refreshTokenVisible) {
                                        stringResource(R.string.add_provider_hide_refresh_token)
                                    } else {
                                        stringResource(R.string.add_provider_show_refresh_token)
                                    },
                                    tint = colors.textSecondary,
                                )
                            }
                        },
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (provider == ProviderId.CODEX || provider == ProviderId.KIRO || provider == ProviderId.ANTIGRAVITY) {
                    OutlinedTextField(
                        value = accountIdOrArn,
                        onValueChange = { accountIdOrArn = it },
                        label = {
                            Text(
                                when (provider) {
                                    ProviderId.KIRO -> stringResource(R.string.add_provider_kiro_profile_arn_label)
                                    ProviderId.ANTIGRAVITY -> stringResource(R.string.add_provider_antigravity_project_id_label)
                                    else -> stringResource(R.string.add_provider_codex_account_id_label)
                                },
                            )
                        },
                        singleLine = true,
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (!errorMsg.isNullOrBlank()) {
                val errorText = errorMsg!!
                Surface(
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = errorText
                        liveRegion = LiveRegionMode.Assertive
                    },
                    shape = OtuShapes.control,
                    color = colors.warningBg,
                    border = BorderStroke(1.dp, colors.warningBorder),
                ) {
                    Text(
                        text = errorText,
                        color = colors.paceRed,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            if (showManualInputs) {
                Spacer(Modifier.height(4.dp))

                Button(
                    enabled = !isSubmitting,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = OtuShapes.control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                        disabledContainerColor = colors.accent.copy(alpha = 0.45f),
                        disabledContentColor = colors.onAccent.copy(alpha = 0.85f),
                    ),
                    onClick = {
                        scope.launch {
                            errorMsg = null
                            val trimmedHost = customHost.trim()
                            if (provider == ProviderId.OLLAMA) {
                                if (trimmedHost.isEmpty()) {
                                    errorMsg = context.getString(R.string.add_provider_error_ollama_url_required)
                                    return@launch
                                }
                            }
                            if (provider == ProviderId.CUSTOM_BALANCE) {
                                if (!trimmedHost.startsWith("http://", ignoreCase = true) &&
                                    !trimmedHost.startsWith("https://", ignoreCase = true)
                                ) {
                                    errorMsg = context.getString(R.string.add_provider_error_base_url_scheme)
                                    return@launch
                                }
                                if (customPreset == CustomBalancePreset.CUSTOM && customRemainingPath.isBlank()) {
                                    errorMsg = context.getString(R.string.add_provider_error_remaining_path_required)
                                    return@launch
                                }
                            }
                            if (provider.authMode != ProviderAuthMode.NONE &&
                                primaryInput.isBlank() &&
                                refreshTokenInput.isBlank()
                            ) {
                                errorMsg = context.getString(R.string.add_provider_error_credentials_required)
                                return@launch
                            }

                            val effectiveHost = when {
                                provider == ProviderId.OLLAMA &&
                                    !trimmedHost.startsWith("http://", ignoreCase = true) &&
                                    !trimmedHost.startsWith("https://", ignoreCase = true) -> "https://$trimmedHost"
                                provider == ProviderId.SONIOX -> {
                                    val normalized = normalizeSonioxHost(trimmedHost)
                                    if (normalized == SonioxRegion.US.host) "" else normalized
                                }
                                else -> trimmedHost
                            }

                            val customConfig = if (provider == ProviderId.CUSTOM_BALANCE) {
                                CustomBalanceConfig(
                                    preset = customPreset,
                                    userId = customUserId.trim(),
                                    path = customPath.trim(),
                                    authHeader = customAuthHeader,
                                    remainingPath = customRemainingPath.trim(),
                                    usedPath = customUsedPath.trim(),
                                    totalPath = customTotalPath.trim(),
                                    divisor = customDivisor.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0,
                                    currency = customCurrency.trim().uppercase().ifEmpty { "USD" },
                                )
                            } else {
                                null
                            }

                            isSubmitting = true
                            try {
                                val secretToSave = if (provider.authMode == ProviderAuthMode.NONE) {
                                    AccountSecret()
                                } else {
                                    CredentialInputParser.parse(
                                        providerId = provider,
                                        primaryInput = primaryInput,
                                        secondaryRefreshToken = refreshTokenInput,
                                        accountIdOrArn = accountIdOrArn,
                                        awsRegion = awsRegion,
                                    ).secret
                                }
                                if (editingAccount == null) {
                                    val res = onSave(provider, alias, region, effectiveHost, secretToSave, true, customConfig)
                                    if (res.isSuccess) {
                                        onBack()
                                    } else {
                                        errorMsg = res.exceptionOrNull()?.message ?: context.getString(R.string.add_provider_connection_test_failed)
                                    }
                                } else {
                                    onUpdate(editingAccount.id, alias, region, effectiveHost, secretToSave, customConfig)
                                    onBack()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                errorMsg = e.message?.takeIf { it.isNotBlank() } ?: context.getString(R.string.add_provider_error_parse_failed)
                            } finally {
                                isSubmitting = false
                            }
                        }
                    },
                ) {
                    if (isSubmitting) {
                        val checkingDescription = stringResource(R.string.add_provider_checking_connection)
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(18.dp)
                                .semantics { contentDescription = checkingDescription },
                            strokeWidth = 2.dp,
                            color = colors.onAccent,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(checkingDescription)
                    } else {
                        Text(
                            if (editingAccount == null) {
                                stringResource(R.string.add_provider_test_and_add)
                            } else {
                                stringResource(R.string.add_provider_save_and_refetch)
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

private fun normalizeSonioxHost(raw: String): String =
    raw.trim()
        .replaceFirst(Regex("""^https://""", RegexOption.IGNORE_CASE), "")
        .trimEnd('/')
        .lowercase(Locale.ROOT)
        .ifBlank { SonioxRegion.US.host }

private fun SonioxRegion.labelResId(): Int = when (this) {
    SonioxRegion.US -> R.string.add_provider_soniox_region_us
    SonioxRegion.JP -> R.string.add_provider_soniox_region_jp
    SonioxRegion.EU -> R.string.add_provider_soniox_region_eu
    SonioxRegion.IN -> R.string.add_provider_soniox_region_in
}

@Composable
private fun AntigravityGoogleLoginCard(
    oauthState: AntigravityOAuthUiState,
    clientSettings: AntigravityOAuthClientSettings,
    isEditing: Boolean,
    isSubmitting: Boolean,
    manualCallbackInput: String,
    onManualCallbackChange: (String) -> Unit,
    onSaveClientSettings: suspend (String, String) -> Unit,
    onStartLogin: () -> Unit,
    onReopenBrowser: () -> Unit,
    onCancelLogin: () -> Unit,
    onSubmitManualCallback: () -> Unit,
    onPasteManualCallback: () -> Unit,
) {
    val colors = LocalOtuColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var clientIdInput by remember(clientSettings.clientId) { mutableStateOf(clientSettings.clientId) }
    var clientSecretInput by remember(clientSettings.clientSecret) { mutableStateOf(clientSettings.clientSecret) }
    var isSavingClientSettings by remember { mutableStateOf(false) }
    var clientSettingsMessage by remember { mutableStateOf<String?>(null) }
    val isWaiting = oauthState is AntigravityOAuthUiState.WaitingForBrowser
    val isExchanging = oauthState is AntigravityOAuthUiState.ExchangingToken || isSubmitting
    val hasConfiguredClient = AntigravityOAuthConfig.isConfigured(clientSettings.clientId, clientSettings.clientSecret)
    val hasBuiltInClient = AntigravityOAuthConfig.hasDefaultClientConfig()
    var showCustomClientSettings by remember(hasConfiguredClient) { mutableStateOf(!hasConfiguredClient) }
    val clientSettingsAreValid = clientIdInput.isNotBlank() && clientSecretInput.isNotBlank()
    val clientSettingsAreDirty = clientIdInput.trim() != clientSettings.clientId ||
        clientSecretInput.trim() != clientSettings.clientSecret

    Surface(
        modifier = Modifier.otuCardShadow(colors, OtuShapes.card),
        shape = OtuShapes.card,
        color = colors.card,
        border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.add_provider_google_login_title),
                color = colors.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val subtitle = when (oauthState) {
                is AntigravityOAuthUiState.WaitingForBrowser ->
                    if (oauthState.localServerActive) {
                        stringResource(R.string.add_provider_google_login_subtitle_auto)
                    } else {
                        stringResource(R.string.add_provider_google_login_subtitle_port_busy)
                    }
                is AntigravityOAuthUiState.ExchangingToken ->
                    stringResource(R.string.add_provider_google_login_subtitle_exchanging)
                else ->
                    stringResource(R.string.add_provider_google_login_subtitle_default)
            }
            Text(subtitle, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)

            when {
                isExchanging -> {
                    Button(
                        enabled = false,
                        onClick = {},
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = OtuShapes.control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                            disabledContainerColor = colors.accent.copy(alpha = 0.45f),
                            disabledContentColor = colors.onAccent.copy(alpha = 0.85f),
                        ),
                    ) {
                        val completingDescription = stringResource(R.string.add_provider_google_login_completing)
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(16.dp)
                                .semantics { contentDescription = completingDescription },
                            strokeWidth = 2.dp,
                            color = colors.onAccent,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(completingDescription, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                isWaiting -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onReopenBrowser,
                            shape = OtuShapes.control,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.add_provider_google_login_reopen_browser), fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onCancelLogin,
                            shape = OtuShapes.control,
                            border = BorderStroke(1.dp, colors.border),
                        ) {
                            Text(stringResource(R.string.common_cancel), fontSize = 12.sp)
                        }
                    }

                    Text(
                        text = stringResource(R.string.add_provider_google_login_manual_callback_hint),
                        color = colors.textMuted,
                        fontSize = 11.sp,
                    )
                    OutlinedTextField(
                        value = manualCallbackInput,
                        onValueChange = onManualCallbackChange,
                        placeholder = { Text(stringResource(R.string.add_provider_oauth_callback_placeholder), fontSize = 11.sp) },
                        singleLine = true,
                        shape = OtuShapes.control,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onPasteManualCallback,
                            shape = OtuShapes.control,
                            border = BorderStroke(1.dp, colors.border),
                        ) {
                            Icon(Icons.Outlined.ContentPaste, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.add_provider_paste), fontSize = 12.sp)
                        }
                        Button(
                            onClick = onSubmitManualCallback,
                            enabled = manualCallbackInput.isNotBlank(),
                            shape = OtuShapes.control,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.accent,
                                contentColor = colors.onAccent,
                                disabledContainerColor = colors.accent.copy(alpha = 0.45f),
                                disabledContentColor = colors.onAccent.copy(alpha = 0.85f),
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.add_provider_google_login_submit_callback), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                else -> {
                    Button(
                        onClick = onStartLogin,
                        enabled = hasConfiguredClient && !clientSettingsAreDirty,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = OtuShapes.control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                            disabledContainerColor = colors.accent.copy(alpha = 0.45f),
                            disabledContentColor = colors.onAccent.copy(alpha = 0.85f),
                        ),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Login, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = when {
                                !hasConfiguredClient -> stringResource(R.string.add_provider_google_login_configure_first)
                                clientSettingsAreDirty -> stringResource(R.string.add_provider_google_login_save_oauth_first)
                                isEditing -> stringResource(R.string.add_provider_google_login_relogin)
                                else -> stringResource(R.string.add_provider_google_login_login)
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showCustomClientSettings = !showCustomClientSettings }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (hasConfiguredClient) {
                        stringResource(R.string.add_provider_oauth_custom_settings_title)
                    } else {
                        stringResource(R.string.add_provider_oauth_required_settings_title)
                    },
                    color = if (hasConfiguredClient) colors.textSecondary else colors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    imageVector = if (showCustomClientSettings) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }

            if (showCustomClientSettings) {
                Text(
                    text = when {
                        !hasConfiguredClient ->
                            stringResource(R.string.add_provider_oauth_no_default_client_note)
                        hasBuiltInClient ->
                            stringResource(R.string.add_provider_oauth_builtin_client_note)
                        else ->
                            stringResource(R.string.add_provider_oauth_saved_client_note)
                    },
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                OutlinedTextField(
                    value = clientIdInput,
                    onValueChange = {
                        clientIdInput = it
                        clientSettingsMessage = null
                    },
                    label = { Text(stringResource(R.string.add_provider_oauth_client_id_label)) },
                    singleLine = true,
                    enabled = !isWaiting && !isExchanging && !isSavingClientSettings,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = clientSecretInput,
                    onValueChange = {
                        clientSecretInput = it
                        clientSettingsMessage = null
                    },
                    label = { Text(stringResource(R.string.add_provider_oauth_client_secret_label)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    enabled = !isWaiting && !isExchanging && !isSavingClientSettings,
                    shape = OtuShapes.control,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        scope.launch {
                            isSavingClientSettings = true
                            clientSettingsMessage = null
                            try {
                                onSaveClientSettings(clientIdInput, clientSecretInput)
                                clientSettingsMessage = context.getString(R.string.add_provider_oauth_settings_saved)
                            } catch (err: Exception) {
                                clientSettingsMessage = err.message ?: context.getString(R.string.add_provider_oauth_settings_save_failed)
                            } finally {
                                isSavingClientSettings = false
                            }
                        }
                    },
                    enabled = clientSettingsAreValid && clientSettingsAreDirty && !isSavingClientSettings && !isWaiting && !isExchanging,
                    shape = OtuShapes.control,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.elevatedSurface,
                        contentColor = colors.textPrimary,
                    ),
                ) {
                    Text(
                        text = if (isSavingClientSettings) {
                            stringResource(R.string.add_provider_oauth_settings_saving)
                        } else {
                            stringResource(R.string.add_provider_oauth_settings_save)
                        },
                        color = colors.textPrimary,
                        fontSize = 12.sp,
                    )
                }
                if (clientSettingsMessage != null) {
                    Text(clientSettingsMessage!!, color = colors.textSecondary, fontSize = 11.sp)
                }
                Text(
                    text = stringResource(R.string.add_provider_oauth_redirect_uri_note_format, AntigravityOAuthConfig.REDIRECT_URI),
                    color = colors.textMuted,
                    fontSize = 10.sp,
                )
            }
        }
    }
}

@Composable
private fun OpenDesignBrowserLoginCard(
    authState: OpenDesignDeviceAuthUiState,
    isEditing: Boolean,
    isSubmitting: Boolean,
    onStartLogin: () -> Unit,
    onReopenBrowser: () -> Unit,
    onCancelLogin: () -> Unit,
) {
    val colors = LocalOtuColors.current
    val isStarting = authState is OpenDesignDeviceAuthUiState.Starting
    val isWaiting = authState is OpenDesignDeviceAuthUiState.WaitingForApproval

    Surface(
        modifier = Modifier.otuCardShadow(colors, OtuShapes.card),
        shape = OtuShapes.card,
        color = colors.card,
        border = BorderStroke(0.75.dp, colors.border.copy(alpha = if (colors.isDark) 1f else 0.7f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.add_provider_opendesign_login_title),
                color = colors.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val subtitle = when (authState) {
                is OpenDesignDeviceAuthUiState.Starting ->
                    stringResource(R.string.add_provider_opendesign_login_subtitle_starting)
                is OpenDesignDeviceAuthUiState.WaitingForApproval ->
                    stringResource(R.string.add_provider_opendesign_login_subtitle_waiting)
                else ->
                    stringResource(R.string.add_provider_opendesign_login_subtitle_default)
            }
            Text(subtitle, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)

            when {
                isStarting || isSubmitting -> {
                    Button(
                        enabled = false,
                        onClick = {},
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = OtuShapes.control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                            disabledContainerColor = colors.accent.copy(alpha = 0.45f),
                            disabledContentColor = colors.onAccent.copy(alpha = 0.85f),
                        ),
                    ) {
                        val busyText = if (isSubmitting) {
                            stringResource(R.string.add_provider_opendesign_login_completing)
                        } else {
                            stringResource(R.string.add_provider_opendesign_login_starting)
                        }
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(16.dp)
                                .semantics { contentDescription = busyText },
                            strokeWidth = 2.dp,
                            color = colors.onAccent,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(busyText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                isWaiting -> {
                    val waiting = authState as OpenDesignDeviceAuthUiState.WaitingForApproval
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = OtuShapes.control,
                        color = colors.elevatedSurface,
                        border = BorderStroke(0.75.dp, colors.border),
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.add_provider_opendesign_login_code_label),
                                color = colors.textMuted,
                                fontSize = 11.sp,
                            )
                            Text(
                                text = waiting.userCode,
                                color = colors.textPrimary,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = OtuMonoFont,
                                letterSpacing = 3.sp,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onReopenBrowser,
                            shape = OtuShapes.control,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.add_provider_google_login_reopen_browser), fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onCancelLogin,
                            shape = OtuShapes.control,
                            border = BorderStroke(1.dp, colors.border),
                        ) {
                            Text(stringResource(R.string.common_cancel), fontSize = 12.sp)
                        }
                    }
                }
                else -> {
                    Button(
                        onClick = onStartLogin,
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        shape = OtuShapes.control,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.onAccent,
                        ),
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Login, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (isEditing) {
                                stringResource(R.string.add_provider_opendesign_login_relogin)
                            } else {
                                stringResource(R.string.add_provider_opendesign_login_start)
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.add_provider_opendesign_login_security_note),
                color = colors.textMuted,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
    }
}
