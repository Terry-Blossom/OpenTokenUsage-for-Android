package com.opentokenusage.android.domain.logic

import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.CredentialSyncBuildResult
import com.opentokenusage.android.domain.model.CredentialSyncExportResult
import com.opentokenusage.android.domain.model.CredentialSyncExportSummary
import com.opentokenusage.android.domain.model.CredentialSyncImportSummary
import com.opentokenusage.android.domain.model.CredentialSyncPayload
import com.opentokenusage.android.domain.model.CustomBalanceConfig
import com.opentokenusage.android.domain.model.EncryptedCredentialEnvelope
import com.opentokenusage.android.domain.model.MiniMaxRegion
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.SyncedCredentialEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class MergedCredentialSyncState(
    val accounts: List<ConfiguredAccount>,
    val secretsToSave: Map<String, AccountSecret>,
    val summary: CredentialSyncImportSummary,
)

/**
 * Encodes, encrypts, decrypts, and merges cross-platform `.otubak` v1 credential sync files
 * using PBKDF2-HMAC-SHA256 + AES-256-GCM with AAD binding.
 */
object CredentialSyncCodec {
    val ROTATING_TOKEN_PROVIDERS: Set<String> = setOf(
        "claude",
        "codex",
        "kiro",
        "factory",
        "grok",
        "kimi",
        "muse",
        "antigravity",
    )

    private val aadBytes: ByteArray = EncryptedCredentialEnvelope.AAD.toByteArray(Charsets.UTF_8)

    private val exportFormatter = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val importFormatter = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun isRotatingCredential(providerId: String, secret: AccountSecret): Boolean {
        val normalized = providerId.trim().lowercase(Locale.ROOT)
        if (secret.refreshToken.isNotBlank()) return true
        // Cursor / Grok API keys (e.g. crsr_*) are non-rotating when no refresh token is set.
        if (normalized == "grok" && secret.apiKey.isNotBlank() && secret.refreshToken.isBlank()) {
            return false
        }
        return normalized in ROTATING_TOKEN_PROVIDERS
    }

    fun hasAnySecret(secret: AccountSecret): Boolean =
        secret.apiKey.isNotBlank() ||
            secret.accessToken.isNotBlank() ||
            secret.refreshToken.isNotBlank() ||
            secret.sessionCookie.isNotBlank()

    fun buildPayload(
        accounts: List<ConfiguredAccount>,
        secretsByAccountId: Map<String, AccountSecret>,
        includeRotatingTokens: Boolean,
        exportedAtMs: Long = System.currentTimeMillis(),
    ): CredentialSyncBuildResult {
        val entries = mutableListOf<SyncedCredentialEntry>()
        var skippedRotatingCount = 0

        for (account in accounts.sortedBy { it.sortOrder }) {
            val secret = secretsByAccountId[account.id] ?: continue
            if (!hasAnySecret(secret)) continue

            val normalizedProvider = account.providerId.trim().lowercase(Locale.ROOT)
            if (!includeRotatingTokens && isRotatingCredential(normalizedProvider, secret)) {
                skippedRotatingCount++
                continue
            }

            entries += SyncedCredentialEntry(
                id = account.id,
                providerId = normalizedProvider,
                label = account.label.trim(),
                region = account.region.name,
                customHost = account.customHost.trim(),
                apiKey = secret.apiKey,
                accessToken = secret.accessToken,
                refreshToken = secret.refreshToken,
                expiresAtMs = secret.expiresAtMs,
                accountId = secret.accountId,
                sessionCookie = secret.sessionCookie,
                profileArn = secret.profileArn,
                awsRegion = secret.awsRegion.ifBlank { "us-east-1" },
                apiServerUrl = secret.apiServerUrl,
                customBalance = sanitizeCustomBalance(account.customBalance),
            )
        }

        val payload = CredentialSyncPayload(
            schemaVersion = CredentialSyncPayload.CURRENT_SCHEMA_VERSION,
            exportedAtMs = exportedAtMs,
            sourcePlatform = CredentialSyncPayload.SOURCE_PLATFORM_ANDROID,
            includeRotatingTokens = includeRotatingTokens,
            credentials = entries,
        )
        return CredentialSyncBuildResult(
            payload = payload,
            exportedCount = entries.size,
            skippedRotatingCount = skippedRotatingCount,
        )
    }

    fun exportEncryptedJson(
        accounts: List<ConfiguredAccount>,
        secretsByAccountId: Map<String, AccountSecret>,
        passphrase: String,
        includeRotatingTokens: Boolean,
        exportedAtMs: Long = System.currentTimeMillis(),
        iterations: Int = EncryptedCredentialEnvelope.DEFAULT_ITERATIONS,
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): Result<CredentialSyncExportResult> {
        val built = buildPayload(
            accounts = accounts,
            secretsByAccountId = secretsByAccountId,
            includeRotatingTokens = includeRotatingTokens,
            exportedAtMs = exportedAtMs,
        )
        return encryptPayload(
            payload = built.payload,
            passphrase = passphrase,
            iterations = iterations,
            strings = strings,
        ).map { json ->
            CredentialSyncExportResult(
                json = json,
                summary = CredentialSyncExportSummary(
                    exportedCount = built.exportedCount,
                    skippedRotatingCount = built.skippedRotatingCount,
                ),
            )
        }
    }

    fun encryptPayload(
        payload: CredentialSyncPayload,
        passphrase: String,
        iterations: Int = EncryptedCredentialEnvelope.DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): Result<String> {
        if (passphrase.length < EncryptedCredentialEnvelope.MIN_PASSPHRASE_LENGTH) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_passphrase_too_short)),
            )
        }
        if (iterations !in EncryptedCredentialEnvelope.MIN_ENCRYPT_ITERATIONS..EncryptedCredentialEnvelope.MAX_ITERATIONS) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_iterations)),
            )
        }

        val salt = ByteArray(EncryptedCredentialEnvelope.SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(EncryptedCredentialEnvelope.NONCE_BYTES).also(random::nextBytes)
        val plaintextBytes = exportFormatter.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val keyBytes = deriveKey(passphrase, salt, iterations)

        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(EncryptedCredentialEnvelope.GCM_TAG_BITS, nonce),
            )
            cipher.updateAAD(aadBytes)
            val ciphertext = cipher.doFinal(plaintextBytes)

            val encoder = Base64.getEncoder()
            val envelope = EncryptedCredentialEnvelope(
                format = EncryptedCredentialEnvelope.FORMAT,
                version = EncryptedCredentialEnvelope.CURRENT_VERSION,
                kdf = EncryptedCredentialEnvelope.KDF_PBKDF2_SHA256,
                iterations = iterations,
                cipher = EncryptedCredentialEnvelope.CIPHER_AES_256_GCM,
                salt = encoder.encodeToString(salt),
                nonce = encoder.encodeToString(nonce),
                ciphertext = encoder.encodeToString(ciphertext),
            )
            val envelopeJson = exportFormatter.encodeToString(envelope)
            if (envelopeJson.toByteArray(Charsets.UTF_8).size > EncryptedCredentialEnvelope.MAX_INPUT_BYTES) {
                Result.failure(
                    IllegalArgumentException(strings.get(R.string.cred_sync_error_file_too_large)),
                )
            } else {
                Result.success(envelopeJson)
            }
        } catch (_: Exception) {
            Result.failure(IllegalStateException(strings.get(R.string.cred_sync_error_encrypt_failed)))
        } finally {
            keyBytes.fill(0)
            plaintextBytes.fill(0)
        }
    }

    fun decryptPayload(
        rawText: String,
        passphrase: String,
        strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    ): Result<CredentialSyncPayload> {
        val rawBytes = rawText.toByteArray(Charsets.UTF_8)
        if (rawBytes.size > EncryptedCredentialEnvelope.MAX_INPUT_BYTES) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_file_too_large)),
            )
        }
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_empty_file)),
            )
        }
        if (passphrase.length < EncryptedCredentialEnvelope.MIN_PASSPHRASE_LENGTH) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_passphrase_too_short)),
            )
        }

        val rootObj = runCatching { importFormatter.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_json)),
            )

        val format = (rootObj["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (format != EncryptedCredentialEnvelope.FORMAT) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_format)),
            )
        }

        val version = (rootObj["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_version)),
            )
        if (version > EncryptedCredentialEnvelope.CURRENT_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    strings.get(R.string.cred_sync_error_unsupported_version_format, version),
                ),
            )
        }
        if (version != EncryptedCredentialEnvelope.CURRENT_VERSION) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_version)),
            )
        }

        val kdf = (rootObj["kdf"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (kdf != EncryptedCredentialEnvelope.KDF_PBKDF2_SHA256) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_unsupported_kdf)),
            )
        }

        val iterations = (rootObj["iterations"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_iterations)),
            )
        if (iterations !in EncryptedCredentialEnvelope.MIN_ITERATIONS..EncryptedCredentialEnvelope.MAX_ITERATIONS) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_iterations)),
            )
        }

        val cipherName = (rootObj["cipher"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (cipherName != EncryptedCredentialEnvelope.CIPHER_AES_256_GCM) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_unsupported_cipher)),
            )
        }

        val envelope = runCatching { importFormatter.decodeFromString<EncryptedCredentialEnvelope>(trimmed) }
            .getOrNull()
            ?: return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_json)),
            )

        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(envelope.salt) }.getOrNull()
        val nonce = runCatching { decoder.decode(envelope.nonce) }.getOrNull()
        val ciphertext = runCatching { decoder.decode(envelope.ciphertext) }.getOrNull()

        if (
            salt == null || salt.size != EncryptedCredentialEnvelope.SALT_BYTES ||
            nonce == null || nonce.size != EncryptedCredentialEnvelope.NONCE_BYTES ||
            ciphertext == null || ciphertext.size < EncryptedCredentialEnvelope.GCM_TAG_BYTES
        ) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_invalid_encoding)),
            )
        }

        val keyBytes = deriveKey(passphrase, salt, iterations)
        var plaintextBytes: ByteArray? = null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyBytes, "AES"),
                GCMParameterSpec(EncryptedCredentialEnvelope.GCM_TAG_BITS, nonce),
            )
            cipher.updateAAD(aadBytes)
            plaintextBytes = cipher.doFinal(ciphertext)
            val plaintextJson = String(plaintextBytes, Charsets.UTF_8)
            parsePayload(plaintextJson, strings)
        } catch (_: AEADBadTagException) {
            Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_decrypt_failed)),
            )
        } catch (_: Exception) {
            Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_decrypt_failed)),
            )
        } finally {
            keyBytes.fill(0)
            plaintextBytes?.fill(0)
        }
    }

    fun mergeCredentials(
        currentAccounts: List<ConfiguredAccount>,
        payload: CredentialSyncPayload,
        includeRotatingTokens: Boolean,
        idGenerator: () -> String = { UUID.randomUUID().toString() },
        nowMs: Long = System.currentTimeMillis(),
    ): MergedCredentialSyncState {
        val orderedCurrent = currentAccounts.sortedBy { it.sortOrder }.toMutableList()
        val matchableIndices = orderedCurrent.indices.toMutableSet()
        val usedIds = orderedCurrent.map { it.id }.toMutableSet()
        val addedAccounts = mutableListOf<ConfiguredAccount>()
        val secretsToSave = linkedMapOf<String, AccountSecret>()

        var updatedCount = 0
        var addedCount = 0
        var skippedRotatingCount = 0
        var skippedUnsupportedCount = 0

        for (entry in payload.credentials) {
            val normalizedProvider = entry.providerId.trim().lowercase(Locale.ROOT)
            if (ProviderId.fromId(normalizedProvider) == null) {
                skippedUnsupportedCount++
                continue
            }

            val incomingSecret = AccountSecret(
                apiKey = entry.apiKey,
                accessToken = entry.accessToken,
                refreshToken = entry.refreshToken,
                expiresAtMs = entry.expiresAtMs,
                accountId = entry.accountId,
                sessionCookie = entry.sessionCookie,
                profileArn = entry.profileArn,
                awsRegion = entry.awsRegion.ifBlank { "us-east-1" },
                apiServerUrl = entry.apiServerUrl,
            )
            if (!hasAnySecret(incomingSecret)) {
                skippedUnsupportedCount++
                continue
            }

            if (!includeRotatingTokens && isRotatingCredential(normalizedProvider, incomingSecret)) {
                skippedRotatingCount++
                continue
            }

            val trimmedEntryId = entry.id.trim()
            val trimmedLabel = entry.label.trim()
            val incomingCustomBalance = sanitizeCustomBalance(entry.customBalance)
            val incomingCustomHost = entry.customHost.trim()
            val incomingRegion = when (entry.region.trim().uppercase(Locale.ROOT)) {
                "CN" -> MiniMaxRegion.CN
                "GLOBAL" -> MiniMaxRegion.GLOBAL
                else -> null
            }
            val incomingRegionIsCn = incomingRegion == MiniMaxRegion.CN
            val providerSupportsRegion = ProviderId.fromId(normalizedProvider)?.supportsRegion == true

            val matchedIdx = findMatchingIndex(
                accounts = orderedCurrent,
                matchableIndices = matchableIndices,
                entryId = trimmedEntryId,
                providerId = normalizedProvider,
                label = trimmedLabel,
            )

            if (matchedIdx >= 0) {
                matchableIndices.remove(matchedIdx)
                val existing = orderedCurrent[matchedIdx]
                val mergedRegion = when {
                    providerSupportsRegion -> incomingRegion ?: existing.region
                    incomingRegionIsCn -> MiniMaxRegion.CN
                    else -> existing.region
                }
                orderedCurrent[matchedIdx] = existing.copy(
                    region = mergedRegion,
                    customHost = incomingCustomHost.ifEmpty { existing.customHost },
                    customBalance = incomingCustomBalance ?: existing.customBalance,
                )
                secretsToSave[existing.id] = incomingSecret
                updatedCount++
            } else {
                val candidateId = trimmedEntryId.takeIf { it.isNotBlank() && it !in usedIds } ?: idGenerator()
                usedIds += candidateId
                val region = if (incomingRegionIsCn) MiniMaxRegion.CN else MiniMaxRegion.GLOBAL
                addedAccounts += ConfiguredAccount(
                    id = candidateId,
                    providerId = normalizedProvider,
                    label = trimmedLabel,
                    enabled = true,
                    region = region,
                    customHost = incomingCustomHost,
                    sortOrder = 0,
                    createdAtMs = nowMs,
                    customBalance = incomingCustomBalance,
                )
                secretsToSave[candidateId] = incomingSecret
                addedCount++
            }
        }

        val reindexed = (orderedCurrent + addedAccounts).mapIndexed { index, account ->
            account.copy(sortOrder = index)
        }
        return MergedCredentialSyncState(
            accounts = reindexed,
            secretsToSave = secretsToSave,
            summary = CredentialSyncImportSummary(
                importedCount = updatedCount + addedCount,
                updatedCount = updatedCount,
                addedCount = addedCount,
                skippedRotatingCount = skippedRotatingCount,
                skippedUnsupportedCount = skippedUnsupportedCount,
            ),
        )
    }

    private fun parsePayload(
        plaintextJson: String,
        strings: ProviderStrings,
    ): Result<CredentialSyncPayload> {
        val rootObj = runCatching { importFormatter.parseToJsonElement(plaintextJson) as? JsonObject }.getOrNull()
            ?: return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_payload_invalid)),
            )

        val schemaVersion = (rootObj["schemaVersion"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_payload_invalid)),
            )
        if (schemaVersion > CredentialSyncPayload.CURRENT_SCHEMA_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    strings.get(R.string.cred_sync_error_unsupported_version_format, schemaVersion),
                ),
            )
        }
        if (schemaVersion < 1) {
            return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_payload_invalid)),
            )
        }

        val decoded = runCatching { importFormatter.decodeFromString<CredentialSyncPayload>(plaintextJson) }
            .getOrNull()
            ?: return Result.failure(
                IllegalArgumentException(strings.get(R.string.cred_sync_error_payload_invalid)),
            )
        return Result.success(decoded)
    }

    private fun findMatchingIndex(
        accounts: List<ConfiguredAccount>,
        matchableIndices: Set<Int>,
        entryId: String,
        providerId: String,
        label: String,
    ): Int {
        if (entryId.isNotBlank()) {
            val byId = matchableIndices.firstOrNull { accounts[it].id == entryId }
            if (byId != null) return byId
        }
        return matchableIndices.firstOrNull { idx ->
            val acc = accounts[idx]
            acc.providerId.equals(providerId, ignoreCase = true) &&
                acc.label.trim() == label
        } ?: -1
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, EncryptedCredentialEnvelope.KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun sanitizeCustomBalance(config: CustomBalanceConfig?): CustomBalanceConfig? {
        if (config == null) return null
        return CustomBalanceConfig(
            preset = config.preset,
            userId = config.userId.trim(),
            path = config.path.trim(),
            authHeader = config.authHeader,
            remainingPath = config.remainingPath.trim(),
            usedPath = config.usedPath.trim(),
            totalPath = config.totalPath.trim(),
            divisor = config.divisor.takeIf { it.isFinite() && it > 0.0 } ?: 1.0,
            currency = config.currency.trim().uppercase(Locale.ROOT).ifEmpty { "USD" },
        )
    }
}
