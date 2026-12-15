package com.ilya.tvstream.sender

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import com.ilya.tvstream.sender.audio.OpusEncoderEngine
import com.ilya.tvstream.sender.capture.AudioAppFilterMode
import com.ilya.tvstream.sender.capture.AudioAppFilterResolver
import com.ilya.tvstream.sender.capture.AudioCaptureController
import com.ilya.tvstream.sender.capture.ResolvedAudioAppFilter
import com.ilya.tvstream.sender.shizuku.ShizukuAudioUserService
import com.ilya.tvstream.shared.protocol.AudioCodecMode
import com.ilya.tvstream.shared.protocol.AudioFrameFlags
import com.ilya.tvstream.shared.protocol.AudioFramePacket
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneAudioCaptureTest {

    private fun registerOpusEncoderShadow() {
        val caps = MediaCodecInfo.CodecCapabilities.createFromProfileLevel(MediaFormat.MIMETYPE_AUDIO_OPUS, 0, 0)
        ShadowMediaCodecList.addCodec(
            MediaCodecInfoBuilder.newBuilder()
                .setName("c2.android.opus.encoder")
                .setIsEncoder(true)
                .setCapabilities(caps)
                .build()
        )
        ShadowMediaCodec.addEncoder(
            "c2.android.opus.encoder",
            ShadowMediaCodec.CodecConfig(8192, 4096) { input, output ->
                val remaining = input.remaining()
                if (remaining > 0) {
                    output.put(byteArrayOf(0x4F, 0x50, 0x55, 0x53))
                    input.position(input.limit())
                }
            }
        )
    }

    @Test
    fun opusEncoderStartsEncodesAndRecreatesOnBitrateChange() {
        registerOpusEncoderShadow()
        var factoryCalls = 0
        val encoder = OpusEncoderEngine(
            codecFactory = {
                factoryCalls++
                MediaCodec.createByCodecName("c2.android.opus.encoder")
            }
        )

        assertNull(encoder.encodeFrame20ms(ShortArray(0), 0L, 192))
        assertTrue(encoder.ensureStarted(192))
        assertEquals(192_000, encoder.currentBitrateBpsForTest())
        assertEquals(1, factoryCalls)

        val pcm = ShortArray(960 * 2) { 1000 }
        val encoded = encoder.encodeFrame20ms(pcm, 20_000L, 192)
        assertTrue(encoded != null && encoded.isNotEmpty())

        // Changing bitrate must recreate encoder (never depend on PARAMETER_KEY_VIDEO_BITRATE)
        assertTrue(encoder.ensureStarted(256))
        assertEquals(256_000, encoder.currentBitrateBpsForTest())
        assertEquals(2, factoryCalls)

        encoder.release()
    }

    @Test
    fun captureControllerProcessesOpusPcmDtxPauseAndPipeModeShrinkSafely() {
        registerOpusEncoderShadow()
        var nowMs = 1_000L
        var nowNs = 1_000_000L
        val packets = mutableListOf<AudioFramePacket>()
        val errors = mutableListOf<String>()

        val controller = AudioCaptureController(
            sampleRateHz = 48_000,
            channels = 2,
            encoder = OpusEncoderEngine { MediaCodec.createByCodecName("c2.android.opus.encoder") },
            clockElapsedMs = { nowMs },
            clockElapsedNanos = { nowNs },
            onEncodedPacket = { packets += it },
            onCaptureError = { errors += it }
        )

        // 1) Audible 20ms Opus -> emits with DISCONTINUITY first, normal second
        val loud20ms = ShortArray(960 * 2) { 5000 }
        controller.processCapturedPcm(loud20ms, 20)
        assertEquals(1, packets.size)
        assertTrue((packets[0].flags and AudioFrameFlags.DISCONTINUITY) != 0)
        assertEquals(0, packets[0].flags and AudioFrameFlags.RAW_PCM_10MS)

        nowMs += 20L
        nowNs += 20_000_000L
        controller.processCapturedPcm(loud20ms, 20)
        assertEquals(2, packets.size)
        assertEquals(0, packets[1].flags and AudioFrameFlags.DISCONTINUITY)

        // 2) Quiet dialogue pauses (< 1800ms) keep SEND_AUDIO continuous; sustained silence >= 1800ms enters SILENCE_DTX
        val quiet20ms = ShortArray(960 * 2) { 4 }
        nowMs += 20L
        controller.processCapturedPcm(quiet20ms, 20)
        assertEquals(3, packets.size)
        assertEquals(0, packets[2].flags and AudioFrameFlags.SILENCE_DTX)

        nowMs += 900L // 900ms quiet speech pause -> still sends audio smoothly without DTX cut!
        controller.processCapturedPcm(quiet20ms, 20)
        assertEquals(4, packets.size)
        assertEquals(0, packets[3].flags and AudioFrameFlags.SILENCE_DTX)

        nowMs += 1_000L // >= 1800ms total quiet -> transitions to SILENCE_DTX
        controller.processCapturedPcm(quiet20ms, 20)
        assertEquals(5, packets.size)
        assertTrue((packets[4].flags and AudioFrameFlags.SILENCE_DTX) != 0)

        // Loud word resumes immediately without dropping
        nowMs += 20L
        controller.processCapturedPcm(loud20ms, 20)
        assertEquals(6, packets.size)
        assertEquals(0, packets[5].flags and AudioFrameFlags.SILENCE_DTX)

        // externalPaused starts silence holdover on first paused call, then emits SILENCE_DTX after >= 400ms
        controller.externalPaused = true
        nowMs += 20L
        controller.processCapturedPcm(loud20ms, 20)
        assertEquals(6, packets.size)
        nowMs += 450L
        controller.processCapturedPcm(loud20ms, 20)
        assertEquals(7, packets.size)
        assertTrue((packets[6].flags and AudioFrameFlags.SILENCE_DTX) != 0)
        controller.externalPaused = false

        // 3) Pipe loop test: feed 35ms in OPUS_20MS; once frame #1 (20ms) emits, switch codecMode -> PCM_10MS!
        // Remaining 15ms (accOffset = 1440 shorts > targetSize = 960 shorts) exercises shrink without negative copyInto!
        var switchOnPacket: AudioCaptureController? = null
        val packets2 = mutableListOf<AudioFramePacket>()
        val errors2 = mutableListOf<String>()
        val pipeController = AudioCaptureController(
            sampleRateHz = 48_000,
            channels = 2,
            encoder = OpusEncoderEngine { MediaCodec.createByCodecName("c2.android.opus.encoder") },
            clockElapsedMs = { nowMs },
            clockElapsedNanos = { nowNs },
            onEncodedPacket = { pkt ->
                packets2 += pkt
                if (packets2.size == 1) {
                    switchOnPacket?.codecMode = AudioCodecMode.PCM_10MS
                }
            },
            onCaptureError = { errors2 += it }
        )
        switchOnPacket = pipeController

        val rawChunkBytes = ByteArrayOutputStream().apply {
            val out = DataOutputStream(this)
            // 35ms = 1680 stereo frames = 3360 shorts = 6720 bytes + 1 odd trailing byte
            val bb = ByteBuffer.allocate(6720).order(ByteOrder.LITTLE_ENDIAN)
            repeat(3360) { bb.putShort(6000) }
            val payloadWithOddByte = bb.array() + byteArrayOf(0x7F)
            out.writeInt(payloadWithOddByte.size)
            out.write(payloadWithOddByte)
            // Send 5ms (480 shorts = 960 bytes) to finish remaining 5ms+5ms -> second 10ms frame!
            val bbTail = ByteBuffer.allocate(960).order(ByteOrder.LITTLE_ENDIAN)
            repeat(480) { bbTail.putShort(6000) }
            out.writeInt(bbTail.array().size)
            out.write(bbTail.array())
            out.writeInt(-5)
            out.flush()
        }.toByteArray()

        pipeController.pumpShizukuPipeLoop(DataInputStream(ByteArrayInputStream(rawChunkBytes)), standaloneForTest = true)
        assertEquals(3, packets2.size) // 1x 20ms Opus + 2x 10ms PCM
        assertEquals(0, packets2[0].flags and AudioFrameFlags.RAW_PCM_10MS)
        assertTrue((packets2[1].flags and AudioFrameFlags.RAW_PCM_10MS) != 0)
        assertTrue((packets2[2].flags and AudioFrameFlags.RAW_PCM_10MS) != 0)
        assertTrue(errors2.any { it.contains("Invalid Shizuku packet") })

        // Verify Android ParcelFileDescriptor pipe path starts and stops
        val pipe = ParcelFileDescriptor.createPipe()
        controller.startShizukuPipeCapture(pipe[0])
        pipe[1].close()
        Thread.sleep(60)
        controller.stop()
    }

    @Test
    fun shizukuExactZeroPcmEmitsHintAfterTwoSecondsAndClearsOnAudibleOrPause() {
        registerOpusEncoderShadow()
        var nowMs = 10_000L
        var nowNs = 10_000_000L
        val hintStates = mutableListOf<Boolean>()

        val controller = AudioCaptureController(
            sampleRateHz = 48_000,
            channels = 2,
            encoder = OpusEncoderEngine { MediaCodec.createByCodecName("c2.android.opus.encoder") },
            clockElapsedMs = { nowMs },
            clockElapsedNanos = { nowNs },
            onEncodedPacket = {},
            onCaptureError = {},
            onShizukuZeroPcmHintChanged = { hintStates += it }
        )

        val zero20ms = ShortArray(960 * 2) { 0 }
        val loud20ms = ShortArray(960 * 2) { 1200 }

        // Even 3s of zero PCM in MediaProjection (non-Shizuku) must NOT trigger Shizuku MMAP hint
        controller.isShizukuCapture = false
        controller.processCapturedPcm(zero20ms, 20)
        nowMs += 2_500L
        controller.processCapturedPcm(zero20ms, 20)
        assertTrue(hintStates.isEmpty())

        // In Shizuku mode, 1.5s of exact zero does not yet trigger; >= 2.0s triggers hint = true
        controller.isShizukuCapture = true
        nowMs += 20L
        controller.processCapturedPcm(zero20ms, 20)
        nowMs += 1_500L
        controller.processCapturedPcm(zero20ms, 20)
        assertTrue(hintStates.isEmpty())

        nowMs += 600L // 2.1s uninterrupted zero PCM
        controller.processCapturedPcm(zero20ms, 20)
        assertEquals(listOf(true), hintStates)

        // Audible non-zero sample clears hint immediately
        nowMs += 20L
        controller.processCapturedPcm(loud20ms, 20)
        assertEquals(listOf(true, false), hintStates)

        // Triggers again after another 2s of zero, and external pause clears it
        nowMs += 20L
        controller.processCapturedPcm(zero20ms, 20)
        nowMs += 2_100L
        controller.processCapturedPcm(zero20ms, 20)
        assertEquals(listOf(true, false, true), hintStates)

        controller.externalPaused = true
        nowMs += 20L
        controller.processCapturedPcm(zero20ms, 20)
        assertEquals(listOf(true, false, true, false), hintStates)
    }

    @Test
    fun shizukuPipeBeginStopPreventsPipeClosedErrorOnIntentionalStop() {
        registerOpusEncoderShadow()
        val errors = mutableListOf<String>()
        val controller = AudioCaptureController(
            sampleRateHz = 48_000,
            channels = 2,
            encoder = OpusEncoderEngine { MediaCodec.createByCodecName("c2.android.opus.encoder") },
            onEncodedPacket = {},
            onCaptureError = { errors += it }
        )

        val pipeIn = java.io.PipedInputStream()
        val pipeOut = java.io.PipedOutputStream(pipeIn)
        val started = java.util.concurrent.CountDownLatch(1)
        val worker = Thread {
            started.countDown()
            controller.pumpShizukuPipeLoop(DataInputStream(pipeIn), standaloneForTest = true)
        }
        worker.start()
        assertTrue(started.await(1, java.util.concurrent.TimeUnit.SECONDS))
        Thread.sleep(40)

        // Intentional stop must clear running flag before closing the pipe so EOF does not report an error
        controller.beginStop()
        pipeOut.close()
        worker.join(1000)
        controller.stop()
        org.junit.Assert.assertFalse(worker.isAlive)
        assertTrue("Expected no error after beginStop(), got $errors", errors.isEmpty())

        // Unintentional pipe close while still running MUST still report an error
        val pipeInCrash = java.io.PipedInputStream()
        val pipeOutCrash = java.io.PipedOutputStream(pipeInCrash)
        val crashStarted = java.util.concurrent.CountDownLatch(1)
        val crashWorker = Thread {
            crashStarted.countDown()
            controller.pumpShizukuPipeLoop(DataInputStream(pipeInCrash), standaloneForTest = true)
        }
        crashWorker.start()
        assertTrue(crashStarted.await(1, java.util.concurrent.TimeUnit.SECONDS))
        Thread.sleep(40)
        pipeOutCrash.close()
        crashWorker.join(1000)
        org.junit.Assert.assertFalse(crashWorker.isAlive)
        assertEquals(listOf("Shizuku pipe closed"), errors)
        controller.stop()
    }

    @Test
    fun opusEncoderAppliesLossyHeadroomRetriesInputAndLosslessPcmStaysBitTransparent() {
        val capturedEncoderInputs = mutableListOf<ShortArray>()
        val caps = MediaCodecInfo.CodecCapabilities.createFromProfileLevel(MediaFormat.MIMETYPE_AUDIO_OPUS, 0, 0)
        ShadowMediaCodecList.addCodec(
            MediaCodecInfoBuilder.newBuilder()
                .setName("c2.android.opus.encoder")
                .setIsEncoder(true)
                .setCapabilities(caps)
                .build()
        )
        ShadowMediaCodec.addEncoder(
            "c2.android.opus.encoder",
            ShadowMediaCodec.CodecConfig(8192, 4096) { input, output ->
                val shortBuf = input.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val arr = ShortArray(shortBuf.remaining())
                shortBuf.get(arr)
                capturedEncoderInputs += arr
                output.put(byteArrayOf(0x4F, 0x50, 0x55, 0x53))
                input.position(input.limit())
            }
        )

        val encoder = OpusEncoderEngine { MediaCodec.createByCodecName("c2.android.opus.encoder") }
        val fullScaleHotPcm = ShortArray(960 * 2) { idx -> if (idx % 2 == 0) Short.MAX_VALUE else (-32768).toShort() }
        val encoded = encoder.encodeFrame20ms(fullScaleHotPcm, 20_000L, 256)
        assertTrue(encoded != null && encoded.isNotEmpty())
        val fedSamples = capturedEncoderInputs.single()
        val peakFed = fedSamples.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue(
            "Expected ~-1.2 dB headroom (~28540) fed to Opus encoder for 0 dBFS input, got $peakFed",
            peakFed in 27_900..29_200
        )
        // Caller's input PCM buffer must remain unmodified for spectrum/level consumers
        assertEquals(Short.MAX_VALUE, fullScaleHotPcm[0])
        encoder.release()

        // Lossless PCM 20ms must preserve exact 0 dBFS ±32767 without Opus headroom attenuation
        // and BT fallback (OPUS_20MS with requested bitrateKbps = 1536) must configure Opus at 256 kbps.
        val bitratesUsed = mutableListOf<Int>()
        val losslessEncoder = object {
            val packets = mutableListOf<AudioFramePacket>()
        }
        val probeEncoder = OpusEncoderEngine { MediaCodec.createByCodecName("c2.android.opus.encoder") }
        val controller = AudioCaptureController(
            sampleRateHz = 48_000,
            channels = 2,
            encoder = probeEncoder,
            onEncodedPacket = { losslessEncoder.packets += it },
            onCaptureError = {}
        )
        controller.codecMode = AudioCodecMode.PCM_20MS
        controller.bitrateKbps = 1536
        controller.processCapturedPcm(fullScaleHotPcm, 20)
        assertEquals(1, losslessEncoder.packets.size)
        val rawPkt = losslessEncoder.packets.single()
        assertTrue((rawPkt.flags and AudioFrameFlags.RAW_PCM_20MS) != 0)
        assertEquals(0, rawPkt.flags and AudioFrameFlags.VIDEO_LOW_LATENCY)
        assertEquals(3840, rawPkt.payload.size)
        val firstShort = ((rawPkt.payload[1].toInt() shl 8) or (rawPkt.payload[0].toInt() and 0xFF)).toShort()
        assertEquals(Short.MAX_VALUE, firstShort)

        // Switching to OPUS_20MS with 1536 preference (BT fallback) encodes via Opus at 256 kbps (never 320 kbps!)
        controller.codecMode = AudioCodecMode.OPUS_20MS
        controller.bitrateKbps = 1536
        controller.processCapturedPcm(fullScaleHotPcm, 20)
        bitratesUsed += probeEncoder.currentBitrateBpsForTest()
        assertEquals(listOf(256_000), bitratesUsed)
        controller.stop()
    }

    @Test
    fun rawPcmPoolReusesRecycledPayloadsWithoutAliasingUnrecycledFrames() {
        registerOpusEncoderShadow()
        val packets = mutableListOf<AudioFramePacket>()
        val controller = AudioCaptureController(
            sampleRateHz = 48_000,
            channels = 2,
            encoder = OpusEncoderEngine { MediaCodec.createByCodecName("c2.android.opus.encoder") },
            onEncodedPacket = { packets += it },
            onCaptureError = {}
        )

        // Two unrecycled 10ms frames must retain independent backing arrays
        controller.codecMode = AudioCodecMode.PCM_10MS
        val pcm10a = ShortArray(960) { 1001 }
        val pcm10b = ShortArray(960) { 2002 }
        controller.processCapturedPcm(pcm10a, 10)
        controller.processCapturedPcm(pcm10b, 10)
        val pkt10a = packets[0]
        val pkt10b = packets[1]
        org.junit.Assert.assertNotSame(pkt10a.payload, pkt10b.payload)
        assertEquals(1920, pkt10a.payload.size)
        val first10a = ((pkt10a.payload[1].toInt() shl 8) or (pkt10a.payload[0].toInt() and 0xFF)).toShort()
        assertEquals(1001.toShort(), first10a)

        // Recycling 10ms packet reuses exact ByteArray instance for next 10ms frame
        controller.recyclePcmPayload(pkt10a)
        controller.processCapturedPcm(ShortArray(960) { 3003 }, 10)
        val pkt10Reused = packets[2]
        org.junit.Assert.assertSame(pkt10a.payload, pkt10Reused.payload)
        val updated10 = ((pkt10Reused.payload[1].toInt() shl 8) or (pkt10Reused.payload[0].toInt() and 0xFF)).toShort()
        assertEquals(3003.toShort(), updated10)

        // Separate 20ms pool reuses 3840-byte arrays
        controller.codecMode = AudioCodecMode.PCM_20MS
        controller.processCapturedPcm(ShortArray(1920) { 4004 }, 20)
        controller.processCapturedPcm(ShortArray(1920) { 5005 }, 20)
        val pkt20a = packets[3]
        val pkt20b = packets[4]
        org.junit.Assert.assertNotSame(pkt20a.payload, pkt20b.payload)
        controller.recyclePcmPayload(pkt20a)
        controller.processCapturedPcm(ShortArray(1920) { 6006 }, 20)
        org.junit.Assert.assertSame(pkt20a.payload, packets[5].payload)
        val updated20 = ((packets[5].payload[1].toInt() shl 8) or (packets[5].payload[0].toInt() and 0xFF)).toShort()
        assertEquals(6006.toShort(), updated20)

        controller.stop()
    }

    class FakeMixingRule {
        companion object {
            @JvmField val RULE_MATCH_ATTRIBUTE_USAGE = 1
            @JvmField val RULE_MATCH_UID = 4
            @JvmField val RULE_EXCLUDE_UID = 32772
        }
    }

    open class FakeMixingRuleBuilder {
        val usages = mutableListOf<Int>()
        val matchedUids = mutableListOf<Int>()
        val excludedUids = mutableListOf<Int>()
        var privAllowed = false

        fun addRule(attr: android.media.AudioAttributes, rule: Int) {
            usages += attr.usage
        }

        fun allowPrivilegedPlaybackCapture(allow: Boolean) {
            privAllowed = allow
        }

        open fun addMixRule(rule: Int, prop: Any) {
            when (rule) {
                FakeMixingRule.RULE_MATCH_UID -> matchedUids += (prop as Int)
                FakeMixingRule.RULE_EXCLUDE_UID -> excludedUids += (prop as Int)
                else -> throw IllegalArgumentException("Unexpected rule $rule")
            }
        }

        open fun excludeMixRule(rule: Int, prop: Any) {
            require(rule == FakeMixingRule.RULE_MATCH_UID)
            excludedUids += (prop as Int)
        }
    }

    class LegacyExcludeOnlyBuilder {
        val usages = mutableListOf<Int>()
        val excludedViaAddMix = mutableListOf<Int>()

        fun addRule(attr: android.media.AudioAttributes, rule: Int) {
            usages += attr.usage
        }

        fun addMixRule(rule: Int, prop: Any) {
            if (rule == FakeMixingRule.RULE_EXCLUDE_UID) {
                excludedViaAddMix += (prop as Int)
            }
        }
    }

    class NoUidApiBuilder {
        fun addRule(attr: android.media.AudioAttributes, rule: Int) {}
    }

    @Test
    fun perAppAudioFilterResolverHandlesIncludeExcludeAndDynamicReinstallUids() {
        val currentUids = mutableMapOf(
            "ru.yandex.music" to 10205,
            "org.telegram.messenger" to 10310
        )

        assertEquals(
            ResolvedAudioAppFilter.AllMedia,
            AudioAppFilterResolver.resolveForCapture(AudioAppFilterMode.ALL_MEDIA, setOf("ru.yandex.music")) {
                currentUids[it]
            }
        )

        // Include mode with valid and missing/uninstalled package resolves live UID
        val includeResolved = AudioAppFilterResolver.resolveForCapture(
            AudioAppFilterMode.INCLUDE_SELECTED,
            setOf("ru.yandex.music", "com.uninstalled.player")
        ) { currentUids[it] }
        assertEquals(ResolvedAudioAppFilter.IncludeUids(intArrayOf(10205)), includeResolved)

        // Simulating app reinstall changing UID resolves fresh UID automatically
        currentUids["ru.yandex.music"] = 10999
        val reinstalledResolved = AudioAppFilterResolver.resolveForCapture(
            AudioAppFilterMode.INCLUDE_SELECTED,
            setOf("ru.yandex.music")
        ) { currentUids[it] }
        assertEquals(ResolvedAudioAppFilter.IncludeUids(intArrayOf(10999)), reinstalledResolved)

        // Empty or all-uninstalled in INCLUDE mode fails safely as InvalidEmptySelection
        val emptyInclude = AudioAppFilterResolver.resolveForCapture(
            AudioAppFilterMode.INCLUDE_SELECTED,
            setOf("com.gone.app")
        ) { currentUids[it] }
        assertTrue(emptyInclude is ResolvedAudioAppFilter.InvalidEmptySelection)
        assertEquals(listOf("com.gone.app"), (emptyInclude as ResolvedAudioAppFilter.InvalidEmptySelection).missingPackages)

        // Empty or uninstalled in EXCLUDE mode degrades cleanly to AllMedia
        assertEquals(
            ResolvedAudioAppFilter.AllMedia,
            AudioAppFilterResolver.resolveForCapture(AudioAppFilterMode.EXCLUDE_SELECTED, setOf("com.gone.app")) {
                currentUids[it]
            }
        )
        assertEquals(
            ResolvedAudioAppFilter.ExcludeUids(intArrayOf(10310)),
            AudioAppFilterResolver.resolveForCapture(AudioAppFilterMode.EXCLUDE_SELECTED, setOf("org.telegram.messenger")) {
                currentUids[it]
            }
        )
    }

    @Test
    fun audioCaptureControllerPlanSeparatesIncludeAndExcludeUidsAndGuardsEmptySelection() {
        val (incA, excA) = AudioCaptureController.computeMediaProjectionFilterPlan(
            ResolvedAudioAppFilter.IncludeUids(intArrayOf(10200, 10200, 10201))
        )
        assertEquals(listOf(10200, 10201), incA.toList())
        assertTrue(excA.isEmpty())

        val (incB, excB) = AudioCaptureController.computeMediaProjectionFilterPlan(
            ResolvedAudioAppFilter.ExcludeUids(intArrayOf(10300, 10300))
        )
        assertTrue(incB.isEmpty())
        assertEquals(listOf(10300), excB.toList())

        val errors = mutableListOf<String>()
        val controller = AudioCaptureController(
            onEncodedPacket = {},
            onCaptureError = { errors += it }
        )
        val dummyProjection = org.robolectric.shadow.api.Shadow.newInstanceOf(
            android.media.projection.MediaProjection::class.java
        )
        controller.startMediaProjectionCapture(
            dummyProjection,
            ResolvedAudioAppFilter.InvalidEmptySelection(listOf("com.missing.app"))
        )
        assertEquals(1, errors.size)
        assertEquals(listOf<Int>(), AudioCaptureController.computeMediaProjectionFilterPlan(ResolvedAudioAppFilter.AllMedia).first.toList())
        controller.stop()
    }

    @Test
    fun shizukuConfigureMixingRuleAppliesIncludeExcludeLegacyAndFallbackCleanly() {
        val svc = ShizukuAudioUserService()

        // Include mode
        val incBuilder = FakeMixingRuleBuilder()
        val incOutcome = svc.configureMixingRuleBuilder(
            ruleBuilder = incBuilder,
            mixingRuleClass = FakeMixingRule::class.java,
            mixingRuleBuilderClass = FakeMixingRuleBuilder::class.java,
            filterMode = ShizukuAudioUserService.FILTER_MODE_INCLUDE,
            targetUids = intArrayOf(10205, 10205, 10209)
        )
        assertEquals(ShizukuAudioUserService.MixingRuleStatus.APPLIED, incOutcome.status)
        assertTrue(incBuilder.privAllowed)
        assertEquals(listOf(10205, 10209), incBuilder.matchedUids)
        assertTrue(incBuilder.excludedUids.isEmpty())

        // Exclude mode (Android 10-16 excludeMixRule(RULE_MATCH_UID, uid))
        val excBuilder = FakeMixingRuleBuilder()
        val excOutcome = svc.configureMixingRuleBuilder(
            ruleBuilder = excBuilder,
            mixingRuleClass = FakeMixingRule::class.java,
            mixingRuleBuilderClass = FakeMixingRuleBuilder::class.java,
            filterMode = ShizukuAudioUserService.FILTER_MODE_EXCLUDE,
            targetUids = intArrayOf(10310, 10311)
        )
        assertEquals(ShizukuAudioUserService.MixingRuleStatus.APPLIED, excOutcome.status)
        assertEquals(listOf(10310, 10311), excBuilder.excludedUids)
        assertTrue(excBuilder.matchedUids.isEmpty())

        // Exclude mode legacy fallback to addMixRule(RULE_EXCLUDE_UID, uid) when excludeMixRule missing
        val legacyBuilder = LegacyExcludeOnlyBuilder()
        val legacyOutcome = svc.configureMixingRuleBuilder(
            ruleBuilder = legacyBuilder,
            mixingRuleClass = FakeMixingRule::class.java,
            mixingRuleBuilderClass = LegacyExcludeOnlyBuilder::class.java,
            filterMode = ShizukuAudioUserService.FILTER_MODE_EXCLUDE,
            targetUids = intArrayOf(10400)
        )
        assertEquals(ShizukuAudioUserService.MixingRuleStatus.APPLIED, legacyOutcome.status)
        assertEquals(listOf(10400), legacyBuilder.excludedViaAddMix)

        // Include mode with empty UIDs fails closed
        val emptyIncOutcome = svc.configureMixingRuleBuilder(
            ruleBuilder = FakeMixingRuleBuilder(),
            mixingRuleClass = FakeMixingRule::class.java,
            mixingRuleBuilderClass = FakeMixingRuleBuilder::class.java,
            filterMode = ShizukuAudioUserService.FILTER_MODE_INCLUDE,
            targetUids = intArrayOf()
        )
        assertEquals(ShizukuAudioUserService.MixingRuleStatus.FAILED, emptyIncOutcome.status)

        // ROM lacking UID rules falls back safely in EXCLUDE mode instead of crashing, and fails closed in INCLUDE mode
        val noUidFallback = svc.configureMixingRuleBuilder(
            ruleBuilder = NoUidApiBuilder(),
            mixingRuleClass = FakeMixingRule::class.java,
            mixingRuleBuilderClass = NoUidApiBuilder::class.java,
            filterMode = ShizukuAudioUserService.FILTER_MODE_EXCLUDE,
            targetUids = intArrayOf(10500)
        )
        assertEquals(ShizukuAudioUserService.MixingRuleStatus.FALLBACK_ALL_MEDIA, noUidFallback.status)

        val noUidIncludeFail = svc.configureMixingRuleBuilder(
            ruleBuilder = NoUidApiBuilder(),
            mixingRuleClass = FakeMixingRule::class.java,
            mixingRuleBuilderClass = NoUidApiBuilder::class.java,
            filterMode = ShizukuAudioUserService.FILTER_MODE_INCLUDE,
            targetUids = intArrayOf(10500)
        )
        assertEquals(ShizukuAudioUserService.MixingRuleStatus.FAILED, noUidIncludeFail.status)

        // Android 16 caps allowPrivilegedPlaybackCapture(true) at <=16 kHz: verify fallback retries without it
        val unprivilegedBuilder = FakeMixingRuleBuilder()
        val unprivOutcome = svc.configureMixingRuleBuilder(
            ruleBuilder = unprivilegedBuilder,
            mixingRuleClass = FakeMixingRule::class.java,
            mixingRuleBuilderClass = FakeMixingRuleBuilder::class.java,
            filterMode = ShizukuAudioUserService.FILTER_MODE_INCLUDE,
            targetUids = intArrayOf(10312),
            requestPrivilegedCapture = false
        )
        assertEquals(ShizukuAudioUserService.MixingRuleStatus.APPLIED, unprivOutcome.status)
        assertTrue(!unprivilegedBuilder.privAllowed)
        assertEquals(listOf(10312), unprivilegedBuilder.matchedUids)

        val attempts = mutableListOf<Boolean>()
        val (fallbackMix, fallbackErr) = svc.buildAudioMixWithPrivilegedFallback { privileged ->
            attempts.add(privileged)
            if (privileged) {
                throw java.lang.reflect.InvocationTargetException(
                    IllegalArgumentException("Privileged audio capture sample rate 48000 can not be over 16000kHz")
                )
            }
            "mix-48khz" to null
        }
        assertEquals(listOf(true, false), attempts)
        assertEquals("mix-48khz", fallbackMix)
        assertNull(fallbackErr)
    }
}
