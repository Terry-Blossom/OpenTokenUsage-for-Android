package com.opentokenusage.android

import com.opentokenusage.android.domain.logic.CredentialSyncCodec
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.CredentialSyncPayload
import com.opentokenusage.android.domain.model.CustomBalanceAuthHeader
import com.opentokenusage.android.domain.model.CustomBalanceConfig
import com.opentokenusage.android.domain.model.CustomBalancePreset
import com.opentokenusage.android.domain.model.EncryptedCredentialEnvelope
import com.opentokenusage.android.domain.model.MiniMaxRegion
import com.opentokenusage.android.domain.model.SyncedCredentialEntry
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class CredentialSyncCodecTest {

    private val canonicalTestVectorJson =
        """{"format":"opentokenusage-credential-sync","version":1,"kdf":"PBKDF2-HMAC-SHA256","iterations":10000,"cipher":"AES-256-GCM","salt":"AAECAwQFBgcICQoLDA0ODw==","nonce":"EBESExQVFhcYGRob","ciphertext":"GWWYHODuNba9gwKVRbTzVd0klKk43Q1FtJS01ARgri6V6GhuVSDEMHoTOSovPZN3qlZhdSDjadJj6Ezgo4B5Z+XYCN15w6W84H8j8xBT5ewxgTKBnCOa9+twFGmSNCCF8XNixzlC2ZDR/Ttlz480YAI1uxDWDXxrmPO7NXcMq3y2GR+5M81Qc720ZFG+sr01h+nS5W4edwh3JBlOd8FaiSRcUPSFyEW8iIkuM9xUA053I/3M8V5msGZtpZsr0pzsm1fKWfELFR0U4FYMr65sM1rVJ/VxMqLaO0c2YRbtSXerZLLXqGM2dBvH52jIvKCTpkbDfGM2W5QFYV0hweqGBYYH6KjLazuclqmNvV+Ah7FdMibgvN/E6uZ1pjhWLAmBnnwlyt7xtRaKHXxO6+ZUyf0kIK9MnQhRXiPpWalyMgQLleomuhwHc1bHKC7rfhJxtNb9bk/OhY2wJVjl1dFTL0UioO4Y+UJ24zB9iOJThYlwkkYEqnfGy0i/GuvJXgt7FQ4IXhqLICi0QPXMM32Ch0s8fpf6I8Va5pxWEtA/glLVKN3xStnMeUuKzdVGJ4s="}"""

    private val canonicalPassphrase = "correct-horse-battery-staple"

    private fun jsonWithoutFieldTampered(raw: String, key: String, value: JsonPrimitive): String {
        val obj = Json.parseToJsonElement(raw).jsonObject.toMutableMap()
        obj[key] = value
        return Json.encodeToString(JsonObject.serializer(), JsonObject(obj))
    }

    private fun decryptRawPlaintext(envelopeJson: String, passphrase: String): String {
        val envelope = Json.decodeFromString<EncryptedCredentialEnvelope>(envelopeJson)
        val salt = Base64.getDecoder().decode(envelope.salt)
        val nonce = Base64.getDecoder().decode(envelope.nonce)
        val ciphertext = Base64.getDecoder().decode(envelope.ciphertext)
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, envelope.iterations, 256)
        val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(EncryptedCredentialEnvelope.AAD.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    @Test
    fun decryptsCanonicalCrossPlatformTestVector() {
        val result = CredentialSyncCodec.decryptPayload(canonicalTestVectorJson, canonicalPassphrase)
        assertTrue("Expected canonical test vector to decrypt: ${result.exceptionOrNull()}", result.isSuccess)
        val payload = result.getOrThrow()
        assertEquals(1, payload.schemaVersion)
        assertEquals("android", payload.sourcePlatform)
        assertEquals(1, payload.credentials.size)
        val entry = payload.credentials.first()
        assertEquals("openrouter", entry.providerId)
        assertEquals("Main", entry.label)
        assertEquals("sk-or-test-vector-1234", entry.apiKey)
    }

    @Test
    fun roundTripDefault210kIterationsPreservesFieldsAndUsesApiServerUrlKeyName() {
        val customBalance = CustomBalanceConfig(
            preset = CustomBalancePreset.CUSTOM,
            userId = "u-42",
            path = "/v1/balance",
            authHeader = CustomBalanceAuthHeader.X_API_KEY,
            remainingPath = "data.remaining",
            usedPath = "data.used",
            totalPath = "data.total",
            divisor = 100.0,
            currency = "JPY",
        )
        val accounts = listOf(
            ConfiguredAccount(
                id = "acc-minimax",
                providerId = "minimax",
                label = "China",
                region = MiniMaxRegion.CN,
                customHost = "https://custom.example.com",
                sortOrder = 0,
                customBalance = customBalance,
            ),
            ConfiguredAccount(
                id = "acc-devin",
                providerId = "devin",
                label = "Work",
                sortOrder = 1,
            ),
        )
        val secrets = mapOf(
            "acc-minimax" to AccountSecret(
                apiKey = "mm-secret-key",
                awsRegion = "ap-northeast-1",
                profileArn = "arn:aws:profile/test",
            ),
            "acc-devin" to AccountSecret(
                apiKey = "devin-key",
                apiServerUrl = "https://devin.internal.example/api",
            ),
        )

        val passphrase = "  untrimmed-passphrase-123  "
        val exportResult = CredentialSyncCodec.exportEncryptedJson(
            accounts = accounts,
            secretsByAccountId = secrets,
            passphrase = passphrase,
            includeRotatingTokens = false,
            exportedAtMs = 1_735_350_000_000L,
        ).getOrThrow()

        assertEquals(2, exportResult.summary.exportedCount)
        assertEquals(0, exportResult.summary.skippedRotatingCount)

        val envelopeObj = Json.parseToJsonElement(exportResult.json).jsonObject
        assertEquals("opentokenusage-credential-sync", envelopeObj["format"]?.jsonPrimitive?.content)
        assertEquals("1", envelopeObj["version"]?.jsonPrimitive?.content)
        assertEquals("PBKDF2-HMAC-SHA256", envelopeObj["kdf"]?.jsonPrimitive?.content)
        assertEquals("210000", envelopeObj["iterations"]?.jsonPrimitive?.content)
        assertEquals("AES-256-GCM", envelopeObj["cipher"]?.jsonPrimitive?.content)

        // Verify raw plaintext JSON uses "apiServerUrl" (NOT "syncBearerToken") and "CN" region string
        val rawPlaintext = decryptRawPlaintext(exportResult.json, passphrase)
        assertTrue(rawPlaintext.contains("\"apiServerUrl\":\"https://devin.internal.example/api\""))
        assertFalse(rawPlaintext.contains("syncBearerToken"))
        assertTrue(rawPlaintext.contains("\"region\":\"CN\""))

        // Verify passphrase is NOT trimmed (trimmed version must fail!)
        val trimmedAttempt = CredentialSyncCodec.decryptPayload(exportResult.json, passphrase.trim())
        assertTrue(trimmedAttempt.isFailure)

        val decrypted = CredentialSyncCodec.decryptPayload(exportResult.json, passphrase).getOrThrow()
        assertEquals(1, decrypted.schemaVersion)
        assertEquals("android", decrypted.sourcePlatform)
        assertEquals(1_735_350_000_000L, decrypted.exportedAtMs)
        assertEquals(2, decrypted.credentials.size)

        val mm = decrypted.credentials.first { it.id == "acc-minimax" }
        assertEquals("CN", mm.region)
        assertEquals("https://custom.example.com", mm.customHost)
        assertEquals("mm-secret-key", mm.apiKey)
        assertEquals("ap-northeast-1", mm.awsRegion)
        assertEquals("arn:aws:profile/test", mm.profileArn)
        assertEquals(customBalance, mm.customBalance)

        val devin = decrypted.credentials.first { it.id == "acc-devin" }
        assertEquals("https://devin.internal.example/api", devin.apiServerUrl)
    }

    @Test
    fun wrongPassphraseAndTamperedEnvelopesFailCleanlyWithoutLeakingPassphrase() {
        val wrongPassphrase = "wrong-secret-passphrase-999"
        val wrongResult = CredentialSyncCodec.decryptPayload(canonicalTestVectorJson, wrongPassphrase)
        assertTrue(wrongResult.isFailure)
        val wrongMessage = wrongResult.exceptionOrNull()?.message.orEmpty()
        assertFalse("Error message must not leak passphrase", wrongMessage.contains(wrongPassphrase))

        // Tampered ciphertext (flip a byte)
        val env = Json.decodeFromString<EncryptedCredentialEnvelope>(canonicalTestVectorJson)
        val ctBytes = Base64.getDecoder().decode(env.ciphertext)
        ctBytes[0] = (ctBytes[0].toInt() xor 0xFF).toByte()
        val tamperedCt = jsonWithoutFieldTampered(
            canonicalTestVectorJson,
            "ciphertext",
            JsonPrimitive(Base64.getEncoder().encodeToString(ctBytes)),
        )
        assertTrue(CredentialSyncCodec.decryptPayload(tamperedCt, canonicalPassphrase).isFailure)

        // Tampered nonce
        val nonceBytes = Base64.getDecoder().decode(env.nonce)
        nonceBytes[0] = (nonceBytes[0].toInt() xor 0x01).toByte()
        val tamperedNonce = jsonWithoutFieldTampered(
            canonicalTestVectorJson,
            "nonce",
            JsonPrimitive(Base64.getEncoder().encodeToString(nonceBytes)),
        )
        assertTrue(CredentialSyncCodec.decryptPayload(tamperedNonce, canonicalPassphrase).isFailure)

        // Tampered iterations
        val tamperedIter = jsonWithoutFieldTampered(canonicalTestVectorJson, "iterations", JsonPrimitive(10_001))
        assertTrue(CredentialSyncCodec.decryptPayload(tamperedIter, canonicalPassphrase).isFailure)

        // Wrong format
        val wrongFormat = jsonWithoutFieldTampered(canonicalTestVectorJson, "format", JsonPrimitive("other-format"))
        assertTrue(CredentialSyncCodec.decryptPayload(wrongFormat, canonicalPassphrase).isFailure)

        // Wrong version
        val wrongVersion = jsonWithoutFieldTampered(canonicalTestVectorJson, "version", JsonPrimitive(2))
        assertTrue(CredentialSyncCodec.decryptPayload(wrongVersion, canonicalPassphrase).isFailure)

        // Iterations below minimum
        val lowIter = jsonWithoutFieldTampered(canonicalTestVectorJson, "iterations", JsonPrimitive(9_999))
        assertTrue(CredentialSyncCodec.decryptPayload(lowIter, canonicalPassphrase).isFailure)

        // Iterations above maximum
        val highIter = jsonWithoutFieldTampered(canonicalTestVectorJson, "iterations", JsonPrimitive(1_000_001))
        assertTrue(CredentialSyncCodec.decryptPayload(highIter, canonicalPassphrase).isFailure)

        // Wrong kdf
        val wrongKdf = jsonWithoutFieldTampered(canonicalTestVectorJson, "kdf", JsonPrimitive("scrypt"))
        assertTrue(CredentialSyncCodec.decryptPayload(wrongKdf, canonicalPassphrase).isFailure)

        // Wrong cipher
        val wrongCipher = jsonWithoutFieldTampered(canonicalTestVectorJson, "cipher", JsonPrimitive("AES-128-GCM"))
        assertTrue(CredentialSyncCodec.decryptPayload(wrongCipher, canonicalPassphrase).isFailure)

        // Short passphrase (< 8 chars) on both decrypt and encrypt
        assertTrue(CredentialSyncCodec.decryptPayload(canonicalTestVectorJson, "1234567").isFailure)
        assertTrue(
            CredentialSyncCodec.encryptPayload(
                payload = CredentialSyncPayload(),
                passphrase = "1234567",
                iterations = 10_000,
            ).isFailure,
        )

        // Oversized input (> 2 MiB)
        val oversized = " ".repeat(EncryptedCredentialEnvelope.MAX_INPUT_BYTES + 1)
        assertTrue(CredentialSyncCodec.decryptPayload(oversized, canonicalPassphrase).isFailure)
    }

    @Test
    fun buildPayloadFiltersRotatingProvidersWithGrokApiKeyException() {
        val accounts = listOf(
            ConfiguredAccount(id = "a-or", providerId = "openrouter", label = "Main", sortOrder = 0),
            ConfiguredAccount(id = "a-claude", providerId = "claude", label = "Claude", sortOrder = 1),
            ConfiguredAccount(id = "a-codex", providerId = "codex", label = "Codex", sortOrder = 2),
            ConfiguredAccount(id = "a-grok-key", providerId = "grok", label = "Cursor Key", sortOrder = 3),
            ConfiguredAccount(id = "a-grok-oauth", providerId = "grok", label = "Grok OAuth", sortOrder = 4),
            ConfiguredAccount(id = "a-empty", providerId = "openrouter", label = "Empty", sortOrder = 5),
        )
        val secrets = mapOf(
            "a-or" to AccountSecret(apiKey = "sk-or-1"),
            "a-claude" to AccountSecret(accessToken = "claude-at", refreshToken = "claude-rt"),
            "a-codex" to AccountSecret(accessToken = "codex-at"),
            "a-grok-key" to AccountSecret(apiKey = "crsr_1234567890", refreshToken = ""),
            "a-grok-oauth" to AccountSecret(apiKey = "crsr_with_rt", refreshToken = "grok-rt"),
            "a-empty" to AccountSecret(),
        )

        val excluded = CredentialSyncCodec.buildPayload(
            accounts = accounts,
            secretsByAccountId = secrets,
            includeRotatingTokens = false,
            exportedAtMs = 1_000L,
        )
        assertEquals(2, excluded.exportedCount)
        assertEquals(3, excluded.skippedRotatingCount)
        assertEquals(listOf("a-or", "a-grok-key"), excluded.payload.credentials.map { it.id })

        val included = CredentialSyncCodec.buildPayload(
            accounts = accounts,
            secretsByAccountId = secrets,
            includeRotatingTokens = true,
            exportedAtMs = 1_000L,
        )
        assertEquals(5, included.exportedCount)
        assertEquals(0, included.skippedRotatingCount)
        assertEquals(
            listOf("a-or", "a-claude", "a-codex", "a-grok-key", "a-grok-oauth"),
            included.payload.credentials.map { it.id },
        )
    }

    @Test
    fun encryptPayloadEnforcesMinEncryptIterationsWhileDecryptKeepsCompatFloor() {
        assertEquals(10_000, EncryptedCredentialEnvelope.MIN_ITERATIONS)
        assertEquals(100_000, EncryptedCredentialEnvelope.MIN_ENCRYPT_ITERATIONS)

        val payload = CredentialSyncPayload(
            schemaVersion = 1,
            credentials = listOf(
                SyncedCredentialEntry(providerId = "openrouter", label = "Main", apiKey = "sk-test"),
            ),
        )
        val passphrase = "long-enough-passphrase"

        // Existing v1 cross-platform test vector (10k iterations) must still decrypt.
        assertTrue(
            CredentialSyncCodec.decryptPayload(canonicalTestVectorJson, canonicalPassphrase).isSuccess,
        )

        // New exports reject anything below MIN_ENCRYPT_ITERATIONS.
        assertTrue(
            CredentialSyncCodec.encryptPayload(payload, passphrase, iterations = 99_999).isFailure,
        )
        assertTrue(
            CredentialSyncCodec.encryptPayload(payload, passphrase, iterations = 10_000).isFailure,
        )

        val encrypted = CredentialSyncCodec.encryptPayload(
            payload = payload,
            passphrase = passphrase,
            iterations = EncryptedCredentialEnvelope.MIN_ENCRYPT_ITERATIONS,
        ).getOrThrow()
        val envelopeObj = Json.parseToJsonElement(encrypted).jsonObject
        assertEquals("100000", envelopeObj["iterations"]?.jsonPrimitive?.content)

        val decrypted = CredentialSyncCodec.decryptPayload(encrypted, passphrase).getOrThrow()
        assertEquals("sk-test", decrypted.credentials.single().apiKey)
    }

    @Test
    fun mergeCredentialsUpdatesRegionForRegionAwareProvidersAndKeepsLegacyBehavior() {
        // CN -> GLOBAL must be applied for minimax and siliconflow, while other providers keep
        // the legacy "CN only" merge behavior for existing accounts.
        val current = listOf(
            ConfiguredAccount(id = "mm-global", providerId = "minimax", label = "MM", region = MiniMaxRegion.CN, sortOrder = 0),
            ConfiguredAccount(id = "sf-global", providerId = "siliconflow", label = "SF", region = MiniMaxRegion.CN, sortOrder = 1),
            ConfiguredAccount(id = "mm-cn", providerId = "minimax", label = "MM2", region = MiniMaxRegion.GLOBAL, sortOrder = 2),
            ConfiguredAccount(id = "mm-unspecified", providerId = "minimax", label = "MM3", region = MiniMaxRegion.CN, sortOrder = 3),
            ConfiguredAccount(id = "or-legacy", providerId = "openrouter", label = "OR", region = MiniMaxRegion.CN, sortOrder = 4),
        )
        val payload = CredentialSyncPayload(
            schemaVersion = 1,
            credentials = listOf(
                SyncedCredentialEntry(id = "mm-global", providerId = "minimax", label = "MM", region = "GLOBAL", apiKey = "sk-mm"),
                SyncedCredentialEntry(id = "sf-global", providerId = "siliconflow", label = "SF", region = "GLOBAL", apiKey = "sk-sf"),
                SyncedCredentialEntry(id = "mm-cn", providerId = "minimax", label = "MM2", region = "cn", apiKey = "sk-mm2"),
                SyncedCredentialEntry(id = "mm-unspecified", providerId = "minimax", label = "MM3", region = " ", apiKey = "sk-mm3"),
                SyncedCredentialEntry(id = "or-legacy", providerId = "openrouter", label = "OR", region = "GLOBAL", apiKey = "sk-or"),
            ),
        )

        val merged = CredentialSyncCodec.mergeCredentials(
            currentAccounts = current,
            payload = payload,
            includeRotatingTokens = false,
        )

        assertEquals(MiniMaxRegion.GLOBAL, merged.accounts.first { it.id == "mm-global" }.region)
        assertEquals(MiniMaxRegion.GLOBAL, merged.accounts.first { it.id == "sf-global" }.region)
        assertEquals(MiniMaxRegion.CN, merged.accounts.first { it.id == "mm-cn" }.region)
        // Blank/unknown region keeps the existing value for region-aware providers.
        assertEquals(MiniMaxRegion.CN, merged.accounts.first { it.id == "mm-unspecified" }.region)
        // Non-region providers keep the legacy behavior (GLOBAL does not overwrite CN).
        assertEquals(MiniMaxRegion.CN, merged.accounts.first { it.id == "or-legacy" }.region)

        // siliconflow CN -> GLOBAL also works when matched by provider+label instead of id.
        val mergedByLabel = CredentialSyncCodec.mergeCredentials(
            currentAccounts = listOf(
                ConfiguredAccount(id = "local-sf", providerId = "siliconflow", label = "Work", region = MiniMaxRegion.CN),
            ),
            payload = CredentialSyncPayload(
                schemaVersion = 1,
                credentials = listOf(
                    SyncedCredentialEntry(id = "remote-sf", providerId = "siliconflow", label = "Work", region = "GLOBAL", apiKey = "sk-sf"),
                ),
            ),
            includeRotatingTokens = false,
        )
        assertEquals(MiniMaxRegion.GLOBAL, mergedByLabel.accounts.single().region)
    }

    @Test
    fun mergeCredentialsMatchesByIdThenProviderLabelAndSkipsUnknownOrRotating() {
        val existingCustomBalance = CustomBalanceConfig(preset = CustomBalancePreset.SUB2API, path = "/quota")
        val current = listOf(
            ConfiguredAccount(
                id = "local-1",
                providerId = "openrouter",
                label = "Primary",
                enabled = false,
                region = MiniMaxRegion.CN,
                customHost = "https://existing.example",
                sortOrder = 0,
                customBalance = existingCustomBalance,
            ),
            ConfiguredAccount(
                id = "local-2",
                providerId = "openrouter",
                label = "Work",
                sortOrder = 1,
            ),
        )
        val payload = CredentialSyncPayload(
            schemaVersion = 1,
            sourcePlatform = "windows",
            credentials = listOf(
                // Match by ID; incoming defaults should preserve local CN region, customHost, customBalance, enabled=false
                SyncedCredentialEntry(
                    id = "local-1",
                    providerId = "openrouter",
                    label = "Primary",
                    region = "GLOBAL",
                    customHost = "",
                    apiKey = "sk-updated-by-id",
                    customBalance = null,
                ),
                // Match by (providerId, label) fallback since ID differs
                SyncedCredentialEntry(
                    id = "win-work-id",
                    providerId = "OPENROUTER",
                    label = " Work ",
                    apiKey = "sk-updated-by-label",
                ),
                // New unmatched account
                SyncedCredentialEntry(
                    id = "win-new-or",
                    providerId = "openrouter",
                    label = "Side",
                    apiKey = "sk-new-side",
                ),
                // Grok API key (non-rotating) -> should be added even when includeRotatingTokens = false
                SyncedCredentialEntry(
                    id = "win-grok-key",
                    providerId = "grok",
                    label = "API",
                    apiKey = "crsr_abc",
                ),
                // Rotating Claude -> should be skipped when includeRotatingTokens = false
                SyncedCredentialEntry(
                    id = "win-claude",
                    providerId = "claude",
                    label = "Claude",
                    accessToken = "at-claude",
                    refreshToken = "rt-claude",
                ),
                // Unknown provider -> should be skipped safely
                SyncedCredentialEntry(
                    id = "win-unknown",
                    providerId = "nonexistent-provider-xyz",
                    label = "Unknown",
                    apiKey = "sk-unknown",
                ),
            ),
        )

        val merged = CredentialSyncCodec.mergeCredentials(
            currentAccounts = current,
            payload = payload,
            includeRotatingTokens = false,
            idGenerator = { "gen-id" },
            nowMs = 999L,
        )

        assertEquals(4, merged.summary.importedCount)
        assertEquals(2, merged.summary.updatedCount)
        assertEquals(2, merged.summary.addedCount)
        assertEquals(1, merged.summary.skippedRotatingCount)
        assertEquals(1, merged.summary.skippedUnsupportedCount)

        // Preserved local IDs and preferences
        val local1 = merged.accounts.first { it.id == "local-1" }
        assertFalse(local1.enabled)
        assertEquals(MiniMaxRegion.CN, local1.region)
        assertEquals("https://existing.example", local1.customHost)
        assertEquals(existingCustomBalance, local1.customBalance)
        assertEquals("sk-updated-by-id", merged.secretsToSave["local-1"]?.apiKey)

        val local2 = merged.accounts.first { it.id == "local-2" }
        assertEquals("Work", local2.label)
        assertEquals("sk-updated-by-label", merged.secretsToSave["local-2"]?.apiKey)
        assertNotEquals("win-work-id", local2.id)

        assertEquals("sk-new-side", merged.secretsToSave["win-new-or"]?.apiKey)
        assertEquals("crsr_abc", merged.secretsToSave["win-grok-key"]?.apiKey)
        assertFalse(merged.secretsToSave.containsKey("win-claude"))
        assertFalse(merged.secretsToSave.containsKey("win-unknown"))
    }
}
