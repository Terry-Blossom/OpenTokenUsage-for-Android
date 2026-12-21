package com.opentokenusage.android

import com.opentokenusage.android.data.network.clients.CustomBalanceClient
import com.opentokenusage.android.data.network.clients.OllamaClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Issue #22: verifies network security config, backup exclusions and manifest wiring. */
class SecurityConfigResourcesTest {
    private fun resolve(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("app/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath (cwd=${File("").absolutePath})")
    }

    private fun elementChildrenByName(parent: Element, tag: String): List<Element> {
        val nodes = parent.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test
    fun networkSecurityConfigDisablesCleartextExceptLoopback() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resolve("src/main/res/xml/network_security_config.xml"))
        val root = doc.documentElement
        assertEquals("network-security-config", root.tagName)

        val baseConfigs = elementChildrenByName(root, "base-config")
        assertEquals(1, baseConfigs.size)
        assertEquals("false", baseConfigs.single().getAttribute("cleartextTrafficPermitted"))

        val domainConfigs = elementChildrenByName(root, "domain-config")
        assertEquals(1, domainConfigs.size)
        val domainConfig = domainConfigs.single()
        assertEquals("true", domainConfig.getAttribute("cleartextTrafficPermitted"))
        val domains = elementChildrenByName(domainConfig, "domain")
            .map { it.textContent.trim() }
            .toSet()
        assertEquals(setOf("localhost", "127.0.0.1"), domains)
    }

    @Test
    fun cleartextLoopbackAllowlistMatchesNetworkSecurityConfigDomains() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resolve("src/main/res/xml/network_security_config.xml"))
        val domains = elementChildrenByName(doc.documentElement, "domain-config")
            .flatMap { elementChildrenByName(it, "domain") }
            .map { it.textContent.trim() }
            .toSet()
        assertEquals(setOf("localhost", "127.0.0.1"), domains)
        for (domain in domains) {
            assertTrue("CustomBalanceClient must allow NSC domain $domain", CustomBalanceClient.isLoopbackHost(domain))
            assertTrue("OllamaClient must allow NSC domain $domain", OllamaClient.isLoopbackHost(domain))
        }
        val nonAllowedLoopbackish = listOf("127.0.0.2", "127.255.255.254", "::1", "localhost.")
        for (host in nonAllowedLoopbackish) {
            assertFalse("CustomBalanceClient must reject $host", CustomBalanceClient.isLoopbackHost(host))
            assertFalse("OllamaClient must reject $host", OllamaClient.isLoopbackHost(host))
        }
    }

    @Test
    fun dataExtractionRulesExcludeSecretsAndOtuStoreFromBackupAndTransfer() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(resolve("src/main/res/xml/data_extraction_rules.xml"))
        val root = doc.documentElement
        assertEquals("data-extraction-rules", root.tagName)

        val expectedExclusions = setOf(
            "sharedpref" to "open_token_usage_secrets_enc.xml",
            "file" to "otu_store/",
        )
        for (sectionName in listOf("cloud-backup", "device-transfer")) {
            val sections = elementChildrenByName(root, sectionName)
            assertEquals("Expected exactly one <$sectionName>", 1, sections.size)
            val exclusions = elementChildrenByName(sections.single(), "exclude")
                .map { it.getAttribute("domain") to it.getAttribute("path") }
                .toSet()
            assertTrue(
                "<$sectionName> must exclude $expectedExclusions, got $exclusions",
                exclusions.containsAll(expectedExclusions),
            )
        }
    }

    @Test
    fun manifestWiresDataExtractionRulesAndKeepsBackupDisabled() {
        val manifest = resolve("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""))
        assertTrue(manifest.contains("""android:allowBackup="false""""))
        assertTrue(manifest.contains("""android:networkSecurityConfig="@xml/network_security_config""""))
    }
}
