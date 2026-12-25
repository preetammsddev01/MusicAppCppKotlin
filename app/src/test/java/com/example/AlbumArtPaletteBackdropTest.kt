package com.example

import androidx.compose.ui.graphics.Color
import com.example.ui.util.AlbumArtPaletteExtractor
import com.example.ui.util.DefaultBackdropBottom
import com.example.ui.util.DefaultBackdropMid
import com.example.ui.util.DefaultBackdropTop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AlbumArtPaletteBackdropTest {

    @Test
    fun brightColorfulSeed_isSoftenedToPlatinumTintAndKeepsHue() {
        val brightOrange = Color(0xFFFFB020)
        val (origHue, _, _) = AlbumArtPaletteExtractor.rgbToHsv(
            brightOrange.red,
            brightOrange.green,
            brightOrange.blue
        )

        val (top, mid, bottom) = AlbumArtPaletteExtractor.deriveBackdropColors(
            topSeed = brightOrange,
            midSeed = brightOrange,
            bottomSeed = brightOrange
        )

        val (topHue, topSat, topVal) = AlbumArtPaletteExtractor.rgbToHsv(top.red, top.green, top.blue)
        val (_, _, midVal) = AlbumArtPaletteExtractor.rgbToHsv(mid.red, mid.green, mid.blue)
        val (_, _, bottomVal) = AlbumArtPaletteExtractor.rgbToHsv(bottom.red, bottom.green, bottom.blue)

        assertTrue("Expected hue preserved (orig=$origHue, top=$topHue)", hueDiff(origHue, topHue) < 2f)
        assertTrue("Expected subtle pastel saturation on top stop (actual=$topSat)", topSat in 0.07f..0.18f)
        assertTrue("Expected airy platinum top value (actual=$topVal)", topVal in 0.92f..0.98f)
        assertTrue("Expected stepped vertical gradient ($topVal > $midVal > $bottomVal)", topVal > midVal && midVal > bottomVal)
        assertTrue("Expected soft silver bottom value (actual=$bottomVal)", bottomVal in 0.81f..0.88f)
    }

    @Test
    fun darkColorfulSeed_isLiftedIntoAiryPlatinumTint() {
        val deepBlue = Color(0xFF040A1E)
        val (origHue, _, _) = AlbumArtPaletteExtractor.rgbToHsv(
            deepBlue.red,
            deepBlue.green,
            deepBlue.blue
        )

        val (top, mid, bottom) = AlbumArtPaletteExtractor.deriveBackdropColors(
            topSeed = deepBlue,
            midSeed = deepBlue,
            bottomSeed = deepBlue
        )

        val (topHue, topSat, topVal) = AlbumArtPaletteExtractor.rgbToHsv(top.red, top.green, top.blue)
        val (_, _, midVal) = AlbumArtPaletteExtractor.rgbToHsv(mid.red, mid.green, mid.blue)
        val (_, _, bottomVal) = AlbumArtPaletteExtractor.rgbToHsv(bottom.red, bottom.green, bottom.blue)

        assertTrue("Expected blue hue preserved", hueDiff(origHue, topHue) < 2f)
        assertTrue("Expected subtle tint saturation", topSat in 0.08f..0.20f)
        assertTrue("Expected top value lifted to platinum", topVal >= 0.92f)
        assertTrue("Expected mid value lifted to platinum", midVal >= 0.87f)
        assertTrue("Expected bottom value lifted to silver", bottomVal >= 0.81f)
    }

    @Test
    fun monochromeCover_remainsNeutralPlatinumWithoutFakeTint() {
        val pureWhite = Color(0xFFFFFFFF)
        val (top, mid, bottom) = AlbumArtPaletteExtractor.deriveBackdropColors(
            topSeed = pureWhite,
            midSeed = pureWhite,
            bottomSeed = pureWhite
        )

        val (_, topSat, topVal) = AlbumArtPaletteExtractor.rgbToHsv(top.red, top.green, top.blue)
        val (_, midSat, midVal) = AlbumArtPaletteExtractor.rgbToHsv(mid.red, mid.green, mid.blue)
        val (_, bottomSat, bottomVal) = AlbumArtPaletteExtractor.rgbToHsv(bottom.red, bottom.green, bottom.blue)

        assertTrue("Expected neutral platinum top", topSat <= 0.06f && topVal >= 0.92f)
        assertTrue("Expected neutral platinum mid", midSat <= 0.06f && midVal in 0.88f..0.93f)
        assertTrue("Expected neutral platinum bottom", bottomSat <= 0.06f && bottomVal in 0.83f..0.89f)
    }

    @Test
    fun nullSeeds_fallBackToDefaultPlatinumBackdrop() {
        val (top, mid, bottom) = AlbumArtPaletteExtractor.deriveBackdropColors(null, null, null)
        assertEquals(DefaultBackdropTop, top)
        assertEquals(DefaultBackdropMid, mid)
        assertEquals(DefaultBackdropBottom, bottom)
    }

    private fun hueDiff(a: Float, b: Float): Float {
        val d = abs(a - b)
        return minOf(d, 360f - d)
    }
}
