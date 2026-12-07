package com.ilya.tvstream.shared.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 1024-sample Hann-windowed radix-2 FFT computing [bandCount] logarithmic frequency bands from stereo PCM.
 */
class SpectrumAnalyzer(
    val sampleRateHz: Int = 48_000,
    val bandCount: Int = 12
) {
    private val fftSize = 1024
    private val ring = FloatArray(fftSize)
    private var writePos = 0

    private val hannWindow = DoubleArray(fftSize) { i ->
        0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))
    }
    private val real = DoubleArray(fftSize)
    private val imag = DoubleArray(fftSize)
    private val latestBands = FloatArray(bandCount)

    private val bandEdgesHz = doubleArrayOf(
        35.0, 75.0, 125.0, 210.0, 340.0, 550.0, 900.0, 1450.0, 2350.0, 3800.0, 6200.0, 10000.0, 16500.0
    )

    fun analyzeInterleaved(pcm: ShortArray): FloatArray {
        var idx = 0
        while (idx + 1 < pcm.size) {
            val mono = ((pcm[idx].toFloat() + pcm[idx + 1].toFloat()) * 0.5f) / 32768f
            ring[writePos] = mono
            writePos = (writePos + 1) % fftSize
            idx += 2
        }
        return computeBands()
    }

    fun feedMonoFloat(monoSample: Float) {
        ring[writePos] = monoSample
        writePos = (writePos + 1) % fftSize
    }

    fun computeBands(): FloatArray {
        for (i in 0 until fftSize) {
            val sample = ring[(writePos + i) % fftSize].toDouble()
            real[i] = sample * hannWindow[i]
            imag[i] = 0.0
        }

        radix2Fft(real, imag)

        val binHz = sampleRateHz.toDouble() / fftSize.toDouble()
        val maxBin = fftSize / 2
        val scaleNorm = fftSize * 0.25 // Hann coherent gain = 0.5, single-sided = N/4

        for (b in 0 until bandCount) {
            val lowHz = bandEdgesHz.getOrElse(b) { 35.0 }
            val highHz = bandEdgesHz.getOrElse(b + 1) { sampleRateHz * 0.45 }
            val binStart = (lowHz / binHz).toInt().coerceIn(1, maxBin - 1)
            val binEnd = (highHz / binHz).toInt().coerceIn(binStart, maxBin - 1)

            var maxMag = 0.0
            for (bin in binStart..binEnd) {
                val mag = hypot(real[bin], imag[bin]) / scaleNorm
                if (mag > maxMag) maxMag = mag
            }
            val compressed = if (maxMag < 1e-4) 0f else min(1f, sqrt(maxMag.toFloat()) * 1.15f)
            latestBands[b] = compressed
        }
        return latestBands.copyOf()
    }

    private fun radix2Fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
