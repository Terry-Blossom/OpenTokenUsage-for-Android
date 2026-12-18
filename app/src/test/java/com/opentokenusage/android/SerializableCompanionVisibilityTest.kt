package com.opentokenusage.android

import com.opentokenusage.android.domain.model.AccountAlertThresholds
import com.opentokenusage.android.domain.model.AccountSecret
import com.opentokenusage.android.domain.model.AppSettings
import com.opentokenusage.android.domain.model.AppThemeMode
import com.opentokenusage.android.domain.model.ConfiguredAccount
import com.opentokenusage.android.domain.model.CustomBalanceAuthHeader
import com.opentokenusage.android.domain.model.CustomBalanceConfig
import com.opentokenusage.android.domain.model.CustomBalancePreset
import com.opentokenusage.android.domain.model.ExportedAccount
import com.opentokenusage.android.domain.model.MetricFormat
import com.opentokenusage.android.domain.model.MetricLine
import com.opentokenusage.android.domain.model.MiniMaxRegion
import com.opentokenusage.android.domain.model.ProviderId
import com.opentokenusage.android.domain.model.ProviderServiceStatus
import com.opentokenusage.android.domain.model.ProviderSnapshot
import com.opentokenusage.android.domain.model.RefreshIntervalOption
import com.opentokenusage.android.domain.model.ResetCreditItem
import com.opentokenusage.android.domain.model.ResetTimerMode
import com.opentokenusage.android.domain.model.SettingsBackupPayload
import com.opentokenusage.android.domain.model.UsageDisplayMode
import com.opentokenusage.android.domain.model.UsageHistoryEntry
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.jar.JarFile

/**
 * Regression test for the v0.3.10 hotfix.
 *
 * kotlinx.serialization generates `serializer()` on a `@Serializable` class's companion object.
 * If that companion is declared `private companion object`, Kotlin emits a `private static final
 * Companion` field on the class. Because `proguard-rules.pro` keeps
 * `com.opentokenusage.android.domain.model.**` with all members for the R8 release build, the
 * field stays private there and `LocalAppStores.saveSnapshots` / `loadSnapshots` (another package)
 * crashes on Android with:
 *
 *   java.lang.IllegalAccessError: Field '...ProviderSnapshot.Companion' is inaccessible
 *
 * These tests guard that every `domain.model` class that has a `Companion` field keeps it public.
 */
class SerializableCompanionVisibilityTest {

    private fun companionField(clazz: Class<*>): java.lang.reflect.Field? =
        runCatching { clazz.getDeclaredField("Companion") }.getOrNull()

    private fun assertCompanionIsPublicIfPresent(clazz: Class<*>) {
        val field = companionField(clazz) ?: return // Many model classes legitimately have no companion object.
        assertTrue(
            "${clazz.name}.Companion must be public (was ${Modifier.toString(field.modifiers)}); " +
                "a non-public Companion field breaks kotlinx.serialization access after R8 minification",
            Modifier.isPublic(field.modifiers),
        )
    }

    @Test
    fun providerSnapshotCompanionFieldIsPublic() {
        val field = ProviderSnapshot::class.java.getDeclaredField("Companion")
        assertTrue(
            "ProviderSnapshot.Companion must be public, was ${Modifier.toString(field.modifiers)}",
            Modifier.isPublic(field.modifiers),
        )
    }

    @Test
    fun listedSerializableDomainModelClassesHaveNoNonPublicCompanionField() {
        val classes = listOf(
            // Metric / snapshot models.
            ProviderSnapshot::class.java,
            MetricLine::class.java,
            MetricLine.Progress::class.java,
            MetricLine.Text::class.java,
            MetricLine.Badge::class.java,
            MetricLine.BarChart::class.java,
            MetricLine.ResetCredit::class.java,
            ResetCreditItem::class.java,
            MetricFormat::class.java,
            MetricFormat.Percent::class.java,
            MetricFormat.Dollars::class.java,
            MetricFormat.Count::class.java,
            // Persisted settings / account / history models.
            AppSettings::class.java,
            AccountAlertThresholds::class.java,
            ConfiguredAccount::class.java,
            AccountSecret::class.java,
            UsageHistoryEntry::class.java,
            ProviderServiceStatus::class.java,
            // Supporting serializable models in the same package.
            ProviderId::class.java,
            MiniMaxRegion::class.java,
            CustomBalancePreset::class.java,
            CustomBalanceAuthHeader::class.java,
            CustomBalanceConfig::class.java,
            RefreshIntervalOption::class.java,
            UsageDisplayMode::class.java,
            ResetTimerMode::class.java,
            AppThemeMode::class.java,
            ExportedAccount::class.java,
            SettingsBackupPayload::class.java,
        )
        for (clazz in classes) {
            assertCompanionIsPublicIfPresent(clazz)
        }
    }

    /**
     * Enumerates the binary names of every compiled class in `com.opentokenusage.android.domain.model`
     * from the exact artifact (classes directory or classes jar) that defines [ProviderSnapshot].
     * A plain `classLoader.getResource(".../domain/model")` can resolve to an empty merged
     * `java_res` directory that only carries package placeholders, so resolve via code source.
     */
    private fun domainModelClassNames(): List<String> {
        val packageName = "com.opentokenusage.android.domain.model"
        val packagePath = packageName.replace('.', '/')
        val location = ProviderSnapshot::class.java.protectionDomain?.codeSource?.location
        assertTrue(
            "ProviderSnapshot has no local code source location to enumerate domain.model classes from",
            location != null && location.protocol == "file",
        )
        val source = File(location!!.toURI())
        val names = linkedSetOf<String>()
        if (source.isDirectory) {
            val dir = File(source, packagePath)
            assertTrue("Expected domain.model classes directory at $dir", dir.isDirectory)
            dir.listFiles { file -> file.isFile && file.name.endsWith(".class") }.orEmpty().forEach { file ->
                names += "$packageName.${file.name.removeSuffix(".class")}"
            }
        } else {
            assertTrue("Expected a compiled classes jar at $source", source.isFile)
            JarFile(source).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val entryName = entry.name
                    if (entry.isDirectory || !entryName.startsWith("$packagePath/") || !entryName.endsWith(".class")) {
                        continue
                    }
                    val relative = entryName.removePrefix("$packagePath/").removeSuffix(".class")
                    if ('/' !in relative) {
                        names += "$packageName.$relative"
                    }
                }
            }
        }
        return names.toList()
    }

    @Test
    fun allDomainModelClassesWithCompanionFieldHavePublicCompanion() {
        val loader = ProviderSnapshot::class.java.classLoader
            ?: error("ProviderSnapshot has no classloader")
        val classNames = domainModelClassNames()
        assertTrue(
            "Expected to enumerate domain.model compiled classes, found ${classNames.size}: $classNames",
            classNames.size >= 10,
        )
        assertTrue(
            "Enumerated domain.model classes must include ProviderSnapshot: $classNames",
            "com.opentokenusage.android.domain.model.ProviderSnapshot" in classNames,
        )

        var inspected = 0
        var withCompanion = 0
        val violations = mutableListOf<String>()
        for (className in classNames) {
            val loaded = runCatching { Class.forName(className, false, loader) }.getOrNull() ?: continue
            val pending = ArrayDeque<Class<*>>()
            pending.add(loaded)
            while (pending.isNotEmpty()) {
                val clazz = pending.removeFirst()
                inspected++
                val field = companionField(clazz)
                if (field != null) {
                    withCompanion++
                    if (!Modifier.isPublic(field.modifiers)) {
                        violations += "${clazz.name}.Companion is ${Modifier.toString(field.modifiers)}"
                    }
                }
                pending.addAll(clazz.declaredClasses)
            }
        }

        assertTrue("Expected to inspect many domain.model classes, inspected=$inspected", inspected >= 10)
        assertTrue("Expected at least one Companion field in domain.model, found $withCompanion", withCompanion >= 1)
        assertTrue(
            "Non-public Companion field(s) found in domain.model: ${violations.joinToString()}",
            violations.isEmpty(),
        )
    }
}
