package com.ilya.tvstream.receiver.audio

import android.content.Context
import android.media.AudioManager
import android.os.Build
import com.ilya.tvstream.shared.audio.VolumeGainMath

data class SystemVolumeState(
    val effectivePercent: Int,
    val muted: Boolean,
    val isFixed: Boolean
)

class TvSystemVolumeController(
    private val audioManager: AudioManager,
    private val isFixedChecker: () -> Boolean = { audioManager.isVolumeFixed },
    private val streamIndexReader: () -> Int = { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) },
    private val streamIndexWriter: (Int) -> Unit = { idx -> audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0) }
) {
    constructor(context: Context) : this(
        audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    )

    fun readState(): SystemVolumeState {
        val isFixed = runCatching { isFixedChecker() }.getOrDefault(false)
        val minIndex = streamMinVolume()
        val maxIndex = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(15)
        val curIndex = runCatching { streamIndexReader() }.getOrDefault(maxIndex)
        val muted = isStreamMuted(curIndex, minIndex)
        val percent = if (isFixed) 100 else VolumeGainMath.systemIndexToPercent(curIndex, minIndex, maxIndex)
        return SystemVolumeState(effectivePercent = percent, muted = muted, isFixed = isFixed)
    }

    fun applyVolume(percent: Int, muted: Boolean): SystemVolumeState {
        val isFixed = runCatching { isFixedChecker() }.getOrDefault(false)
        if (isFixed) {
            return readState().copy(isFixed = true)
        }
        val clampedPercent = percent.coerceIn(0, 100)
        val minIndex = streamMinVolume()
        val maxIndex = runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(15)
        val beforeIndex = runCatching { streamIndexReader() }.getOrDefault(maxIndex)
        val targetIndex = VolumeGainMath.percentToSystemIndex(
            percent = clampedPercent,
            minIndex = minIndex,
            maxIndex = maxIndex,
            muted = muted
        )
        runCatching {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                0
            )
            streamIndexWriter(targetIndex)
        }
        val actualIndex = runCatching { streamIndexReader() }.getOrDefault(targetIndex)
        val readOnlyHal = targetIndex != beforeIndex && actualIndex == beforeIndex
        val resolvedIndex = if (readOnlyHal) actualIndex else targetIndex
        val effectivePercent = VolumeGainMath.systemIndexToPercent(resolvedIndex, minIndex, maxIndex)
        val effectiveMuted = if (readOnlyHal) isStreamMuted(actualIndex, minIndex) else muted || isStreamMuted(resolvedIndex, minIndex)
        return SystemVolumeState(effectivePercent = effectivePercent, muted = effectiveMuted, isFixed = readOnlyHal)
    }

    private fun streamMinVolume(): Int =
        runCatching { audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)

    private fun isStreamMuted(curIndex: Int, minIndex: Int): Boolean {
        val flagMuted = runCatching { audioManager.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
        return flagMuted || curIndex <= minIndex
    }
}
