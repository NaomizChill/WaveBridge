package com.ilya.tvstream.sender.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.core.graphics.ColorUtils
import com.ilya.tvstream.shared.ui.CoverAccentMath
import kotlin.math.roundToInt

/**
 * Samples a coarse grid to extract a muted cover accent color for dark UI surfaces,
 * returning null for monochrome covers.
 */
internal object SenderCoverAccent {
    fun extractSoftAccent(bitmap: Bitmap): Color? {
        if (bitmap.width <= 0 || bitmap.height <= 0) return null
        val stepX = (bitmap.width / 16).coerceAtLeast(1)
        val stepY = (bitmap.height / 16).coerceAtLeast(1)
        val hsl = FloatArray(3)
        // 12 hue buckets of 30 degrees each
        val bucketWeights = FloatArray(12)
        val bucketBestS = FloatArray(12)
        val bucketBestColor = IntArray(12)
        var totalSamples = 0
        var eligibleSamples = 0

        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                if (((pixel ushr 24) and 0xFF) >= 128) {
                    totalSamples++
                    ColorUtils.colorToHSL(pixel, hsl)
                    if (CoverAccentMath.isEligibleAccentHsl(hsl)) {
                        eligibleSamples++
                        val bucket = ((hsl[0] / 30f).roundToInt() % 12 + 12) % 12
                        val weight = 0.4f + hsl[1]
                        bucketWeights[bucket] += weight
                        if (hsl[1] > bucketBestS[bucket]) {
                            bucketBestS[bucket] = hsl[1]
                            bucketBestColor[bucket] = pixel
                        }
                    }
                }
                x += stepX
            }
            y += stepY
        }

        if (totalSamples == 0 || eligibleSamples * 50 < totalSamples) {
            // < 2% chromatic samples -> monochrome / dull cover
            return null
        }

        var bestBucket = -1
        var bestWeight = 0f
        for (i in bucketWeights.indices) {
            if (bucketWeights[i] > bestWeight) {
                bestWeight = bucketWeights[i]
                bestBucket = i
            }
        }
        if (bestBucket < 0) return null

        ColorUtils.colorToHSL(bucketBestColor[bestBucket], hsl)
        CoverAccentMath.normalizeAccentHsl(hsl)
        val normalizedRgb = ColorUtils.HSLToColor(hsl) or 0xFF000000.toInt()
        return Color(normalizedRgb)
    }
}
