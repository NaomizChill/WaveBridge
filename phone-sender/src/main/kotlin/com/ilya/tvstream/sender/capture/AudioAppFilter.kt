package com.ilya.tvstream.sender.capture

import android.content.Intent
import android.content.pm.PackageManager
import com.ilya.tvstream.sender.metadata.ActiveMediaAppInfo

enum class AudioAppFilterMode(val shizukuCode: Int) {
    ALL_MEDIA(0),
    INCLUDE_SELECTED(1),
    EXCLUDE_SELECTED(2);

    companion object {
        fun fromNameOrNull(raw: String?): AudioAppFilterMode? =
            entries.firstOrNull { it.name == raw }

        fun fromShizukuCode(code: Int): AudioAppFilterMode =
            entries.firstOrNull { it.shizukuCode == code } ?: ALL_MEDIA
    }
}

data class SelectableAudioApp(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isActiveMediaSession: Boolean = false,
    val isCurrentlyPlaying: Boolean = false
)

sealed interface ResolvedAudioAppFilter {
    data object AllMedia : ResolvedAudioAppFilter

    data class IncludeUids(val uids: IntArray) : ResolvedAudioAppFilter {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is IncludeUids) return false
            return uids.contentEquals(other.uids)
        }

        override fun hashCode(): Int = uids.contentHashCode()
    }

    data class ExcludeUids(val uids: IntArray) : ResolvedAudioAppFilter {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ExcludeUids) return false
            return uids.contentEquals(other.uids)
        }

        override fun hashCode(): Int = uids.contentHashCode()
    }

    data class InvalidEmptySelection(val missingPackages: List<String>) : ResolvedAudioAppFilter
}

object AudioAppFilterResolver {
    fun resolveForCapture(
        mode: AudioAppFilterMode,
        selectedPackages: Set<String>,
        uidLookup: (String) -> Int?
    ): ResolvedAudioAppFilter {
        if (mode == AudioAppFilterMode.ALL_MEDIA) {
            return ResolvedAudioAppFilter.AllMedia
        }
        val cleanPackages = selectedPackages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val resolvedUids = LinkedHashSet<Int>(cleanPackages.size)
        val missing = mutableListOf<String>()
        for (pkg in cleanPackages) {
            val uid = uidLookup(pkg)
            if (uid != null && uid > 0) {
                resolvedUids += uid
            } else {
                missing += pkg
            }
        }
        return when (mode) {
            AudioAppFilterMode.ALL_MEDIA -> ResolvedAudioAppFilter.AllMedia
            AudioAppFilterMode.INCLUDE_SELECTED -> {
                if (resolvedUids.isEmpty()) {
                    ResolvedAudioAppFilter.InvalidEmptySelection(missing)
                } else {
                    ResolvedAudioAppFilter.IncludeUids(resolvedUids.toIntArray())
                }
            }
            AudioAppFilterMode.EXCLUDE_SELECTED -> {
                if (resolvedUids.isEmpty()) {
                    ResolvedAudioAppFilter.AllMedia
                } else {
                    ResolvedAudioAppFilter.ExcludeUids(resolvedUids.toIntArray())
                }
            }
        }
    }

    fun resolvePackageUid(packageManager: PackageManager, packageName: String): Int? =
        runCatching {
            packageManager.getApplicationInfo(packageName, 0).uid.takeIf { it > 0 }
        }.getOrNull()

    fun loadSelectableAudioApps(
        packageManager: PackageManager,
        activeMediaApps: List<ActiveMediaAppInfo>,
        selfPackageName: String
    ): List<SelectableAudioApp> {
        val activeByPkg = activeMediaApps.associateBy { it.packageName }
        val collected = LinkedHashMap<String, SelectableAudioApp>()

        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val launcherMatches = runCatching {
            packageManager.queryIntentActivities(launcherIntent, 0)
        }.getOrDefault(emptyList())

        for (resolveInfo in launcherMatches) {
            val appInfo = resolveInfo.activityInfo?.applicationInfo ?: continue
            val pkg = appInfo.packageName ?: continue
            if (pkg == selfPackageName || collected.containsKey(pkg)) continue
            val uid = appInfo.uid
            if (uid <= 0) continue
            val label = runCatching {
                resolveInfo.loadLabel(packageManager)?.toString()?.trim()
            }.getOrNull().takeUnless { it.isNullOrBlank() }
                ?: runCatching { packageManager.getApplicationLabel(appInfo).toString().trim() }.getOrNull()
                ?: pkg
            val active = activeByPkg[pkg]
            collected[pkg] = SelectableAudioApp(
                packageName = pkg,
                label = label,
                uid = uid,
                isActiveMediaSession = active != null,
                isCurrentlyPlaying = active?.isPlaying == true
            )
        }

        // Also include any active media session packages that might not expose a LAUNCHER activity
        for (active in activeMediaApps) {
            val pkg = active.packageName
            if (pkg == selfPackageName || collected.containsKey(pkg)) continue
            val appInfo = runCatching { packageManager.getApplicationInfo(pkg, 0) }.getOrNull() ?: continue
            val uid = appInfo.uid
            if (uid <= 0) continue
            val label = runCatching {
                packageManager.getApplicationLabel(appInfo).toString().trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: pkg
            collected[pkg] = SelectableAudioApp(
                packageName = pkg,
                label = label,
                uid = uid,
                isActiveMediaSession = true,
                isCurrentlyPlaying = active.isPlaying
            )
        }

        return collected.values.sortedWith(
            compareByDescending<SelectableAudioApp> { it.isCurrentlyPlaying }
                .thenByDescending { it.isActiveMediaSession }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.label }
                .thenBy { it.packageName }
        )
    }
}
