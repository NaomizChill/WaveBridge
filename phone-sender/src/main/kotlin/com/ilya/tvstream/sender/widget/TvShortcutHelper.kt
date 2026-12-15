package com.ilya.tvstream.sender.widget

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.ilya.tvstream.sender.R
import com.ilya.tvstream.sender.StartCaptureTrampolineActivity
import com.ilya.tvstream.sender.service.PairedTvTarget

sealed interface PinShortcutOutcome {
    data class Requested(val label: String) : PinShortcutOutcome
    data object Unsupported : PinShortcutOutcome
}

object TvShortcutHelper {

    fun buildShortcutId(target: PairedTvTarget): String {
        val rawKey = (target.btAddress ?: target.lastLanIp ?: target.name).lowercase()
        val slug = rawKey.replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "tv" }
        return "tv_${slug.take(36)}"
    }

    fun buildShortcutIntent(context: Context, target: PairedTvTarget): Intent =
        Intent(context, StartCaptureTrampolineActivity::class.java).apply {
            action = StartCaptureTrampolineActivity.ACTION_PINNED_TV_SHORTCUT
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(StartCaptureTrampolineActivity.EXTRA_TOGGLE_IF_ACTIVE, true)
            putExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_NAME, target.name)
            target.lastLanIp?.takeIf { it.isNotBlank() }?.let {
                putExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_HOST, it)
                putExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_PORT, target.lanPort)
            }
            target.btAddress?.takeIf { it.isNotBlank() }?.let {
                putExtra(StartCaptureTrampolineActivity.EXTRA_TARGET_BT_ADDR, it)
            }
        }

    fun buildPinnedShortcutInfo(context: Context, target: PairedTvTarget): ShortcutInfoCompat {
        val cleanName = target.name.trim().ifEmpty { target.lastLanIp ?: "TV" }
        val longLabel = context.getString(R.string.phone_pinned_shortcut_long, cleanName)
        val shortName = if (cleanName.length <= 16) cleanName else cleanName.take(15).trimEnd() + "…"
        val shortLabel = context.getString(R.string.phone_pinned_shortcut_short, shortName)
        return ShortcutInfoCompat.Builder(context, buildShortcutId(target))
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(buildShortcutIntent(context, target))
            .build()
    }

    fun pinShortcutForTarget(context: Context, target: PairedTvTarget): PinShortcutOutcome {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return PinShortcutOutcome.Unsupported
        }
        val info = buildPinnedShortcutInfo(context, target)
        val accepted = ShortcutManagerCompat.requestPinShortcut(context, info, null)
        return if (accepted) {
            PinShortcutOutcome.Requested(info.longLabel?.toString() ?: target.name)
        } else {
            PinShortcutOutcome.Unsupported
        }
    }
}
