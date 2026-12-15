package com.ilya.tvstream.shared.ota

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaUpdateTest {

    @Test
    fun semVerParsesValidTagsAndOrdersStableAbovePreReleases() {
        val v100 = SemVer.parseOrNull("1.0.0")!!
        val v110 = SemVer.parseOrNull("v1.1.0")!!
        val v110Beta1 = SemVer.parseOrNull("v1.1.0-beta.1")!!
        val v110Beta2 = SemVer.parseOrNull("v1.1.0-beta.2")!!
        val v110Rc1 = SemVer.parseOrNull("1.1.0-rc.1+build42")!!
        val v1100 = SemVer.parseOrNull("v1.10.0")!!

        assertTrue(v110 > v100)
        assertTrue(v110Beta1 > v100)
        assertTrue(v110Beta2 > v110Beta1)
        assertTrue(v110Rc1 > v110Beta2)
        assertTrue(v110 > v110Rc1)
        assertTrue(v1100 > v110)
        assertEquals(0, SemVer.parseOrNull("V1.1.0")!!.compareTo(v110))

        assertNull(SemVer.parseOrNull(""))
        assertNull(SemVer.parseOrNull("latest"))
        assertNull(SemVer.parseOrNull("v1.2"))
        assertNull(SemVer.parseOrNull("v1.2.a"))
    }

    @Test
    fun urlSecurityAllowlistsOnlyHttpsTrustedGitHubHostsAndRedirects() {
        assertTrue(OtaUrlSecurity.isTrustedApiUrl("https://api.github.com/repos/NaomizChill/WaveBridge/releases/latest"))
        assertFalse(OtaUrlSecurity.isTrustedApiUrl("http://api.github.com/repos/NaomizChill/WaveBridge/releases/latest"))
        assertFalse(OtaUrlSecurity.isTrustedApiUrl("https://evil.example.com/releases"))

        assertTrue(OtaUrlSecurity.isTrustedDownloadUrl("https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone-sender-release.apk"))
        assertTrue(OtaUrlSecurity.isTrustedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/12345.apk"))
        assertTrue(OtaUrlSecurity.isTrustedDownloadUrl("https://release-assets.githubusercontent.com/asset/12345.apk"))

        assertFalse(OtaUrlSecurity.isTrustedDownloadUrl("http://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone.apk"))
        assertFalse(OtaUrlSecurity.isTrustedDownloadUrl("file:///sdcard/Download/evil.apk"))
        assertFalse(OtaUrlSecurity.isTrustedDownloadUrl("https://evil.github.com.attacker.org/a.apk"))
        assertFalse(OtaUrlSecurity.isTrustedDownloadUrl("https://user@github.com/a.apk"))

        assertEquals(
            "https://objects.githubusercontent.com/asset.apk?token=ok",
            OtaUrlSecurity.validateRedirectUrl(
                location = "https://objects.githubusercontent.com/asset.apk?token=ok",
                currentUrl = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone-sender-release.apk"
            )
        )
        assertNull(
            OtaUrlSecurity.validateRedirectUrl(
                location = "https://cdn.attacker.invalid/malware.apk",
                currentUrl = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone-sender-release.apk"
            )
        )
        assertNull(
            OtaUrlSecurity.validateRedirectUrl(
                location = "http://objects.githubusercontent.com/downgrade.apk",
                currentUrl = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone-sender-release.apk"
            )
        )
    }

    @Test
    fun githubOtaClientChecksLatestAndPreReleasesSelectsTargetAssetAndSendsUserAgent() = runBlocking {
        val capturedHeaders = mutableListOf<Pair<String, Map<String, String>>>()
        val latestJson = """
            {
              "tag_name": "v1.1.0",
              "name": "WaveBridge 1.1.0",
              "body": "Custom 5-band EQ and OTA updates.",
              "prerelease": false,
              "draft": false,
              "html_url": "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.1.0",
              "assets": [
                {
                  "name": "tv-receiver-release.apk",
                  "size": 4500000,
                  "browser_download_url": "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/tv-receiver-release.apk"
                },
                {
                  "name": "phone-sender-release.apk",
                  "size": 6200000,
                  "browser_download_url": "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone-sender-release.apk"
                }
              ]
            }
        """.trimIndent()
        val listJson = """
            [
              {
                "tag_name": "v1.2.0-beta.1",
                "name": "WaveBridge 1.2.0 Beta 1",
                "body": "Beta build.",
                "prerelease": true,
                "draft": false,
                "html_url": "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.2.0-beta.1",
                "assets": [
                  {
                    "name": "phone-sender-release.apk",
                    "size": 6300000,
                    "browser_download_url": "https://release-assets.githubusercontent.com/phone-sender-release.apk"
                  }
                ]
              },
              $latestJson
            ]
        """.trimIndent()

        val client = GitHubOtaClient(
            transport = object : OtaHttpTransport {
                override fun getText(url: String, headers: Map<String, String>): OtaHttpTextResponse {
                    capturedHeaders += url to headers
                    return if (url.endsWith("/releases/latest")) {
                        OtaHttpTextResponse(200, latestJson)
                    } else {
                        OtaHttpTextResponse(200, listJson)
                    }
                }

                override fun openDownloadStream(url: String, headers: Map<String, String>): OtaHttpStreamResponse {
                    error("Unused in metadata check")
                }
            }
        )

        val phoneRes = client.checkForUpdate(
            currentVersionName = "1.0.0",
            target = OtaModuleTarget.PHONE,
            includePreReleases = false
        )
        assertTrue(phoneRes is OtaCheckResult.UpdateAvailable)
        val phoneInfo = (phoneRes as OtaCheckResult.UpdateAvailable).release
        assertEquals("v1.1.0", phoneInfo.tagName)
        assertEquals("1.1.0", phoneInfo.versionName)
        assertEquals("phone-sender-release.apk", phoneInfo.assetName)
        assertEquals(6_200_000L, phoneInfo.apkSizeBytes)
        assertEquals("WaveBridge/1.0.0 (https://github.com/NaomizChill/WaveBridge)", capturedHeaders.last().second["User-Agent"])

        val tvUpToDate = client.checkForUpdate(
            currentVersionName = "1.1.0",
            target = OtaModuleTarget.TV,
            includePreReleases = false
        )
        assertTrue(tvUpToDate is OtaCheckResult.UpToDate)

        val betaRes = client.checkForUpdate(
            currentVersionName = "1.1.0",
            target = OtaModuleTarget.PHONE,
            includePreReleases = true
        )
        assertTrue(betaRes is OtaCheckResult.UpdateAvailable)
        assertEquals("v1.2.0-beta.1", (betaRes as OtaCheckResult.UpdateAvailable).release.tagName)
        assertTrue(betaRes.release.isPreRelease)
    }

    @Test
    fun githubOtaClientDownloadsSafelyThroughTrustedRedirectsAndRejectsUnsafeOrCancelledDownloads() = runBlocking {
        val tempDir = Files.createTempDirectory("wb-ota-test").toFile()
        try {
            val payload = ByteArray(16_384) { idx -> (idx % 127).toByte() }
            val safeClient = GitHubOtaClient(
                transport = object : OtaHttpTransport {
                    override fun getText(url: String, headers: Map<String, String>): OtaHttpTextResponse =
                        error("Unused")

                    override fun openDownloadStream(url: String, headers: Map<String, String>): OtaHttpStreamResponse {
                        return when (url) {
                            "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/tv-receiver-release.apk" ->
                                OtaHttpStreamResponse(
                                    statusCode = 302,
                                    contentLength = -1L,
                                    locationHeader = "https://objects.githubusercontent.com/signed-apk",
                                    bodyStream = null
                                )
                            "https://objects.githubusercontent.com/signed-apk" ->
                                OtaHttpStreamResponse(
                                    statusCode = 200,
                                    contentLength = payload.size.toLong(),
                                    locationHeader = null,
                                    bodyStream = ByteArrayInputStream(payload)
                                )
                            else -> error("Unexpected URL: $url")
                        }
                    }
                }
            )

            val dest = File(tempDir, "tv-receiver-release.apk")
            val progressReports = mutableListOf<Pair<Long, Long>>()
            val res = safeClient.downloadApk(
                url = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/tv-receiver-release.apk",
                destFile = dest,
                expectedSizeBytes = payload.size.toLong(),
                userAgentVersion = "1.0.0",
                onProgress = { read, total -> progressReports += read to total },
                isCancelled = { false }
            )
            assertTrue(res is OtaDownloadResult.Success)
            assertTrue(dest.isFile)
            assertEquals(payload.size.toLong(), dest.length())
            assertTrue(progressReports.isNotEmpty())
            assertEquals(payload.size.toLong(), progressReports.last().first)

            // Reject redirect to untrusted external host
            val evilRedirectClient = GitHubOtaClient(
                transport = object : OtaHttpTransport {
                    override fun getText(url: String, headers: Map<String, String>) = error("Unused")
                    override fun openDownloadStream(url: String, headers: Map<String, String>) =
                        OtaHttpStreamResponse(
                            statusCode = 302,
                            contentLength = -1L,
                            locationHeader = "https://attacker.evil/payload.apk",
                            bodyStream = null
                        )
                }
            )
            val badDest = File(tempDir, "bad.apk")
            val badRes = evilRedirectClient.downloadApk(
                url = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone-sender-release.apk",
                destFile = badDest,
                expectedSizeBytes = 100L,
                userAgentVersion = "1.0.0"
            )
            assertTrue(badRes is OtaDownloadResult.Error)
            assertFalse(badDest.exists())

            // Cancellation deletes partial file cleanly
            val cancelFlag = AtomicBoolean(false)
            val cancelledClient = GitHubOtaClient(
                transport = object : OtaHttpTransport {
                    override fun getText(url: String, headers: Map<String, String>) = error("Unused")
                    override fun openDownloadStream(url: String, headers: Map<String, String>): OtaHttpStreamResponse {
                        cancelFlag.set(true)
                        return OtaHttpStreamResponse(
                            statusCode = 200,
                            contentLength = payload.size.toLong(),
                            locationHeader = null,
                            bodyStream = ByteArrayInputStream(payload)
                        )
                    }
                }
            )
            val cancelDest = File(tempDir, "cancel.apk")
            val cancelRes = cancelledClient.downloadApk(
                url = "https://github.com/NaomizChill/WaveBridge/releases/download/v1.1.0/phone-sender-release.apk",
                destFile = cancelDest,
                expectedSizeBytes = payload.size.toLong(),
                userAgentVersion = "1.0.0",
                isCancelled = { cancelFlag.get() }
            )
            assertTrue(cancelRes is OtaDownloadResult.Cancelled)
            assertFalse(cancelDest.exists())
            assertFalse(File(tempDir, "cancel.apk.part").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun otaCheckThrottleEnforces24HourWindowAndDisabledOption() {
        val now = 1_700_000_000_000L
        assertTrue(OtaCheckThrottle.shouldRunAutoCheck(autoCheckEnabled = true, lastCheckedWallMs = 0L, nowWallMs = now))
        assertFalse(OtaCheckThrottle.shouldRunAutoCheck(autoCheckEnabled = false, lastCheckedWallMs = 0L, nowWallMs = now))
        assertFalse(
            OtaCheckThrottle.shouldRunAutoCheck(
                autoCheckEnabled = true,
                lastCheckedWallMs = now - OtaCheckThrottle.AUTO_CHECK_INTERVAL_MS + 60_000L,
                nowWallMs = now
            )
        )
        assertTrue(
            OtaCheckThrottle.shouldRunAutoCheck(
                autoCheckEnabled = true,
                lastCheckedWallMs = now - OtaCheckThrottle.AUTO_CHECK_INTERVAL_MS,
                nowWallMs = now
            )
        )
    }
}
