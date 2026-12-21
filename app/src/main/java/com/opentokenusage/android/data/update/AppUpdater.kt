package com.opentokenusage.android.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.opentokenusage.android.BuildConfig
import com.opentokenusage.android.R
import com.opentokenusage.android.data.network.ProviderHttpSupport
import com.opentokenusage.android.data.network.ProviderStrings
import com.opentokenusage.android.data.network.awaitResponse
import com.opentokenusage.android.data.network.readBodyTextLimited
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

data class AvailableUpdate(
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val checksumsUrl: String = "",
)

/**
 * Checks GitHub Releases for a newer build, downloads the attached APK and verifies it before
 * handing it to [ApkInstaller]. Installation itself is delegated to [ApkInstaller] so the caller
 * controls the unknown-sources permission flow.
 */
class AppUpdater(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val latestReleaseUrl: String = LATEST_RELEASE_URL,
    private val strings: ProviderStrings = ProviderStrings.from(context),
) {
    suspend fun checkForUpdate(): Result<AvailableUpdate?> = withContext(Dispatchers.IO) {
        try {
            Result.success(fetchLatest())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadApk(
        update: AvailableUpdate,
        onProgress: (Float) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            Result.success(fetchApk(update, onProgress))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(e)
        }
    }

    private suspend fun fetchLatest(): AvailableUpdate? = fetchLatestRelease(
        httpClient = httpClient,
        releaseUrl = latestReleaseUrl,
        currentVersion = BuildConfig.VERSION_NAME,
        strings = strings,
    )

    private suspend fun fetchApk(update: AvailableUpdate, onProgress: (Float) -> Unit): File {
        requireAllowedUpdateUrl(update.apkUrl, strings.get(R.string.update_label_apk), strings)
        val checksumsUrl = update.checksumsUrl
        if (checksumsUrl.isBlank()) throw IOException(strings.get(R.string.update_error_checksums_url_missing))
        requireAllowedUpdateUrl(checksumsUrl, "SHA256SUMS.txt", strings)

        val dir = File(context.cacheDir, APK_DIR).apply { mkdirs() }
        val apkFile = resolveApkDestination(dir, update.versionName, strings)
        val sidecar = apkSha256SidecarFile(apkFile)
        val keepNames = setOf(apkFile.name, "${apkFile.name}.part", sidecar.name)
        dir.listFiles()
            ?.filter { it.name.startsWith("OpenTokenUsage-") && it.name !in keepNames }
            ?.forEach { it.delete() }

        // Fetch the release checksums first; refuse to download anything without an expected hash.
        val sumsText = fetchChecksums(checksumsUrl)
        val expectedHash = expectedSha256For(sumsText, apkFile.name)
            ?: throw IOException(strings.get(R.string.update_error_checksums_hash_missing))

        if (update.apkSizeBytes > 0 && apkFile.length() == update.apkSizeBytes) {
            val cachedHash = runCatching { sha256Hex(apkFile) }.getOrNull()
            if (cachedHash != null && sha256HexMatches(cachedHash, expectedHash)) {
                try {
                    verifyDownloadedApk(context, apkFile, strings)
                    sidecar.writeText(expectedHash)
                    withContext(Dispatchers.Main) { onProgress(1f) }
                    return apkFile
                } catch (e: Exception) {
                    apkFile.delete()
                    sidecar.delete()
                }
            } else {
                apkFile.delete()
                sidecar.delete()
            }
        } else {
            apkFile.delete()
            sidecar.delete()
        }

        val temp = File(dir, "${apkFile.name}.part")
        temp.delete()
        try {
            executeAllowedUpdateRequest(
                httpClient = httpClient,
                initialUrl = update.apkUrl,
                label = strings.get(R.string.update_label_apk),
                strings = strings,
                buildRequest = { url ->
                    Request.Builder()
                        .url(url)
                        .header("Accept", "application/octet-stream")
                        .header("User-Agent", "OpenTokenUsage-Android/${BuildConfig.VERSION_NAME}")
                        .build()
                },
            ) { response ->
                if (!response.isSuccessful) throw IOException(httpErrorMessage(response.code))
                val body = response.body ?: throw IOException(strings.get(R.string.update_error_apk_response_empty))
                val total = body.contentLength().takeIf { it > 0 } ?: update.apkSizeBytes
                body.byteStream().use { input ->
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var downloaded = 0L
                        var lastPercent = -1
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val percent = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    withContext(Dispatchers.Main) { onProgress(percent / 100f) }
                                }
                            }
                        }
                    }
                }
            }

            if (update.apkSizeBytes > 0 && temp.length() != update.apkSizeBytes) {
                throw IOException(strings.get(R.string.update_error_apk_size_mismatch))
            }
            val actualHash = sha256Hex(temp)
            if (!sha256HexMatches(actualHash, expectedHash)) {
                throw IOException(strings.get(R.string.update_error_apk_hash_mismatch))
            }
            apkFile.delete()
            if (!temp.renameTo(apkFile)) {
                throw IOException(strings.get(R.string.update_error_apk_save_failed))
            }
        } catch (e: Throwable) {
            temp.delete()
            apkFile.delete()
            sidecar.delete()
            throw e
        }

        try {
            verifyDownloadedApk(context, apkFile, strings)
            sidecar.writeText(expectedHash)
        } catch (e: Exception) {
            apkFile.delete()
            sidecar.delete()
            throw e
        }
        withContext(Dispatchers.Main) { onProgress(1f) }
        return apkFile
    }

    private suspend fun fetchChecksums(checksumsUrl: String): String {
        return executeAllowedUpdateRequest(
            httpClient = httpClient,
            initialUrl = checksumsUrl,
            label = "SHA256SUMS.txt",
            strings = strings,
            buildRequest = { url ->
                Request.Builder()
                    .url(url)
                    .header("Accept", "text/plain")
                    .header("User-Agent", "OpenTokenUsage-Android/${BuildConfig.VERSION_NAME}")
                    .build()
            },
        ) { response ->
            if (!response.isSuccessful) {
                throw IOException(strings.get(R.string.update_error_checksums_fetch_http_format, response.code))
            }
            try {
                response.readBodyTextLimited(maxBytes = MAX_CHECKSUMS_BYTES)
            } catch (e: IOException) {
                throw IOException(strings.get(R.string.update_error_checksums_read_failed))
            }
        }
    }

    private fun httpErrorMessage(code: Int): String = githubHttpErrorMessage(code, strings)

    internal companion object {
        const val LATEST_RELEASE_URL =
            "https://api.github.com/repos/Terry-Blossom/OpenTokenUsage-for-Android/releases/latest"
        private const val APK_DIR = "updates"
        private const val MAX_CHECKSUMS_BYTES = 256 * 1024
    }
}

/** Hosts GitHub uses to serve release assets (initial URL and redirect targets). */
internal val ALLOWED_UPDATE_HOSTS: Set<String> = setOf(
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
)

/** Maximum number of manual redirect hops allowed for asset downloads. */
internal const val MAX_UPDATE_REDIRECTS = 5

/**
 * Resolves a redirect `Location` header against the current request URL. Returns null when the
 * current URL is invalid, the Location is blank, or the reference cannot be parsed as http(s).
 */
internal fun resolveUpdateRedirectUrl(currentUrl: String, location: String?): String? {
    val base = currentUrl.trim().toHttpUrlOrNull() ?: return null
    val target = location?.trim().orEmpty()
    if (target.isEmpty()) return null
    return base.resolve(target)?.toString()
}

/**
 * Resolves [location] against [currentUrl] and requires the result to pass [isAllowedUpdateUrl]
 * (https, port 443, no userinfo, allowlisted GitHub host). Throws a localized [IOException]
 * otherwise so a redirect can never send the request to a disallowed or cleartext host.
 */
internal fun resolveAllowedUpdateRedirect(
    currentUrl: String,
    location: String?,
    label: String = "update",
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): String {
    val resolved = resolveUpdateRedirectUrl(currentUrl, location)
        ?: throw IOException(strings.get(R.string.update_error_url_not_allowed_format, label))
    requireAllowedUpdateUrl(resolved, label, strings)
    return resolved
}

/**
 * Executes an asset download request while disabling OkHttp's automatic redirect handling.
 * Every 3xx hop re-resolves the `Location` header and re-validates it against the update URL
 * allowlist before the next request is issued, bounded to [MAX_UPDATE_REDIRECTS]. Each response
 * is closed on its hop, and coroutine cancellation (via [awaitResponse] + [ensureActive]) is
 * propagated promptly.
 */
internal suspend fun <T> executeAllowedUpdateRequest(
    httpClient: OkHttpClient,
    initialUrl: String,
    label: String,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
    buildRequest: (HttpUrl) -> Request,
    onResponse: suspend (Response) -> T,
): T {
    val noRedirectClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    var currentUrl = initialUrl
    var redirects = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        requireAllowedUpdateUrl(currentUrl, label, strings)
        val requestUrl = currentUrl.trim().toHttpUrlOrNull()
            ?: throw IOException(strings.get(R.string.update_error_url_not_allowed_format, label))
        val response = noRedirectClient.newCall(buildRequest(requestUrl)).awaitResponse()
        if (response.code in 300..399) {
            val nextUrl = response.use { redirectResponse ->
                currentCoroutineContext().ensureActive()
                if (redirects >= MAX_UPDATE_REDIRECTS) {
                    throw IOException(strings.get(R.string.update_error_too_many_redirects))
                }
                resolveAllowedUpdateRedirect(
                    currentUrl = currentUrl,
                    location = redirectResponse.header("Location"),
                    label = label,
                    strings = strings,
                )
            }
            redirects++
            currentUrl = nextUrl
            continue
        }
        return response.use { finalResponse ->
            currentCoroutineContext().ensureActive()
            if (!isAllowedUpdateUrl(finalResponse.request.url.toString())) {
                throw IOException(strings.get(R.string.update_error_url_not_allowed_format, label))
            }
            onResponse(finalResponse)
        }
    }
}

private val UPDATE_VERSION_NAME_PATTERN = Regex("^[0-9A-Za-z._-]+$")
private val SHA256_SUMS_LINE_PATTERN = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")
private val HEX_CHARS = "0123456789abcdef".toCharArray()

/**
 * Accepts only `https://` URLs on standard port 443 whose parsed host is in [ALLOWED_UPDATE_HOSTS].
 * Parsing with OkHttp's [HttpUrl] mirrors how the download request will actually be resolved,
 * so userinfo tricks (`https://github.com@evil.com`) and non-standard ports are rejected.
 */
internal fun isAllowedUpdateUrl(rawUrl: String): Boolean {
    val url: HttpUrl = rawUrl.trim().toHttpUrlOrNull() ?: return false
    if (!url.isHttps) return false
    if (url.port != 443) return false
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
    return url.host.lowercase(Locale.ROOT) in ALLOWED_UPDATE_HOSTS
}

private fun requireAllowedUpdateUrl(
    rawUrl: String,
    label: String,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
) {
    if (!isAllowedUpdateUrl(rawUrl)) {
        throw IOException(strings.get(R.string.update_error_url_not_allowed_format, label))
    }
}

/** Update version names are embedded in cache file names; keep them to a safe charset. */
internal fun isValidUpdateVersionName(versionName: String): Boolean =
    versionName.length in 1..64 &&
        versionName != "." &&
        versionName != ".." &&
        !versionName.contains("..") &&
        UPDATE_VERSION_NAME_PATTERN.matches(versionName)

/**
 * Resolves `OpenTokenUsage-<versionName>.apk` inside [dir] and guarantees the canonical
 * destination stays a direct child of the canonical directory.
 */
internal fun resolveApkDestination(
    dir: File,
    versionName: String,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): File {
    if (!isValidUpdateVersionName(versionName)) {
        throw IOException(strings.get(R.string.update_error_version_invalid))
    }
    val canonicalDir = dir.canonicalFile
    val candidate = File(canonicalDir, "OpenTokenUsage-$versionName.apk").canonicalFile
    if (candidate.parentFile != canonicalDir ||
        !candidate.path.startsWith(canonicalDir.path + File.separator)
    ) {
        throw IOException(strings.get(R.string.update_error_destination_invalid))
    }
    return candidate
}

/** Sidecar file recording the verified SHA-256 of a downloaded APK for re-checking at install. */
internal fun apkSha256SidecarFile(apkFile: File): File =
    File(apkFile.parentFile, "${apkFile.name}.sha256")

/**
 * Parses `sha256sum` output (`"<hex>  <name>"` or `"<hex> *<name>"`), returning lowercase hashes
 * keyed by filename. Blank/comment/invalid lines are ignored; conflicting duplicates are dropped.
 */
internal fun parseSha256Sums(text: String): Map<String, String> {
    val entries = linkedMapOf<String, String>()
    val conflicts = mutableSetOf<String>()
    for (rawLine in text.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val match = SHA256_SUMS_LINE_PATTERN.matchEntire(line) ?: continue
        val hash = match.groupValues[1].lowercase(Locale.ROOT)
        val name = match.groupValues[2].trim()
        if (name.isEmpty() || name in conflicts) continue
        val previous = entries[name]
        if (previous != null && previous != hash) {
            entries.remove(name)
            conflicts += name
        } else {
            entries[name] = hash
        }
    }
    return entries
}

/** Returns the expected lowercase SHA-256 for [fileName], or null when absent/ambiguous. */
internal fun expectedSha256For(sumsText: String, fileName: String): String? {
    val entries = parseSha256Sums(sumsText)
    entries[fileName]?.let { return it }
    return entries.entries.firstOrNull { (name, _) -> name == "./$fileName" }?.value
}

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHexString()
}

private fun ByteArray.toHexString(): String {
    val out = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt()
        out.append(HEX_CHARS[(value shr 4) and 0xF])
        out.append(HEX_CHARS[value and 0xF])
    }
    return out.toString()
}

internal fun sha256HexMatches(actualHex: String, expectedHex: String): Boolean {
    val actual = actualHex.trim()
    val expected = expectedHex.trim()
    if (actual.isEmpty() || expected.isEmpty()) return false
    return MessageDigest.isEqual(
        actual.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
        expected.lowercase(Locale.ROOT).toByteArray(Charsets.US_ASCII),
    )
}

/** Converts raw signing certificate bytes into lowercase SHA-256 digest strings. */
internal fun signingCertificateDigests(certificates: List<ByteArray>): Set<String> =
    certificates.map { sha256Hex(it) }.toSet()

/**
 * Compares the installed app's signing certificate digests with those of the downloaded APK.
 * Both sets must be non-empty and identical (multi-signer APKs must match every signer).
 */
internal fun signingDigestsMatch(installed: Set<String>, download: Set<String>): Boolean {
    val left = installed.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
    val right = download.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
    return left.isNotEmpty() && left == right
}

@Suppress("DEPRECATION")
private fun PackageInfo.signingCertificateDigests(): Set<String> {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val info = signingInfo ?: return emptySet()
        val signers = info.apkContentsSigners?.takeIf { it.isNotEmpty() }
            ?: info.signingCertificateHistory
        return signingCertificateDigests(signers.orEmpty().map { it.toByteArray() })
    }
    return signingCertificateDigests(signatures.orEmpty().map { it.toByteArray() })
}

/**
 * Validates a downloaded update APK against the installed app before installation:
 * package name must match, versionCode must be newer, and the signing certificate digests
 * must match the installed app's signer (so a tampered/re-signed APK can never be installed).
 */
@Suppress("DEPRECATION")
internal fun verifyDownloadedApk(
    context: Context,
    apkFile: File,
    strings: ProviderStrings = ProviderStrings.from(context),
) {
    if (!apkFile.isFile) throw IOException(strings.get(R.string.update_error_apk_not_found))
    val packageManager = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        PackageManager.GET_SIGNATURES
    }
    val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getPackageArchiveInfo(
            apkFile.absolutePath,
            PackageManager.PackageInfoFlags.of(flags.toLong()),
        )
    } else {
        packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
    } ?: throw IOException(strings.get(R.string.update_error_apk_parse_failed))
    if (archive.packageName != context.packageName) {
        throw IOException(strings.get(R.string.update_error_apk_package_mismatch))
    }
    val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        archive.longVersionCode
    } else {
        archive.versionCode.toLong()
    }
    if (archiveVersionCode <= BuildConfig.VERSION_CODE) {
        throw IOException(strings.get(R.string.update_error_apk_not_newer))
    }
    val archiveDigests = archive.signingCertificateDigests()
    if (archiveDigests.isEmpty()) {
        throw IOException(strings.get(R.string.update_error_apk_signature_unavailable))
    }
    val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getPackageInfo(
            context.packageName,
            PackageManager.PackageInfoFlags.of(flags.toLong()),
        )
    } else {
        packageManager.getPackageInfo(context.packageName, flags)
    }
    val installedDigests = installed.signingCertificateDigests()
    if (!signingDigestsMatch(installedDigests, archiveDigests)) {
        throw IOException(strings.get(R.string.update_error_apk_signature_mismatch))
    }
}

private fun githubHttpErrorMessage(
    code: Int,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): String = when (code) {
    403 -> strings.get(R.string.update_error_github_rate_limited)
    404 -> strings.get(R.string.update_error_github_release_not_found)
    else -> strings.get(R.string.update_error_github_http_format, code)
}

@Serializable
private data class GitHubRelease(
    @SerialName("tag_name") val tagName: String = "",
    val body: String = "",
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
internal data class GitHubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0L,
)

/**
 * Selects an installable APK asset from GitHub Release assets:
 * excludes APKs whose name contains "unsigned", prefers names starting with
 * "OpenTokenUsage-", and falls back to any remaining .apk asset.
 */
internal fun selectReleaseApkAsset(assets: List<GitHubAsset>): GitHubAsset? {
    val candidates = assets.filter { asset ->
        asset.name.endsWith(".apk", ignoreCase = true) &&
            asset.browserDownloadUrl.isNotBlank() &&
            !asset.name.contains("unsigned", ignoreCase = true)
    }
    return candidates.firstOrNull { it.name.startsWith("OpenTokenUsage-") }
        ?: candidates.firstOrNull()
}

/** Selects the release `SHA256SUMS.txt` asset used to verify the downloaded APK. */
internal fun selectReleaseChecksumsAsset(assets: List<GitHubAsset>): GitHubAsset? =
    assets.firstOrNull { asset ->
        asset.name.equals(CHECKSUMS_ASSET_NAME, ignoreCase = true) &&
            asset.browserDownloadUrl.isNotBlank()
    }

private const val CHECKSUMS_ASSET_NAME = "SHA256SUMS.txt"

internal suspend fun fetchLatestRelease(
    httpClient: OkHttpClient,
    releaseUrl: String,
    currentVersion: String,
    strings: ProviderStrings = ProviderStrings.JAPANESE_FALLBACK,
): AvailableUpdate? {
    val request = Request.Builder()
        .url(releaseUrl)
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", "OpenTokenUsage-Android/$currentVersion")
        .build()
    httpClient.newCall(request).awaitResponse().use { response ->
        if (!response.isSuccessful) throw IOException(githubHttpErrorMessage(response.code, strings))
        val body = response.readBodyTextLimited()
        val release = try {
            ProviderHttpSupport.json.decodeFromString<GitHubRelease>(body)
        } catch (e: Exception) {
            throw IOException(strings.get(R.string.update_error_release_parse_failed))
        }
        val remoteVersion = release.tagName.trim().removePrefix("v").removePrefix("V")
        if (remoteVersion.isBlank()) return null
        if (!isValidUpdateVersionName(remoteVersion)) {
            throw IOException(strings.get(R.string.update_error_version_invalid))
        }
        if (!isNewerVersion(remoteVersion, currentVersion)) {
            return null
        }
        val apk = selectReleaseApkAsset(release.assets)
            ?: throw IOException(strings.get(R.string.update_error_release_no_apk))
        requireAllowedUpdateUrl(apk.browserDownloadUrl, strings.get(R.string.update_label_apk), strings)
        val checksums = selectReleaseChecksumsAsset(release.assets)
            ?: throw IOException(strings.get(R.string.update_error_release_no_checksums))
        requireAllowedUpdateUrl(checksums.browserDownloadUrl, "SHA256SUMS.txt", strings)

        return AvailableUpdate(
            versionName = remoteVersion,
            notes = release.body.trim(),
            apkUrl = apk.browserDownloadUrl,
            apkSizeBytes = apk.size,
            checksumsUrl = checksums.browserDownloadUrl,
        )
    }
}

/** Compares dotted version numbers such as `v0.1.10` against `0.1.9`. */
internal fun isNewerVersion(candidate: String, current: String): Boolean {
    fun components(raw: String): List<Int> = raw.trim()
        .removePrefix("v")
        .removePrefix("V")
        .substringBefore('-')
        .substringBefore('+')
        .split('.')
        .map { it.toIntOrNull() ?: 0 }

    val candidateParts = components(candidate)
    val currentParts = components(current)
    for (index in 0 until maxOf(candidateParts.size, currentParts.size)) {
        val candidatePart = candidateParts.getOrElse(index) { 0 }
        val currentPart = currentParts.getOrElse(index) { 0 }
        if (candidatePart != currentPart) return candidatePart > currentPart
    }
    return false
}
