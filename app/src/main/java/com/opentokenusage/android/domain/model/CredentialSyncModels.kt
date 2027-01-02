package com.opentokenusage.android.domain.model

import kotlinx.serialization.Serializable

/**
 * Outer JSON envelope for `.otubak` v1 passphrase-encrypted credential sync files.
 * Shared across Android and Windows OpenTokenUsage.
 */
@Serializable
data class EncryptedCredentialEnvelope(
    val format: String = FORMAT,
    val version: Int = CURRENT_VERSION,
    val kdf: String = KDF_PBKDF2_SHA256,
    val iterations: Int = DEFAULT_ITERATIONS,
    val cipher: String = CIPHER_AES_256_GCM,
    val salt: String,
    val nonce: String,
    val ciphertext: String,
) {
    companion object {
        const val FORMAT = "opentokenusage-credential-sync"
        const val CURRENT_VERSION = 1
        const val KDF_PBKDF2_SHA256 = "PBKDF2-HMAC-SHA256"
        const val CIPHER_AES_256_GCM = "AES-256-GCM"
        const val DEFAULT_ITERATIONS = 210_000
        /** Decryption compatibility floor for existing v1 cross-platform test vectors. */
        const val MIN_ITERATIONS = 10_000
        /** Minimum iteration count accepted for newly encrypted v1 envelopes. */
        const val MIN_ENCRYPT_ITERATIONS = 100_000
        const val MAX_ITERATIONS = 1_000_000
        const val SALT_BYTES = 16
        const val NONCE_BYTES = 12
        const val KEY_BITS = 256
        const val GCM_TAG_BITS = 128
        const val GCM_TAG_BYTES = 16
        // v1 keeps a fixed AAD for cross-platform compatibility. Design note for format v2+:
        // bind the full canonical envelope header (format/version/kdf/iterations/cipher plus
        // salt/nonce) into the AAD so header fields cannot be swapped independently of the tag.
        const val AAD = "opentokenusage-credential-sync:v1"
        const val MAX_INPUT_BYTES = 2 * 1024 * 1024
        const val MIN_PASSPHRASE_LENGTH = 8
    }
}

/**
 * Single credential entry inside the encrypted `.otubak` payload.
 * Uses `apiServerUrl` directly (not AccountSecret's internal `syncBearerToken` serial name)
 * and string `region` ("GLOBAL" / "CN") for cross-platform compatibility.
 */
@Serializable
data class SyncedCredentialEntry(
    val id: String = "",
    val providerId: String,
    val label: String = "",
    val region: String = "GLOBAL",
    val customHost: String = "",
    val apiKey: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long? = null,
    val accountId: String = "",
    val sessionCookie: String = "",
    val profileArn: String = "",
    val awsRegion: String = "us-east-1",
    val apiServerUrl: String = "",
    val customBalance: CustomBalanceConfig? = null,
)

/**
 * Inner plaintext JSON payload encrypted inside [EncryptedCredentialEnvelope].
 */
@Serializable
data class CredentialSyncPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtMs: Long = 0L,
    val sourcePlatform: String = SOURCE_PLATFORM_ANDROID,
    val includeRotatingTokens: Boolean = false,
    val credentials: List<SyncedCredentialEntry> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val SOURCE_PLATFORM_ANDROID = "android"
    }
}

data class CredentialSyncBuildResult(
    val payload: CredentialSyncPayload,
    val exportedCount: Int,
    val skippedRotatingCount: Int,
)

data class CredentialSyncExportSummary(
    val exportedCount: Int,
    val skippedRotatingCount: Int,
)

data class CredentialSyncExportResult(
    val json: String,
    val summary: CredentialSyncExportSummary,
)

data class CredentialSyncImportSummary(
    val importedCount: Int,
    val updatedCount: Int,
    val addedCount: Int,
    val skippedRotatingCount: Int,
    val skippedUnsupportedCount: Int,
)
