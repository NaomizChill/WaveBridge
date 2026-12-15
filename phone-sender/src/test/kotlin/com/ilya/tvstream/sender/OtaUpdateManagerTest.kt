package com.ilya.tvstream.sender

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.sender.ota.ApkValidationResult
import com.ilya.tvstream.sender.ota.ApkVerifier
import com.ilya.tvstream.sender.ota.PhoneOtaManager
import com.ilya.tvstream.sender.shizuku.ShizukuAudioUserService
import com.ilya.tvstream.shared.ota.GitHubOtaClient
import com.ilya.tvstream.shared.ota.OtaHttpStreamResponse
import com.ilya.tvstream.shared.ota.OtaHttpTextResponse
import com.ilya.tvstream.shared.ota.OtaHttpTransport
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OtaUpdateManagerTest {

    @Suppress("DEPRECATION")
    private fun fakePackageInfo(pkg: String, versionCode: Long, certBytes: ByteArray): PackageInfo =
        PackageInfo().apply {
            packageName = pkg
            longVersionCode = versionCode
            signatures = arrayOf(Signature(certBytes))
        }

    @Test
    fun apkVerifierRejectsWrongPackageDowngradeAndMismatchedSignature() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val tempApk = File(ctx.cacheDir, "updates/test-check.apk").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        val trustedCert = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55)
        val rogueCert = byteArrayOf(0x99.toByte(), 0x88.toByte(), 0x77)

        val installed = fakePackageInfo(ctx.packageName, 3L, trustedCert)

        val validResult = ApkVerifier.verifyArchiveInfo(
            expectedPackageName = ctx.packageName,
            installedVersionCode = 3L,
            installedInfo = installed,
            archiveInfo = fakePackageInfo(ctx.packageName, 4L, trustedCert)
        )
        assertTrue(validResult is ApkValidationResult.Valid)

        val badPkg = ApkVerifier.verifyArchiveInfo(
            expectedPackageName = ctx.packageName,
            installedVersionCode = 3L,
            installedInfo = installed,
            archiveInfo = fakePackageInfo("com.evil.impostor", 4L, trustedCert)
        )
        assertTrue(badPkg is ApkValidationResult.Invalid)

        val downgrade = ApkVerifier.verifyArchiveInfo(
            expectedPackageName = ctx.packageName,
            installedVersionCode = 3L,
            installedInfo = installed,
            archiveInfo = fakePackageInfo(ctx.packageName, 3L, trustedCert)
        )
        assertTrue(downgrade is ApkValidationResult.Invalid)

        val badSig = ApkVerifier.verifyArchiveInfo(
            expectedPackageName = ctx.packageName,
            installedVersionCode = 3L,
            installedInfo = installed,
            archiveInfo = fakePackageInfo(ctx.packageName, 4L, rogueCert)
        )
        assertTrue(badSig is ApkValidationResult.Invalid)
        assertTrue((badSig as ApkValidationResult.Invalid).reason.contains("signature", ignoreCase = true))

        tempApk.delete()
    }

    @Test
    fun shizukuAudioUserServiceStreamsApkBytesDirectlyToPmInstallStdinSafely() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val svc = ShizukuAudioUserService(ctx) {}

        // Invalid null/size checks
        assertNotNull(svc.installApkStream(null, 100L))
        val tmpApk = File(ctx.cacheDir, "stream-test.apk").apply {
            writeBytes(ByteArray(2048) { idx -> (idx % 97).toByte() })
        }
        try {
            val pfdBad = ParcelFileDescriptor.open(tmpApk, ParcelFileDescriptor.MODE_READ_ONLY)
            assertNotNull(svc.installApkStream(pfdBad, 0L))

            var seenSize = -1L
            var seenBytes = ByteArray(0)
            val pfdGood = ParcelFileDescriptor.open(tmpApk, ParcelFileDescriptor.MODE_READ_ONLY)
            val errSuccess = svc.installApkStreamWithRunnerForTest(pfdGood, tmpApk.length()) { sz, stdin ->
                seenSize = sz
                seenBytes = stdin.readBytes()
                null
            }
            assertNull(errSuccess)
            assertEquals(tmpApk.length(), seenSize)
            assertTrue(tmpApk.readBytes().contentEquals(seenBytes))

            val pfdFail = ParcelFileDescriptor.open(tmpApk, ParcelFileDescriptor.MODE_READ_ONLY)
            val errFail = svc.installApkStreamWithRunnerForTest(pfdFail, tmpApk.length()) { _, _ ->
                "INSTALL_FAILED_UPDATE_INCOMPATIBLE"
            }
            assertEquals("INSTALL_FAILED_UPDATE_INCOMPATIBLE", errFail)
        } finally {
            tmpApk.delete()
        }
    }

    @Test
    fun phoneOtaManagerUsesShizukuFirstThenFallsBackToFileProviderOrUnknownSources() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val fakeApk = ByteArray(4096) { 0x5A }
        val latestJson = """
            {
              "tag_name": "v1.2.0",
              "name": "WaveBridge 1.2.0",
              "body": "OTA release notes",
              "prerelease": false,
              "draft": false,
              "html_url": "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.2.0",
              "assets": [
                {
                  "name": "phone-sender-release.apk",
                  "size": ${fakeApk.size},
                  "browser_download_url": "https://github.com/NaomizChill/WaveBridge/releases/download/v1.2.0/phone-sender-release.apk"
                }
              ]
            }
        """.trimIndent()
        val client = GitHubOtaClient(
            transport = object : OtaHttpTransport {
                override fun getText(url: String, headers: Map<String, String>) =
                    OtaHttpTextResponse(200, latestJson)

                override fun openDownloadStream(url: String, headers: Map<String, String>) =
                    OtaHttpStreamResponse(200, fakeApk.size.toLong(), null, ByteArrayInputStream(fakeApk))
            }
        )

        val launchedIntents = mutableListOf<Intent>()
        var canRequestInstalls = false
        var shizukuAvailable = true
        var shizukuReturnErr: String? = null
        var shizukuCalls = 0

        val manager = PhoneOtaManager(
            context = ctx,
            otaClient = client,
            currentVersionNameProvider = { "1.1.0" },
            apkValidator = { _ -> ApkValidationResult.Valid(4L) },
            canUseShizukuInstall = { shizukuAvailable },
            installViaShizuku = { _, sizeBytes ->
                shizukuCalls++
                assertEquals(fakeApk.size.toLong(), sizeBytes)
                shizukuReturnErr
            },
            canRequestPackageInstalls = { canRequestInstalls },
            apkUriProvider = { file ->
                Uri.parse("content://${ctx.packageName}.fileprovider/updates/${file.name}")
            },
            intentLauncher = { intent ->
                launchedIntents += intent
                true
            }
        )

        manager.checkForUpdates(manual = true)
        val release = manager.uiState.value.availableRelease!!
        assertEquals("v1.2.0", release.tagName)

        // 1) Shizuku succeeds quietly
        manager.downloadAndInstall()
        assertEquals(1, shizukuCalls)
        assertTrue(launchedIntents.isEmpty())
        assertNull(manager.uiState.value.errorMessage)

        // 2) Shizuku fails -> falls back to Unknown Sources permission prompt if denied
        shizukuReturnErr = "pm failed"
        manager.downloadAndInstall()
        assertEquals(2, shizukuCalls)
        assertTrue(manager.uiState.value.needsUnknownSourcesPermission)
        manager.openUnknownSourcesSettings()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, launchedIntents.last().action)
        assertEquals(Uri.parse("package:${ctx.packageName}"), launchedIntents.last().data)

        // 3) Permission granted -> resumes with FileProvider ACTION_VIEW + FLAG_GRANT_READ_URI_PERMISSION
        canRequestInstalls = true
        manager.onResumeCheckPendingInstall()
        assertNull(manager.uiState.value.errorMessage)
        val viewIntent = launchedIntents.last()
        assertEquals(Intent.ACTION_VIEW, viewIntent.action)
        assertEquals("application/vnd.android.package-archive", viewIntent.type)
        assertEquals("${ctx.packageName}.fileprovider", viewIntent.data?.authority)
        assertTrue((viewIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertFalse(manager.uiState.value.needsUnknownSourcesPermission)

        // Verify FileProvider manifest & private cache updates/ root metadata are configured properly
        @Suppress("DEPRECATION")
        val providerInfo = ctx.packageManager.resolveContentProvider(
            "${ctx.packageName}.fileprovider",
            PackageManager.GET_META_DATA
        )
        assertNotNull(providerInfo)
        assertFalse(providerInfo!!.exported)
        assertTrue(providerInfo.grantUriPermissions)
        val xml = providerInfo.loadXmlMetaData(ctx.packageManager, "android.support.FILE_PROVIDER_PATHS")
        assertNotNull(xml)
        xml!!.close()
    }
}
