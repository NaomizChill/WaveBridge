package com.ilya.tvstream.sender.ota

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.ilya.tvstream.sender.BuildConfig
import com.ilya.tvstream.shared.ota.GitHubOtaClient
import com.ilya.tvstream.shared.ota.OtaCheckResult
import com.ilya.tvstream.shared.ota.OtaCheckThrottle
import com.ilya.tvstream.shared.ota.OtaDownloadResult
import com.ilya.tvstream.shared.ota.OtaModuleTarget
import com.ilya.tvstream.shared.ota.OtaReleaseInfo
import com.ilya.tvstream.shared.ota.OtaUrlSecurity
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ApkValidationResult {
    data class Valid(val versionCode: Long) : ApkValidationResult
    data class Invalid(val reason: String) : ApkValidationResult
}

object ApkVerifier {
    fun verifyApkFile(context: Context, apkFile: File): ApkValidationResult {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return ApkValidationResult.Invalid("Downloaded APK file is empty")
        }
        val pm = context.packageManager
        val installedInfo = readInstalledPackageInfo(pm, context.packageName)
            ?: return ApkValidationResult.Invalid("Cannot read installed app signature")
        val installedVersionCode = PackageInfoCompat.getLongVersionCode(installedInfo)
        val archiveInfo = readArchivePackageInfo(pm, apkFile.absolutePath)
            ?: return ApkValidationResult.Invalid("Downloaded file is not a valid APK package")
        return verifyArchiveInfo(
            expectedPackageName = context.packageName,
            installedVersionCode = installedVersionCode,
            installedInfo = installedInfo,
            archiveInfo = archiveInfo
        )
    }

    fun verifyArchiveInfo(
        expectedPackageName: String,
        installedVersionCode: Long,
        installedInfo: PackageInfo,
        archiveInfo: PackageInfo
    ): ApkValidationResult {
        if (archiveInfo.packageName != expectedPackageName) {
            return ApkValidationResult.Invalid("Package mismatch: ${archiveInfo.packageName}")
        }
        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        if (archiveVersionCode <= installedVersionCode) {
            return ApkValidationResult.Invalid(
                "Downloaded version ($archiveVersionCode) is not newer than installed ($installedVersionCode)"
            )
        }
        val installedDigests = extractSignerSha256Digests(installedInfo)
        val archiveDigests = extractSignerSha256Digests(archiveInfo)
        if (installedDigests.isEmpty() || archiveDigests.isEmpty() || installedDigests != archiveDigests) {
            return ApkValidationResult.Invalid("APK signature mismatch")
        }
        return ApkValidationResult.Valid(archiveVersionCode)
    }

    @Suppress("DEPRECATION")
    private fun readInstalledPackageInfo(pm: PackageManager, pkg: String): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(
                pkg,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun readArchivePackageInfo(pm: PackageManager, path: String): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                path,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    internal fun extractSignerSha256Digests(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val signingInfo = info.signingInfo
        val signers: Array<Signature>? = if (signingInfo != null) {
            signingInfo.apkContentsSigners?.takeIf { it.isNotEmpty() } ?: signingInfo.signingCertificateHistory
        } else {
            info.signatures
        }
        if (signers.isNullOrEmpty()) return emptySet()
        return signers.map { sha256Hex(it.toByteArray()) }.toSet()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            digest.forEach { b -> append(((b.toInt() and 0xFF) + 0x100).toString(16).substring(1)) }
        }
    }
}

data class PhoneOtaUiState(
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val checking: Boolean = false,
    val autoCheckEnabled: Boolean = true,
    val includePreReleases: Boolean = false,
    val availableRelease: OtaReleaseInfo? = null,
    val bannerDismissed: Boolean = false,
    val upToDateConfirmed: Boolean = false,
    val downloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val installing: Boolean = false,
    val needsUnknownSourcesPermission: Boolean = false,
    val installViaShizukuAvailable: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null
)

class PhoneOtaManager(
    context: Context,
    private val otaClient: GitHubOtaClient = GitHubOtaClient(),
    private val currentVersionNameProvider: () -> String = { BuildConfig.VERSION_NAME },
    private val apkValidator: (File) -> ApkValidationResult = { ApkVerifier.verifyApkFile(context.applicationContext, it) },
    private val canUseShizukuInstall: () -> Boolean = { false },
    private val installViaShizuku: suspend (ParcelFileDescriptor, Long) -> String? = { _, _ -> "Shizuku unavailable" },
    private val canRequestPackageInstalls: () -> Boolean = {
        runCatching { context.applicationContext.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
    },
    private val apkUriProvider: (File) -> Uri = { apkFile ->
        FileProvider.getUriForFile(
            context.applicationContext,
            "${context.applicationContext.packageName}.fileprovider",
            apkFile
        )
    },
    private val intentLauncher: (Intent) -> Boolean = { intent ->
        runCatching {
            context.applicationContext.startActivity(intent)
            true
        }.getOrDefault(false)
    },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val updatesDir = File(appContext.cacheDir, "updates")

    private val _uiState = MutableStateFlow(
        PhoneOtaUiState(
            currentVersionName = currentVersionNameProvider(),
            autoCheckEnabled = prefs.getBoolean(KEY_AUTO_CHECK_ENABLED, true),
            includePreReleases = prefs.getBoolean(KEY_INCLUDE_PRERELEASES, false),
            installViaShizukuAvailable = canUseShizukuInstall()
        )
    )
    val uiState: StateFlow<PhoneOtaUiState> = _uiState.asStateFlow()

    private val cancelDownloadFlag = AtomicBoolean(false)
    private var activeJob: Job? = null
    private var pendingInstallApk: File? = null
    private val initCleanupJob: Job = scope.launch(ioDispatcher) {
        cleanupUpdatesDir()
    }

    fun cleanupUpdatesDir(keepFile: File? = null) {
        val dir = updatesDir
        if (!dir.exists()) return
        dir.listFiles()?.forEach { child ->
            if (keepFile == null || child.absolutePath != keepFile.absolutePath) {
                runCatching { child.delete() }
            }
        }
    }

    fun refreshInstallCapabilities() {
        _uiState.update { it.copy(installViaShizukuAvailable = canUseShizukuInstall()) }
    }

    fun setAutoCheckEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK_ENABLED, enabled).apply()
        _uiState.update { it.copy(autoCheckEnabled = enabled) }
    }

    fun setIncludePreReleases(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INCLUDE_PRERELEASES, enabled).apply()
        _uiState.update { it.copy(includePreReleases = enabled, upToDateConfirmed = false) }
    }

    fun dismissBanner() {
        val tag = _uiState.value.availableRelease?.tagName
        if (!tag.isNullOrBlank()) {
            prefs.edit().putString(KEY_DISMISSED_TAG, tag).apply()
        }
        _uiState.update { it.copy(bannerDismissed = true) }
    }

    fun clearFeedback() {
        _uiState.update {
            it.copy(
                errorMessage = null,
                statusMessage = null,
                upToDateConfirmed = false,
                needsUnknownSourcesPermission = false
            )
        }
    }

    fun maybeAutoCheckOnLaunch(): Job? {
        val lastChecked = prefs.getLong(KEY_LAST_CHECKED_WALL_MS, 0L)
        val enabled = prefs.getBoolean(KEY_AUTO_CHECK_ENABLED, true)
        if (!OtaCheckThrottle.shouldRunAutoCheck(enabled, lastChecked, wallClockMs())) {
            return null
        }
        return scope.launch {
            checkForUpdates(manual = false)
        }
    }

    fun launchCheckForUpdates(manual: Boolean = true): Job {
        activeJob?.cancel()
        val job = scope.launch { checkForUpdates(manual = manual) }
        activeJob = job
        return job
    }

    suspend fun checkForUpdates(manual: Boolean) {
        val curVersion = currentVersionNameProvider()
        val includePre = prefs.getBoolean(KEY_INCLUDE_PRERELEASES, false)
        _uiState.update {
            it.copy(
                currentVersionName = curVersion,
                checking = true,
                errorMessage = if (manual) null else it.errorMessage,
                statusMessage = null,
                upToDateConfirmed = false,
                installViaShizukuAvailable = canUseShizukuInstall()
            )
        }
        val res = try {
            otaClient.checkForUpdate(
                currentVersionName = curVersion,
                target = OtaModuleTarget.PHONE,
                includePreReleases = includePre
            )
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(checking = false) }
            throw ce
        }
        prefs.edit().putLong(KEY_LAST_CHECKED_WALL_MS, wallClockMs()).apply()
        when (res) {
            is OtaCheckResult.UpdateAvailable -> {
                val dismissedTag = prefs.getString(KEY_DISMISSED_TAG, null)
                val dismissed = !manual && dismissedTag == res.release.tagName
                _uiState.update {
                    it.copy(
                        checking = false,
                        availableRelease = res.release,
                        bannerDismissed = dismissed,
                        upToDateConfirmed = false,
                        errorMessage = null
                    )
                }
            }
            is OtaCheckResult.UpToDate -> {
                _uiState.update {
                    it.copy(
                        checking = false,
                        availableRelease = null,
                        upToDateConfirmed = manual,
                        errorMessage = null
                    )
                }
            }
            is OtaCheckResult.Error -> {
                _uiState.update {
                    it.copy(
                        checking = false,
                        upToDateConfirmed = false,
                        errorMessage = if (manual) res.message else it.errorMessage
                    )
                }
            }
        }
    }

    fun launchDownloadAndInstall(): Job {
        activeJob?.cancel()
        val job = scope.launch { downloadAndInstall() }
        activeJob = job
        return job
    }

    fun cancelDownload() {
        cancelDownloadFlag.set(true)
        activeJob?.cancel()
        scope.launch(ioDispatcher) {
            cleanupUpdatesDir()
        }
        _uiState.update {
            it.copy(downloading = false, installing = false, downloadedBytes = 0L, totalBytes = 0L)
        }
    }

    suspend fun downloadAndInstall() {
        val release = _uiState.value.availableRelease ?: return
        cancelDownloadFlag.set(false)
        pendingInstallApk = null
        initCleanupJob.cancelAndJoin()
        withContext(ioDispatcher) {
            cleanupUpdatesDir()
        }

        _uiState.update {
            it.copy(
                downloading = true,
                installing = false,
                downloadedBytes = 0L,
                totalBytes = release.apkSizeBytes,
                needsUnknownSourcesPermission = false,
                errorMessage = null,
                statusMessage = null
            )
        }

        val targetFile = File(updatesDir, OtaModuleTarget.PHONE.assetFileName)
        val downloadRes = try {
            otaClient.downloadApk(
                url = release.apkUrl,
                destFile = targetFile,
                expectedSizeBytes = release.apkSizeBytes,
                userAgentVersion = currentVersionNameProvider(),
                onProgress = { read, total ->
                    _uiState.update { st -> st.copy(downloadedBytes = read, totalBytes = total) }
                },
                isCancelled = { cancelDownloadFlag.get() }
            )
        } catch (ce: CancellationException) {
            _uiState.update { it.copy(downloading = false) }
            throw ce
        }

        when (downloadRes) {
            is OtaDownloadResult.Cancelled -> {
                withContext(ioDispatcher) { cleanupUpdatesDir() }
                _uiState.update { it.copy(downloading = false) }
                return
            }
            is OtaDownloadResult.Error -> {
                withContext(ioDispatcher) { cleanupUpdatesDir() }
                _uiState.update { it.copy(downloading = false, errorMessage = downloadRes.message) }
                return
            }
            is OtaDownloadResult.Success -> Unit
        }

        val validation = withContext(ioDispatcher) { apkValidator(targetFile) }
        if (validation is ApkValidationResult.Invalid) {
            withContext(ioDispatcher) { cleanupUpdatesDir() }
            _uiState.update {
                it.copy(downloading = false, installing = false, errorMessage = validation.reason)
            }
            return
        }

        _uiState.update { it.copy(downloading = false, installing = true) }

        if (canUseShizukuInstall()) {
            val shizukuError = withContext(ioDispatcher) {
                runCatching {
                    ParcelFileDescriptor.open(targetFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        installViaShizuku(pfd, targetFile.length())
                    }
                }.getOrElse { it.message ?: "Shizuku install failed" }
            }
            if (shizukuError == null) {
                withContext(ioDispatcher) { cleanupUpdatesDir() }
                pendingInstallApk = null
                _uiState.update {
                    it.copy(
                        installing = false,
                        errorMessage = null,
                        statusMessage = "OK"
                    )
                }
                return
            }
        }

        installViaSystemPackageInstaller(targetFile)
    }

    fun onResumeCheckPendingInstall() {
        val pending = pendingInstallApk ?: return
        if (!pending.isFile || !canRequestPackageInstalls()) return
        installViaSystemPackageInstaller(pending)
    }

    private fun installViaSystemPackageInstaller(apkFile: File) {
        if (!canRequestPackageInstalls()) {
            pendingInstallApk = apkFile
            _uiState.update {
                it.copy(
                    downloading = false,
                    installing = false,
                    needsUnknownSourcesPermission = true,
                    errorMessage = null
                )
            }
            return
        }
        pendingInstallApk = null
        var launchFailureMessage: String? = null
        val launched = runCatching {
            val uri = apkUriProvider(apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val ok = intentLauncher(intent)
            if (!ok) launchFailureMessage = "Unable to launch package installer"
            ok
        }.getOrElse { t ->
            launchFailureMessage = "${t.javaClass.simpleName}: ${t.message}"
            false
        }

        _uiState.update {
            it.copy(
                downloading = false,
                installing = false,
                needsUnknownSourcesPermission = false,
                errorMessage = if (launched) null else launchFailureMessage
            )
        }
    }

    fun openUnknownSourcesSettings(): Boolean {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intentLauncher(intent)
    }

    fun openReleasesInBrowser(): Boolean {
        val candidate = _uiState.value.availableRelease?.htmlUrl
            ?.takeIf { OtaUrlSecurity.isTrustedDownloadUrl(it) }
            ?: GitHubOtaClient.RELEASES_PAGE_URL
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(candidate))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intentLauncher(intent)
    }

    companion object {
        private const val PREFS_NAME = "wavebridge_ota"
        private const val KEY_AUTO_CHECK_ENABLED = "ota_auto_check_enabled"
        private const val KEY_INCLUDE_PRERELEASES = "ota_include_prereleases"
        private const val KEY_LAST_CHECKED_WALL_MS = "ota_last_checked_wall_ms"
        private const val KEY_DISMISSED_TAG = "ota_dismissed_tag"
    }
}
