package com.ilya.tvstream.sender

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.ilya.tvstream.sender.ui.SenderCoverAccent
import com.ilya.tvstream.shared.ui.CoverAccentMath
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SenderCoverAccentTest {
    @Test
    fun extractsNormalizedSoftAccentAndReturnsNullForMonochromeCover() {
        val vibrantPixels = IntArray(32 * 32) { AndroidColor.rgb(215, 38, 84) }
        val vibrant = Bitmap.createBitmap(vibrantPixels, 32, 32, Bitmap.Config.ARGB_8888)
        val extracted = SenderCoverAccent.extractSoftAccent(vibrant)
        assertNotNull(extracted)
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(extracted!!.toArgb(), hsl)
        assertTrue(hsl[1] in (CoverAccentMath.MIN_NORM_ACCENT_SATURATION - 0.02f)..(CoverAccentMath.MAX_NORM_ACCENT_SATURATION + 0.02f))
        assertTrue(hsl[2] in (CoverAccentMath.MIN_NORM_ACCENT_LIGHTNESS - 0.02f)..(CoverAccentMath.MAX_NORM_ACCENT_LIGHTNESS + 0.02f))

        val bwPixels = IntArray(32 * 32) { AndroidColor.rgb(120, 120, 120) }
        val bw = Bitmap.createBitmap(bwPixels, 32, 32, Bitmap.Config.ARGB_8888)
        assertNull(SenderCoverAccent.extractSoftAccent(bw))
    }
}
