package com.opentokenusage.android

import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.update.MAX_UPDATE_REDIRECTS
import com.opentokenusage.android.data.update.expectedSha256For
import com.opentokenusage.android.data.update.executeAllowedUpdateRequest
import com.opentokenusage.android.data.update.fetchLatestRelease
import com.opentokenusage.android.data.update.isAllowedUpdateUrl
import com.opentokenusage.android.data.update.isValidUpdateVersionName
import com.opentokenusage.android.data.update.parseSha256Sums
import com.opentokenusage.android.data.update.resolveAllowedUpdateRedirect
import com.opentokenusage.android.data.update.resolveApkDestination
import com.opentokenusage.android.data.update.resolveUpdateRedirectUrl
import com.opentokenusage.android.data.update.sha256Hex
import com.opentokenusage.android.data.update.sha256HexMatches
import com.opentokenusage.android.data.update.signingCertificateDigests
import com.opentokenusage.android.data.update.signingDigestsMatch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Issue #22 hardening tests for [com.opentokenusage.android.data.update.AppUpdater]. */
class AppUpdaterSecurityTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- URL allowlist ---

    @Test
    fun allowsOnlyHttpsGithubReleaseHosts() {
        assertTrue(
            isAllowedUpdateUrl(
                "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
            ),
        )
        assertTrue(isAllowedUpdateUrl("https://objects.githubusercontent.com/github-production-release-asset-2e65be/123"))
        assertTrue(isAllowedUpdateUrl("https://release-assets.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(isAllowedUpdateUrl("https://github-releases.githubusercontent.com/github-production-release-asset/123"))
        assertTrue(isAllowedUpdateUrl("https://GITHUB.COM/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk"))
    }

    @Test
    fun rejectsInsecureOrNonAllowlistedUpdateUrls() {
        val rejected = listOf(
            "",
            "   ",
            "github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
            "http://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
            "http://objects.githubusercontent.com/file.apk",
            "https://example.com/OpenTokenUsage-0.3.13.apk",
            "https://github.com@evil.com/OpenTokenUsage-0.3.13.apk",
            "https://user:pass@github.com/OpenTokenUsage-0.3.13.apk",
            "https://github.com:8443/OpenTokenUsage-0.3.13.apk",
            "https://evil.com/github.com/OpenTokenUsage-0.3.13.apk",
            "https://github.com.evil.com/OpenTokenUsage-0.3.13.apk",
            "https://objects.githubusercontent.com.evil.com/file.apk",
            "https://notgithub.com/file.apk",
            "javascript:alert(1)",
            "file:///tmp/OpenTokenUsage-0.3.13.apk",
        )
        for (url in rejected) {
            assertFalse("Expected rejection for '$url'", isAllowedUpdateUrl(url))
        }
    }

    // --- versionName + destination path ---

    @Test
    fun validatesUpdateVersionNames() {
        assertTrue(isValidUpdateVersionName("0.3.13"))
        assertTrue(isValidUpdateVersionName("0.3.13-beta.1"))
        assertTrue(isValidUpdateVersionName("v1.2.3_rc-1"))
        assertFalse(isValidUpdateVersionName(""))
        assertFalse(isValidUpdateVersionName("   "))
        assertFalse(isValidUpdateVersionName("."))
        assertFalse(isValidUpdateVersionName(".."))
        assertFalse(isValidUpdateVersionName("0.3..13"))
        assertFalse(isValidUpdateVersionName("../evil"))
        assertFalse(isValidUpdateVersionName("0.3/13"))
        assertFalse(isValidUpdateVersionName("0.3\\13"))
        assertFalse(isValidUpdateVersionName("0.3.13 beta"))
        assertFalse(isValidUpdateVersionName("a".repeat(65)))
    }

    @Test
    fun resolvesApkDestinationOnlyInsideCacheDirectory() {
        val dir = File(tempFolder.root, "updates").apply { mkdirs() }
        val resolved = resolveApkDestination(dir, "0.3.13")
        assertEquals(File(dir.canonicalFile, "OpenTokenUsage-0.3.13.apk").canonicalFile, resolved)
        assertTrue(resolved.canonicalPath.startsWith(dir.canonicalFile.path + File.separator))

        for (bad in listOf("", "..", "../evil", "../../etc/passwd", "0.3/13", "0.3\\13", "x".repeat(65))) {
            try {
                resolveApkDestination(dir, bad)
                fail("Expected rejection for versionName '$bad'")
            } catch (_: IOException) {
                // expected
            }
        }
    }

    // --- SHA256SUMS.txt parsing and matching ---

    @Test
    fun parsesSha256SumsBothFormatsAndNormalizesCase() {
        val hash1 = "a".repeat(64)
        val hash2 = "B".repeat(64)
        val text = """
            # generated by release workflow
            $hash1  OpenTokenUsage-0.3.13.apk
            $hash2 *OpenTokenUsage-0.3.12.apk

            not a checksum line
            1234  short.apk
        """.trimIndent()

        val parsed = parseSha256Sums(text)
        assertEquals(hash1, parsed["OpenTokenUsage-0.3.13.apk"])
        assertEquals(hash2.lowercase(), parsed["OpenTokenUsage-0.3.12.apk"])
        assertNull(parsed["short.apk"])
        assertEquals(hash1, expectedSha256For(text, "OpenTokenUsage-0.3.13.apk"))
        assertEquals(hash2.lowercase(), expectedSha256For(text, "OpenTokenUsage-0.3.12.apk"))
        assertNull(expectedSha256For(text, "OpenTokenUsage-0.3.99.apk"))
        assertEquals(hash1, expectedSha256For("$hash1  ./OpenTokenUsage-0.3.13.apk\n", "OpenTokenUsage-0.3.13.apk"))
    }

    @Test
    fun rejectsMissingMalformedOrConflictingChecksumEntries() {
        val h1 = "1".repeat(64)
        val h2 = "2".repeat(64)
        assertNull(expectedSha256For("", "app.apk"))
        assertNull(expectedSha256For("$h1  other.apk\n", "app.apk"))
        assertNull(expectedSha256For("abc123  app.apk\n", "app.apk"))
        assertNull(expectedSha256For("$h1  app.apk\n$h2  app.apk\n", "app.apk"))
        // Same filename with identical duplicate hash is still unambiguous.
        assertEquals(h2, expectedSha256For("$h2  app.apk\n$h2  app.apk\n", "app.apk"))
    }

    @Test
    fun computesAndComparesSha256Hex() {
        val emptyHash = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        assertEquals(emptyHash, sha256Hex(ByteArray(0)))
        assertTrue(sha256HexMatches(emptyHash, emptyHash.uppercase()))
        assertTrue(sha256HexMatches(emptyHash.uppercase(), emptyHash))
        assertFalse(sha256HexMatches("0".repeat(64), emptyHash))
        assertFalse(sha256HexMatches("", emptyHash))
        assertFalse(sha256HexMatches(emptyHash, ""))

        val file = tempFolder.newFile("payload.bin").apply { writeBytes(ByteArray(0)) }
        assertEquals(emptyHash, sha256Hex(file))
        assertTrue(sha256HexMatches(sha256Hex(file), emptyHash))
    }

    // --- Signing certificate digest comparison ---

    @Test
    fun comparesSigningCertificateDigestSets() {
        val certA = "certificate-a".toByteArray()
        val certB = "certificate-b".toByteArray()
        val digestA = sha256Hex(certA)
        val digestB = sha256Hex(certB)

        assertEquals(setOf(digestA), signingCertificateDigests(listOf(certA)))
        assertEquals(setOf(digestA, digestB), signingCertificateDigests(listOf(certA, certB)))

        assertTrue(signingDigestsMatch(setOf(digestA), setOf(digestA.uppercase())))
        assertFalse(signingDigestsMatch(setOf(digestA), setOf(digestB)))
        assertFalse(signingDigestsMatch(emptySet(), setOf(digestA)))
        assertFalse(signingDigestsMatch(setOf(digestA), emptySet()))
        assertFalse(signingDigestsMatch(emptySet(), emptySet()))
        assertTrue(signingDigestsMatch(setOf(digestA, digestB), setOf(digestA, digestB)))
        assertFalse(signingDigestsMatch(setOf(digestA, digestB), setOf(digestA)))
        assertFalse(signingDigestsMatch(setOf(digestA), setOf(digestA, digestB)))
    }

    // --- Redirect host validation for asset downloads ---

    @Test
    fun resolvesRedirectsOnlyToAllowedHttpsUpdateHosts() {
        val base =
            "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk"
        assertEquals(
            "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.14/OpenTokenUsage-0.3.14.apk",
            resolveAllowedUpdateRedirect(base, "../v0.3.14/OpenTokenUsage-0.3.14.apk", "更新 APK"),
        )
        assertEquals(
            "https://github.com/other/path.apk",
            resolveAllowedUpdateRedirect(base, "/other/path.apk", "更新 APK"),
        )
        assertEquals(
            "https://objects.githubusercontent.com/github-production-release-asset-2e65be/123",
            resolveAllowedUpdateRedirect(
                base,
                "https://objects.githubusercontent.com/github-production-release-asset-2e65be/123",
                "更新 APK",
            ),
        )

        val rejectedLocations = listOf<String?>(
            "https://evil.example/OpenTokenUsage-0.3.13.apk",
            "http://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
            "http://objects.githubusercontent.com/file.apk",
            "//evil.example/OpenTokenUsage-0.3.13.apk",
            "https://github.com@evil.com/OpenTokenUsage-0.3.13.apk",
            "https://github.com:8443/OpenTokenUsage-0.3.13.apk",
            "https://github.com.evil.com/OpenTokenUsage-0.3.13.apk",
            "javascript:alert(1)",
            "file:///tmp/OpenTokenUsage-0.3.13.apk",
            "",
            "   ",
            null,
        )
        for (location in rejectedLocations) {
            try {
                resolveAllowedUpdateRedirect(base, location, "SHA256SUMS.txt")
                fail("Expected redirect rejection for '$location'")
            } catch (e: IOException) {
                assertEquals(
                    ProviderStrings.JAPANESE_FALLBACK.get(R.string.update_error_url_not_allowed_format, "SHA256SUMS.txt"),
                    e.message,
                )
            }
        }

        assertNull(resolveUpdateRedirectUrl(base, null))
        assertNull(resolveUpdateRedirectUrl(base, ""))
        assertNull(resolveUpdateRedirectUrl("not a url", "/x"))
    }

    private fun mockServerClient(server: MockWebServer): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            val original = chain.request()
            val base = server.url("/")
            val rewritten = original.newBuilder()
                .url(
                    original.url.newBuilder()
                        .scheme(base.scheme)
                        .host(base.host)
                        .port(base.port)
                        .build(),
                )
                .build()
            chain.proceed(rewritten).newBuilder().request(original).build()
        }.build()

    @Test
    fun rejectsDisallowedRedirectsWithoutIssuingAnotherRequest() = runTest {
        val initialUrl =
            "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk"
        val badLocations = listOf(
            "https://evil.example/OpenTokenUsage-0.3.13.apk",
            "http://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
            "http://192.168.1.10/OpenTokenUsage-0.3.13.apk",
        )
        for (location in badLocations) {
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", location))
                val client = mockServerClient(server)
                try {
                    executeAllowedUpdateRequest(
                        httpClient = client,
                        initialUrl = initialUrl,
                        label = "更新 APK",
                        buildRequest = { url -> Request.Builder().url(url).build() },
                    ) { it.code }
                    fail("Expected redirect rejection for '$location'")
                } catch (e: IOException) {
                    assertEquals(
                        ProviderStrings.JAPANESE_FALLBACK.get(R.string.update_error_url_not_allowed_format, "更新 APK"),
                        e.message,
                    )
                }
                assertEquals("Redirect to '$location' must not be followed", 1, server.requestCount)
            } finally {
                server.shutdown()
            }
        }
    }

    @Test
    fun followsRedirectsBetweenAllowlistedHttpsHosts() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "https://objects.githubusercontent.com/github-production-release-asset/123"),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            val client = mockServerClient(server)
            val code = executeAllowedUpdateRequest(
                httpClient = client,
                initialUrl = "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
                label = "SHA256SUMS.txt",
                buildRequest = { url -> Request.Builder().url(url).build() },
            ) { it.code }
            assertEquals(200, code)
            assertEquals(2, server.requestCount)
            assertEquals(
                "/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
                server.takeRequest().path,
            )
            assertEquals(
                "/github-production-release-asset/123",
                server.takeRequest().path,
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun boundsTheNumberOfRedirectHops() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            repeat(MAX_UPDATE_REDIRECTS + 2) {
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/loop"))
            }
            val client = mockServerClient(server)
            try {
                executeAllowedUpdateRequest(
                    httpClient = client,
                    initialUrl = "https://github.com/start",
                    label = "SHA256SUMS.txt",
                    buildRequest = { url -> Request.Builder().url(url).build() },
                ) { it.code }
                fail("Expected too-many-redirects error")
            } catch (e: IOException) {
                assertEquals(
                    ProviderStrings.JAPANESE_FALLBACK.get(R.string.update_error_too_many_redirects),
                    e.message,
                )
            }
            assertEquals(MAX_UPDATE_REDIRECTS + 1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    // --- Release metadata URL/checksum requirements ---

    private fun releaseJson(apkUrl: String, checksumsUrl: String?): String {
        val apkAsset =
            "{\"name\":\"OpenTokenUsage-0.3.13.apk\",\"browser_download_url\":\"$apkUrl\",\"size\":2048}"
        val sumsAsset = if (checksumsUrl != null) {
            ",{\"name\":\"SHA256SUMS.txt\",\"browser_download_url\":\"$checksumsUrl\",\"size\":128}"
        } else {
            ""
        }
        return "{\"tag_name\":\"v0.3.13\",\"body\":\"notes\",\"assets\":[$apkAsset$sumsAsset]}"
    }

    @Test
    fun fetchLatestReleaseRejectsNonAllowedOrInsecureApkUrls() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val badUrls = listOf(
                "http://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
                "https://example.com/OpenTokenUsage-0.3.13.apk",
                "https://github.com@evil.com/OpenTokenUsage-0.3.13.apk",
                "https://github.com:8443/OpenTokenUsage-0.3.13.apk",
            )
            for (bad in badUrls) {
                server.enqueue(
                    MockResponse().setResponseCode(200).setBody(
                        releaseJson(bad, "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/SHA256SUMS.txt"),
                    ),
                )
                try {
                    fetchLatestRelease(
                        httpClient = OkHttpClient(),
                        releaseUrl = server.url("/releases/latest").toString(),
                        currentVersion = "0.3.12",
                    )
                    fail("Expected rejection for apkUrl '$bad'")
                } catch (_: IOException) {
                    // expected
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchLatestReleaseRequiresChecksumsAsset() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    releaseJson(
                        "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
                        checksumsUrl = null,
                    ),
                ),
            )
            try {
                fetchLatestRelease(
                    httpClient = OkHttpClient(),
                    releaseUrl = server.url("/releases/latest").toString(),
                    currentVersion = "0.3.12",
                )
                fail("Expected IOException when SHA256SUMS.txt is missing")
            } catch (_: IOException) {
                // expected
            }

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    releaseJson(
                        "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk",
                        checksumsUrl = "http://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/SHA256SUMS.txt",
                    ),
                ),
            )
            try {
                fetchLatestRelease(
                    httpClient = OkHttpClient(),
                    releaseUrl = server.url("/releases/latest").toString(),
                    currentVersion = "0.3.12",
                )
                fail("Expected IOException when checksums URL is not https")
            } catch (_: IOException) {
                // expected
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchLatestReleaseRejectsUnsafeVersionName() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"tag_name":"v0.3.13/../../evil","body":"notes","assets":[{"name":"OpenTokenUsage-x.apk","browser_download_url":"https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk","size":2048},{"name":"SHA256SUMS.txt","browser_download_url":"https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/SHA256SUMS.txt","size":128}]}""",
                ),
            )
            try {
                fetchLatestRelease(
                    httpClient = OkHttpClient(),
                    releaseUrl = server.url("/releases/latest").toString(),
                    currentVersion = "0.3.12",
                )
                fail("Expected IOException for an unsafe version tag")
            } catch (_: IOException) {
                // expected
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetchLatestReleaseReturnsChecksumsUrlForValidGithubRelease() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val apkUrl =
                "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/OpenTokenUsage-0.3.13.apk"
            val sumsUrl =
                "https://github.com/Terry-Blossom/OpenTokenUsage-for-Android/releases/download/v0.3.13/SHA256SUMS.txt"
            server.enqueue(MockResponse().setResponseCode(200).setBody(releaseJson(apkUrl, sumsUrl)))
            val update = fetchLatestRelease(
                httpClient = OkHttpClient(),
                releaseUrl = server.url("/releases/latest").toString(),
                currentVersion = "0.3.12",
            )
            assertNotNull(update)
            assertEquals("0.3.13", update!!.versionName)
            assertEquals(apkUrl, update.apkUrl)
            assertEquals(sumsUrl, update.checksumsUrl)
            assertEquals(2048L, update.apkSizeBytes)
        } finally {
            server.shutdown()
        }
    }
}
