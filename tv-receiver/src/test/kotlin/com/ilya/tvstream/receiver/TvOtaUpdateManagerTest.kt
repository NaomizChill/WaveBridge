package com.ilya.tvstream.receiver

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.ilya.tvstream.receiver.ota.TvApkValidationResult
import com.ilya.tvstream.receiver.ota.TvOtaManager
import com.ilya.tvstream.shared.ota.GitHubOtaClient
import com.ilya.tvstream.shared.ota.OtaHttpStreamResponse
import com.ilya.tvstream.shared.ota.OtaHttpTextResponse
import com.ilya.tvstream.shared.ota.OtaHttpTransport
import java.io.ByteArrayInputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvOtaUpdateManagerTest {

    @Test
    fun tvOtaManagerChecksTvAssetHandlesUnknownSourcesAndOpensFileProviderOrReleasesFallback() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val fakeApk = ByteArray(2048) { 0x33 }
        val latestJson = """
            {
              "tag_name": "v1.2.0",
              "name": "WaveBridge 1.2.0",
              "body": "TV lyrics font sizing & OTA updater",
              "prerelease": false,
              "draft": false,
              "html_url": "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.2.0",
              "assets": [
                {
                  "name": "tv-receiver-release.apk",
                  "size": ${fakeApk.size},
                  "browser_download_url": "https://github.com/NaomizChill/WaveBridge/releases/download/v1.2.0/tv-receiver-release.apk"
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

        var canInstall = false
        var allowInstallIntentLaunch = true
        val launched = mutableListOf<Intent>()
        val manager = TvOtaManager(
            context = ctx,
            otaClient = client,
            currentVersionNameProvider = { "1.1.0" },
            apkValidator = { _ -> TvApkValidationResult.Valid(4L) },
            canRequestPackageInstalls = { canInstall },
            apkUriProvider = { file ->
                Uri.parse("content://${ctx.packageName}.fileprovider/updates/${file.name}")
            },
            intentLauncher = { intent ->
                if (!allowInstallIntentLaunch && intent.type == "application/vnd.android.package-archive") {
                    false
                } else {
                    launched += intent
                    true
                }
            }
        )

        manager.checkForUpdates(manual = true)
        assertEquals("v1.2.0", manager.uiState.value.availableRelease?.tagName)
        assertEquals("tv-receiver-release.apk", manager.uiState.value.availableRelease?.assetName)

        // Unknown sources denied -> asks permission
        manager.downloadAndInstall()
        assertTrue(manager.uiState.value.needsUnknownSourcesPermission)
        manager.openUnknownSourcesSettings()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, launched.last().action)
        assertEquals(Uri.parse("package:${ctx.packageName}"), launched.last().data)

        // Unknown sources granted -> launches FileProvider install intent
        canInstall = true
        manager.onResumeCheckPendingInstall()
        assertFalse(manager.uiState.value.needsUnknownSourcesPermission)
        val installIntent = launched.last()
        assertEquals(Intent.ACTION_VIEW, installIntent.action)
        assertEquals("${ctx.packageName}.fileprovider", installIntent.data?.authority)
        assertTrue((installIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        // OEM blocks package installer intent -> exposes fallback + GitHub Releases URL works
        allowInstallIntentLaunch = false
        manager.downloadAndInstall()
        assertTrue(manager.uiState.value.errorMessage != null)
        manager.openReleasesInBrowser()
        assertEquals(
            "https://github.com/NaomizChill/WaveBridge/releases/tag/v1.2.0",
            launched.last().dataString
        )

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
