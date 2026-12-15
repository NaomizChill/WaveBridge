package com.ilya.tvstream.shared.ota

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class OtaModuleTarget(val assetFileName: String) {
    PHONE("phone-sender-release.apk"),
    TV("tv-receiver-release.apk")
}

@Serializable
data class GitHubAssetDto(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("browser_download_url")
    val browserDownloadUrl: String = "",
    @SerialName("content_type")
    val contentType: String = ""
)

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name")
    val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    @SerialName("html_url")
    val htmlUrl: String = "",
    @SerialName("published_at")
    val publishedAt: String = "",
    val assets: List<GitHubAssetDto> = emptyList()
)

data class OtaReleaseInfo(
    val tagName: String,
    val versionName: String,
    val isPreRelease: Boolean,
    val notes: String,
    val assetName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val htmlUrl: String,
    val publishedAt: String
)

sealed interface OtaCheckResult {
    data class UpdateAvailable(val release: OtaReleaseInfo) : OtaCheckResult
    data class UpToDate(val currentVersion: String) : OtaCheckResult
    data class Error(val message: String) : OtaCheckResult
}

sealed interface OtaDownloadResult {
    data class Success(val file: File, val bytesDownloaded: Long) : OtaDownloadResult
    data object Cancelled : OtaDownloadResult
    data class Error(val message: String) : OtaDownloadResult
}

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList()
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0
        if (preRelease.isEmpty()) return 1
        if (other.preRelease.isEmpty()) return -1

        val minLen = minOf(preRelease.size, other.preRelease.size)
        for (i in 0 until minLen) {
            val cmp = compareIdentifier(preRelease[i], other.preRelease[i])
            if (cmp != 0) return cmp
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }

    private fun compareIdentifier(a: String, b: String): Int {
        val aNum = a.toLongOrNull()
        val bNum = b.toLongOrNull()
        return when {
            aNum != null && bNum != null -> aNum.compareTo(bNum)
            aNum != null -> -1 // Numeric identifiers always have lower precedence than alphanumeric
            bNum != null -> 1
            else -> a.compareTo(b)
        }
    }

    companion object {
        private val SEMVER_REGEX = Regex(
            """^[vV]?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$"""
        )

        fun parseOrNull(raw: String?): SemVer? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            val match = SEMVER_REGEX.matchEntire(trimmed) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            val preRaw = match.groupValues[4]
            val preParts = if (preRaw.isEmpty()) {
                emptyList()
            } else {
                val split = preRaw.split('.')
                if (split.any { it.isEmpty() }) return null
                split
            }
            return SemVer(major, minor, patch, preParts)
        }
    }
}

object OtaUrlSecurity {
    val TRUSTED_API_HOSTS: Set<String> = setOf("api.github.com")
    val TRUSTED_DOWNLOAD_HOSTS: Set<String> = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )

    fun isTrustedApiUrl(url: String): Boolean = isTrustedHttpsUri(url, TRUSTED_API_HOSTS)

    fun isTrustedDownloadUrl(url: String): Boolean = isTrustedHttpsUri(url, TRUSTED_DOWNLOAD_HOSTS)

    fun validateRedirectUrl(location: String?, currentUrl: String): String? {
        val rawLocation = location?.trim().orEmpty()
        if (rawLocation.isEmpty()) return null
        val resolved = runCatching {
            URI(currentUrl).resolve(rawLocation).toString()
        }.getOrNull() ?: return null
        return resolved.takeIf { isTrustedDownloadUrl(it) }
    }

    private fun isTrustedHttpsUri(url: String, allowedHosts: Set<String>): Boolean {
        if (url.isBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (!uri.rawUserInfo.isNullOrEmpty()) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        return host in allowedHosts
    }
}

object OtaCheckThrottle {
    const val AUTO_CHECK_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

    fun shouldRunAutoCheck(
        autoCheckEnabled: Boolean,
        lastCheckedWallMs: Long,
        nowWallMs: Long
    ): Boolean {
        if (!autoCheckEnabled) return false
        if (lastCheckedWallMs <= 0L) return true
        if (nowWallMs < lastCheckedWallMs) return true
        return (nowWallMs - lastCheckedWallMs) >= AUTO_CHECK_INTERVAL_MS
    }
}

data class OtaHttpTextResponse(
    val statusCode: Int,
    val body: String
)

data class OtaHttpStreamResponse(
    val statusCode: Int,
    val contentLength: Long,
    val locationHeader: String?,
    val bodyStream: InputStream?,
    private val extraCloseable: Closeable? = null
) : Closeable {
    override fun close() {
        runCatching { bodyStream?.close() }
        runCatching { extraCloseable?.close() }
    }
}

interface OtaHttpTransport {
    fun getText(url: String, headers: Map<String, String>): OtaHttpTextResponse
    fun openDownloadStream(url: String, headers: Map<String, String>): OtaHttpStreamResponse
}

class DefaultOtaHttpTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000
) : OtaHttpTransport {

    override fun getText(url: String, headers: Map<String, String>): OtaHttpTextResponse {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            useCaches = false
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            OtaHttpTextResponse(code, text)
        } finally {
            conn.disconnect()
        }
    }

    override fun openDownloadStream(url: String, headers: Map<String, String>): OtaHttpStreamResponse {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            useCaches = false
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            val contentLength = conn.contentLengthLong
            val stream = if (code in 200..299) {
                object : FilterInputStream(conn.inputStream) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            conn.disconnect()
                        }
                    }
                }
            } else {
                conn.errorStream?.close()
                conn.disconnect()
                null
            }
            OtaHttpStreamResponse(
                statusCode = code,
                contentLength = contentLength,
                locationHeader = location,
                bodyStream = stream,
                extraCloseable = Closeable { conn.disconnect() }
            )
        } catch (t: Throwable) {
            conn.disconnect()
            throw t
        }
    }
}

class GitHubOtaClient(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val transport: OtaHttpTransport = DefaultOtaHttpTransport()
) {
    private val json = Json {
        ignoreUnknownKeys = true
    }

    suspend fun checkForUpdate(
        currentVersionName: String,
        target: OtaModuleTarget,
        includePreReleases: Boolean
    ): OtaCheckResult = withContext(ioDispatcher) {
        val currentSemVer = SemVer.parseOrNull(currentVersionName)
            ?: return@withContext OtaCheckResult.Error("Invalid installed version: $currentVersionName")

        val apiUrl = if (includePreReleases) RELEASES_LIST_URL else LATEST_RELEASE_URL
        if (!OtaUrlSecurity.isTrustedApiUrl(apiUrl)) {
            return@withContext OtaCheckResult.Error("Untrusted OTA API URL")
        }

        val headers = mapOf(
            "Accept" to "application/vnd.github+json",
            "X-GitHub-Api-Version" to "2022-11-28",
            "User-Agent" to buildUserAgent(currentVersionName)
        )

        val response = try {
            transport.getText(apiUrl, headers)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return@withContext OtaCheckResult.Error(t.message ?: "Network error")
        }

        if (response.statusCode !in 200..299) {
            return@withContext OtaCheckResult.Error("GitHub API HTTP ${response.statusCode}")
        }

        val candidates: List<GitHubReleaseDto> = try {
            if (includePreReleases) {
                json.decodeFromString<List<GitHubReleaseDto>>(response.body)
            } else {
                listOf(json.decodeFromString<GitHubReleaseDto>(response.body))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return@withContext OtaCheckResult.Error("Malformed release payload: ${t.message}")
        }

        val bestUpdate = candidates
            .asSequence()
            .filter { !it.draft }
            .filter { includePreReleases || !it.prerelease }
            .mapNotNull { release ->
                val ver = SemVer.parseOrNull(release.tagName) ?: return@mapNotNull null
                if (ver <= currentSemVer) return@mapNotNull null
                val asset = release.assets.firstOrNull {
                    it.name == target.assetFileName &&
                        it.size > 0L &&
                        OtaUrlSecurity.isTrustedDownloadUrl(it.browserDownloadUrl)
                } ?: return@mapNotNull null
                ver to OtaReleaseInfo(
                    tagName = release.tagName.trim(),
                    versionName = release.tagName.trim().removePrefix("v").removePrefix("V"),
                    isPreRelease = release.prerelease,
                    notes = summarizeNotes(release.body),
                    assetName = asset.name,
                    apkUrl = asset.browserDownloadUrl.trim(),
                    apkSizeBytes = asset.size,
                    htmlUrl = release.htmlUrl.trim()
                        .takeIf { OtaUrlSecurity.isTrustedDownloadUrl(it) }
                        ?: RELEASES_PAGE_URL,
                    publishedAt = release.publishedAt
                )
            }
            .maxByOrNull { it.first }
            ?.second

        if (bestUpdate != null) {
            OtaCheckResult.UpdateAvailable(bestUpdate)
        } else {
            OtaCheckResult.UpToDate(currentVersionName.trim())
        }
    }

    suspend fun downloadApk(
        url: String,
        destFile: File,
        expectedSizeBytes: Long,
        userAgentVersion: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): OtaDownloadResult = withContext(ioDispatcher) {
        if (!OtaUrlSecurity.isTrustedDownloadUrl(url)) {
            return@withContext OtaDownloadResult.Error("Blocked untrusted download host")
        }

        val parentDir = destFile.parentFile
        if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
            return@withContext OtaDownloadResult.Error("Failed to create update directory")
        }

        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        partFile.delete()
        destFile.delete()

        var currentUrl = url
        var redirects = 0
        var activeResponse: OtaHttpStreamResponse? = null

        try {
            while (true) {
                if (isCancelled()) return@withContext OtaDownloadResult.Cancelled
                if (!OtaUrlSecurity.isTrustedDownloadUrl(currentUrl)) {
                    return@withContext OtaDownloadResult.Error("Blocked untrusted download host")
                }

                val resp = transport.openDownloadStream(
                    currentUrl,
                    mapOf("User-Agent" to buildUserAgent(userAgentVersion))
                )
                if (resp.statusCode in REDIRECT_CODES) {
                    val nextUrl = OtaUrlSecurity.validateRedirectUrl(resp.locationHeader, currentUrl)
                    resp.close()
                    if (nextUrl == null) {
                        return@withContext OtaDownloadResult.Error("Blocked untrusted redirect target")
                    }
                    if (++redirects > MAX_REDIRECTS) {
                        return@withContext OtaDownloadResult.Error("Too many redirects")
                    }
                    currentUrl = nextUrl
                    continue
                }
                if (resp.statusCode !in 200..299 || resp.bodyStream == null) {
                    val code = resp.statusCode
                    resp.close()
                    return@withContext OtaDownloadResult.Error("Download failed (HTTP $code)")
                }
                activeResponse = resp
                break
            }

            val resp = activeResponse ?: return@withContext OtaDownloadResult.Error("Empty HTTP stream")
            val totalExpected = when {
                resp.contentLength > 0L -> resp.contentLength
                expectedSizeBytes > 0L -> expectedSizeBytes
                else -> -1L
            }
            var downloaded = 0L
            val buffer = ByteArray(8 * 1024)
            var lastReported = -1L

            resp.use { openResp ->
                val input = openResp.bodyStream ?: return@withContext OtaDownloadResult.Error("Empty stream")
                FileOutputStream(partFile).use { out ->
                    while (true) {
                        if (isCancelled()) {
                            return@withContext OtaDownloadResult.Cancelled
                        }
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        out.write(buffer, 0, read)
                        downloaded += read
                        if (lastReported < 0L || downloaded - lastReported >= 32 * 1024L || (totalExpected > 0L && downloaded >= totalExpected)) {
                            onProgress(downloaded, totalExpected)
                            lastReported = downloaded
                        }
                    }
                    out.flush()
                }
            }

            if (isCancelled()) {
                partFile.delete()
                return@withContext OtaDownloadResult.Cancelled
            }
            if (downloaded <= 0L) {
                partFile.delete()
                return@withContext OtaDownloadResult.Error("Downloaded APK is empty")
            }
            if (resp.contentLength > 0L && downloaded != resp.contentLength) {
                partFile.delete()
                return@withContext OtaDownloadResult.Error("Incomplete APK download ($downloaded/${resp.contentLength})")
            }
            if (expectedSizeBytes > 0L && downloaded != expectedSizeBytes) {
                partFile.delete()
                return@withContext OtaDownloadResult.Error("APK size mismatch ($downloaded/$expectedSizeBytes)")
            }

            if (lastReported != downloaded) {
                onProgress(downloaded, totalExpected)
            }
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
            OtaDownloadResult.Success(destFile, downloaded)
        } catch (ce: CancellationException) {
            partFile.delete()
            destFile.delete()
            throw ce
        } catch (t: Throwable) {
            partFile.delete()
            destFile.delete()
            OtaDownloadResult.Error(t.message ?: "Download failed")
        } finally {
            activeResponse?.close()
            partFile.delete()
        }
    }

    companion object {
        const val REPO_OWNER: String = "NaomizChill"
        const val REPO_NAME: String = "WaveBridge"
        const val LATEST_RELEASE_URL: String =
            "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
        const val RELEASES_LIST_URL: String =
            "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases?per_page=10"
        const val RELEASES_PAGE_URL: String =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases"

        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private const val MAX_REDIRECTS = 6

        fun buildUserAgent(versionName: String): String {
            val cleanVer = versionName.trim().ifBlank { "1.1.0" }
            return "WaveBridge/$cleanVer (https://github.com/$REPO_OWNER/$REPO_NAME)"
        }

        internal fun summarizeNotes(body: String?, maxChars: Int = 900): String {
            val trimmed = body?.trim().orEmpty()
            if (trimmed.length <= maxChars) return trimmed
            return trimmed.take(maxChars - 3).trimEnd() + "..."
        }
    }
}
