package com.opentokenusage.android

import com.opentokenusage.android.data.repository.persistCredentialSyncImport
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.MiniMaxRegion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class UsageRepositoryCredentialSyncTest {
    private val previousAccounts = listOf(
        ConfiguredAccount(id = "existing-1", providerId = "openrouter", label = "One", sortOrder = 0),
        ConfiguredAccount(
            id = "existing-2",
            providerId = "minimax",
            label = "Two",
            region = MiniMaxRegion.CN,
            sortOrder = 1,
        ),
    )
    private val mergedAccounts = listOf(
        previousAccounts[0].copy(label = "One Updated"),
        previousAccounts[1].copy(label = "Two Updated"),
        ConfiguredAccount(id = "new-3", providerId = "siliconflow", label = "Three", sortOrder = 2),
    )
    private val oldSecrets = mapOf(
        "existing-1" to AccountSecret(apiKey = "old-1"),
        "existing-2" to AccountSecret(apiKey = "old-2"),
    )
    private val newSecrets = mapOf(
        "existing-1" to AccountSecret(apiKey = "new-1"),
        "existing-2" to AccountSecret(apiKey = "new-2"),
        "new-3" to AccountSecret(apiKey = "new-3"),
    )

    @Test
    fun persistCredentialSyncImportRollsBackSecretsAndAccountsWhenSecretSaveFails() = runTest {
        val secrets = oldSecrets.toMutableMap()
        var persisted: List<ConfiguredAccount>? = null
        var memoryAccounts: List<ConfiguredAccount> = previousAccounts
        var attempts = 0

        val result = persistCredentialSyncImport(
            previousAccounts = previousAccounts,
            mergedAccounts = mergedAccounts,
            secretsToSave = newSecrets,
            readSecret = { secrets[it] },
            saveSecret = { accountId, secret ->
                attempts++
                if (attempts == 3) throw IOException("secret write failed")
                secrets[accountId] = secret
            },
            deleteSecret = { secrets.remove(it) },
            saveAccounts = { persisted = it },
            setAccountsInMemory = { memoryAccounts = it },
        )

        assertTrue(result.isFailure)
        assertEquals("secret write failed", result.exceptionOrNull()?.message)
        // Both already-written secrets must be restored to their previous values.
        assertEquals(oldSecrets, secrets)
        assertEquals(previousAccounts, memoryAccounts)
        assertEquals(previousAccounts, persisted)
    }

    @Test
    fun persistCredentialSyncImportRollsBackSecretsAndAccountsWhenSaveAccountsFails() = runTest {
        val secrets = oldSecrets.toMutableMap()
        val deleted = mutableListOf<String>()
        var persisted: List<ConfiguredAccount>? = null
        var memoryAccounts: List<ConfiguredAccount> = previousAccounts

        val result = persistCredentialSyncImport(
            previousAccounts = previousAccounts,
            mergedAccounts = mergedAccounts,
            secretsToSave = newSecrets,
            readSecret = { secrets[it] },
            saveSecret = { accountId, secret -> secrets[accountId] = secret },
            deleteSecret = { accountId ->
                deleted += accountId
                secrets.remove(accountId)
            },
            saveAccounts = { accounts ->
                if (accounts == mergedAccounts) throw IOException("accounts write failed")
                persisted = accounts
            },
            setAccountsInMemory = { memoryAccounts = it },
        )

        assertTrue(result.isFailure)
        assertEquals("accounts write failed", result.exceptionOrNull()?.message)
        // Newly added secret is deleted, overwritten secrets are restored, accounts reverted.
        assertEquals(listOf("new-3"), deleted)
        assertEquals(oldSecrets, secrets)
        assertEquals(previousAccounts, memoryAccounts)
        assertEquals(previousAccounts, persisted)
    }

    @Test
    fun persistCredentialSyncImportRethrowsCancellationAfterRollback() = runTest {
        val secrets = oldSecrets.toMutableMap()
        var persisted: List<ConfiguredAccount>? = null
        var memoryAccounts: List<ConfiguredAccount> = previousAccounts
        var attempts = 0

        try {
            persistCredentialSyncImport(
                previousAccounts = previousAccounts,
                mergedAccounts = mergedAccounts,
                secretsToSave = newSecrets,
                readSecret = { secrets[it] },
                saveSecret = { accountId, secret ->
                    attempts++
                    if (attempts == 2) throw CancellationException("cancelled mid-import")
                    secrets[accountId] = secret
                },
                deleteSecret = { secrets.remove(it) },
                saveAccounts = { persisted = it },
                setAccountsInMemory = { memoryAccounts = it },
            )
            fail("Expected CancellationException to be rethrown")
        } catch (e: CancellationException) {
            assertEquals("cancelled mid-import", e.message)
        }

        assertEquals(oldSecrets, secrets)
        assertEquals(previousAccounts, memoryAccounts)
        assertEquals(previousAccounts, persisted)
    }

    @Test
    fun persistCredentialSyncImportWritesSecretsAndAccountsOnSuccess() = runTest {
        val secrets = oldSecrets.toMutableMap()
        val deleted = mutableListOf<String>()
        var persisted: List<ConfiguredAccount>? = null
        var memoryAccounts: List<ConfiguredAccount> = previousAccounts

        val result = persistCredentialSyncImport(
            previousAccounts = previousAccounts,
            mergedAccounts = mergedAccounts,
            secretsToSave = newSecrets,
            readSecret = { secrets[it] },
            saveSecret = { accountId, secret -> secrets[accountId] = secret },
            deleteSecret = { accountId ->
                deleted += accountId
                secrets.remove(accountId)
            },
            saveAccounts = { persisted = it },
            setAccountsInMemory = { memoryAccounts = it },
        )

        assertTrue(result.isSuccess)
        assertEquals(newSecrets, secrets)
        assertEquals(mergedAccounts, memoryAccounts)
        assertEquals(mergedAccounts, persisted)
        assertTrue(deleted.isEmpty())
    }
}
