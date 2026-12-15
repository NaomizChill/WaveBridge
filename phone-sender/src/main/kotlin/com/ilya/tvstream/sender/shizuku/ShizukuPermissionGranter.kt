package com.ilya.tvstream.sender.shizuku

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.ilya.tvstream.sender.BuildConfig
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ShizukuPermissionGrantReport(
    val authorized: Boolean = false,
    val errorMessage: String? = null,
    val recordAudioGranted: Boolean = false,
    val bluetoothConnectGranted: Boolean = false,
    val postNotificationsGranted: Boolean = false,
    val restrictedSettingsAllowed: Boolean = false,
    val notificationListenerAllowed: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val accessibilityBlockedByFirmware: Boolean = false,
    val accessibilityDetail: String? = null
) {
    fun allGranted(): Boolean =
        authorized &&
            recordAudioGranted &&
            bluetoothConnectGranted &&
            postNotificationsGranted &&
            restrictedSettingsAllowed &&
            notificationListenerAllowed &&
            batteryOptimizationIgnored &&
            accessibilityEnabled

    fun toWireJson(): String = reportJson.encodeToString(this)

    companion object {
        private val reportJson = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun fromWireJson(raw: String?): ShizukuPermissionGrantReport? {
            val trimmed = raw?.trim()?.takeIf { it.startsWith("{") } ?: return null
            return runCatching { reportJson.decodeFromString<ShizukuPermissionGrantReport>(trimmed) }.getOrNull()
        }
    }
}

object ShizukuPermissionGranter {
    const val TARGET_PACKAGE: String = BuildConfig.APPLICATION_ID
    const val NOTIFICATION_LISTENER_COMPONENT: String =
        "$TARGET_PACKAGE/com.ilya.tvstream.sender.metadata.WaveBridgeNotificationListener"
    const val ACCESSIBILITY_SERVICE_COMPONENT: String =
        "$TARGET_PACKAGE/com.ilya.tvstream.sender.service.WaveBridgeVolumeAccessibilityService"
    const val ACCESSIBILITY_SERVICE_SHORT_COMPONENT: String =
        "$TARGET_PACKAGE/.service.WaveBridgeVolumeAccessibilityService"

    data class CommandOutput(
        val exitCode: Int,
        val output: String
    )

    fun interface CommandRunner {
        fun run(argv: List<String>): CommandOutput
    }

    fun runDirectCommand(argv: List<String>, timeoutSeconds: Long = 10L): CommandOutput {
        return try {
            val process = ProcessBuilder(argv)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return CommandOutput(-1, "Timed out executing ${argv.firstOrNull().orEmpty()}")
            }
            val output = runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
            }.getOrDefault("")
            CommandOutput(process.exitValue(), output)
        } catch (t: Throwable) {
            CommandOutput(-1, t.message ?: t.javaClass.simpleName)
        }
    }

    fun containsAccessibilityComponent(rawServices: String?): Boolean {
        val entries = parseAccessibilityServices(rawServices)
        return entries.any { entry ->
            entry == ACCESSIBILITY_SERVICE_COMPONENT || entry == ACCESSIBILITY_SERVICE_SHORT_COMPONENT
        }
    }

    /**
     * Merges [ACCESSIBILITY_SERVICE_COMPONENT] into existing colon-separated enabled services
     * without removing existing services (e.g., TalkBack, Shizuku pairing service).
     * Returns `(mergedSettingValue, wasAlreadyPresent)`.
     */
    fun mergeAccessibilityServices(currentRaw: String?): Pair<String, Boolean> {
        val entries = parseAccessibilityServices(currentRaw)
        val alreadyPresent = entries.any { entry ->
            entry == ACCESSIBILITY_SERVICE_COMPONENT || entry == ACCESSIBILITY_SERVICE_SHORT_COMPONENT
        }
        if (alreadyPresent) {
            return entries.joinToString(":") to true
        }
        val merged = (entries + ACCESSIBILITY_SERVICE_COMPONENT).joinToString(":")
        return merged to false
    }

    private fun parseAccessibilityServices(raw: String?): List<String> {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) {
            return emptyList()
        }
        return trimmed
            .split(':')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
            .distinct()
    }

    fun executeBatchGrant(
        context: Context?,
        sdkInt: Int = Build.VERSION.SDK_INT,
        runner: CommandRunner = CommandRunner { runDirectCommand(it) },
        permissionChecker: (String) -> Boolean = { perm ->
            context?.packageManager?.checkPermission(perm, TARGET_PACKAGE) == PackageManager.PERMISSION_GRANTED
        }
    ): ShizukuPermissionGrantReport {
        val recCmd = runner.run(listOf("pm", "grant", TARGET_PACKAGE, Manifest.permission.RECORD_AUDIO))
        val recordOk = recCmd.exitCode == 0 || permissionChecker(Manifest.permission.RECORD_AUDIO)

        val btOk = if (sdkInt >= Build.VERSION_CODES.S) {
            val btCmd = runner.run(listOf("pm", "grant", TARGET_PACKAGE, Manifest.permission.BLUETOOTH_CONNECT))
            btCmd.exitCode == 0 || permissionChecker(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            true
        }

        val notifOk = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            val notifCmd = runner.run(listOf("pm", "grant", TARGET_PACKAGE, Manifest.permission.POST_NOTIFICATIONS))
            notifCmd.exitCode == 0 || permissionChecker(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }

        val restrictedOk = if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
            val appOpsCmd = runner.run(listOf("appops", "set", TARGET_PACKAGE, "ACCESS_RESTRICTED_SETTINGS", "allow"))
            appOpsCmd.exitCode == 0
        } else {
            true
        }

        val listenerCmd = runner.run(
            listOf("cmd", "notification", "allow_listener", NOTIFICATION_LISTENER_COMPONENT)
        )
        val listenerOk = listenerCmd.exitCode == 0

        val batteryCmd = runner.run(
            listOf("dumpsys", "deviceidle", "whitelist", "+$TARGET_PACKAGE")
        )
        val batteryOk = batteryCmd.exitCode == 0

        val a11yOutcome = tryEnableAccessibilityService(runner)

        return ShizukuPermissionGrantReport(
            authorized = true,
            errorMessage = null,
            recordAudioGranted = recordOk,
            bluetoothConnectGranted = btOk,
            postNotificationsGranted = notifOk,
            restrictedSettingsAllowed = restrictedOk,
            notificationListenerAllowed = listenerOk,
            batteryOptimizationIgnored = batteryOk,
            accessibilityEnabled = a11yOutcome.enabled,
            accessibilityBlockedByFirmware = a11yOutcome.blockedByFirmware,
            accessibilityDetail = a11yOutcome.detail
        )
    }

    private data class AccessibilityOutcome(
        val enabled: Boolean,
        val blockedByFirmware: Boolean,
        val detail: String? = null
    )

    private fun tryEnableAccessibilityService(runner: CommandRunner): AccessibilityOutcome {
        val currentGet = runner.run(listOf("settings", "get", "secure", "enabled_accessibility_services"))
        if (currentGet.exitCode != 0) {
            return AccessibilityOutcome(
                enabled = false,
                blockedByFirmware = true,
                detail = currentGet.output.ifBlank { "settings get failed (${currentGet.exitCode})" }
            )
        }

        val (mergedServices, alreadyPresent) = mergeAccessibilityServices(currentGet.output)
        if (!alreadyPresent) {
            val putServices = runner.run(
                listOf("settings", "put", "secure", "enabled_accessibility_services", mergedServices)
            )
            if (putServices.exitCode != 0 ||
                putServices.output.contains("SecurityException", ignoreCase = true) ||
                putServices.output.contains("Exception", ignoreCase = true)
            ) {
                return AccessibilityOutcome(
                    enabled = false,
                    blockedByFirmware = true,
                    detail = putServices.output.ifBlank { "settings put blocked (${putServices.exitCode})" }
                )
            }
        }

        val enableFlag = runner.run(listOf("settings", "put", "secure", "accessibility_enabled", "1"))
        if (enableFlag.exitCode != 0 ||
            enableFlag.output.contains("SecurityException", ignoreCase = true) ||
            enableFlag.output.contains("Exception", ignoreCase = true)
        ) {
            return AccessibilityOutcome(
                enabled = false,
                blockedByFirmware = true,
                detail = enableFlag.output.ifBlank { "accessibility_enabled write blocked (${enableFlag.exitCode})" }
            )
        }

        val verifyServices = runner.run(listOf("settings", "get", "secure", "enabled_accessibility_services"))
        val verifyFlag = runner.run(listOf("settings", "get", "secure", "accessibility_enabled"))
        val isListed = verifyServices.exitCode == 0 && containsAccessibilityComponent(verifyServices.output)
        val isMasterOn = verifyFlag.exitCode == 0 && verifyFlag.output.trim() == "1"
        return if (isListed && isMasterOn) {
            AccessibilityOutcome(enabled = true, blockedByFirmware = false)
        } else {
            AccessibilityOutcome(
                enabled = false,
                blockedByFirmware = true,
                detail = verifyServices.output.ifBlank { "Firmware did not persist Accessibility setting" }
            )
        }
    }
}
