package com.example

import com.example.data.model.BuiltInEqPresets
import com.example.data.model.EqualizerPreset
import com.example.data.model.EqualizerState
import com.example.data.model.TEN_BAND_FREQUENCIES_HZ
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerPresetsTest {

    @Test
    fun `built-in presets include Walkman Silk as default alongside Flat, Bass Boost, and Vocal Enhance`() {
        val names = BuiltInEqPresets.all.map { it.name }
        assertEquals("Walkman Silk", BuiltInEqPresets.all.first().name)
        assertEquals("Walkman Hi-Res Clear", BuiltInEqPresets.all[1].name)
        assertTrue(names.contains("Walkman Silk"))
        assertTrue(names.contains("Walkman Hi-Res Clear"))
        assertTrue(names.contains("Flat"))
        assertTrue(names.contains("Bass Boost"))
        assertTrue(names.contains("Vocal Enhance"))
        assertTrue(BuiltInEqPresets.all.size >= 13)

        val defaultState = EqualizerState()
        assertEquals(BuiltInEqPresets.walkmanSilk.id, defaultState.selectedPresetId)
        assertEquals(BuiltInEqPresets.walkmanSilk.hiResClarity, defaultState.hiResClarityStrength)
        assertFalse(defaultState.isBitExactBypass)
    }

    @Test
    fun `every built-in preset has valid 10-band dB gains and DSP strengths`() {
        val ids = mutableSetOf<String>()
        BuiltInEqPresets.all.forEach { preset ->
            assertTrue("Duplicate preset id: ${preset.id}", ids.add(preset.id))
            assertTrue("Preset name should not be blank", preset.name.isNotBlank())
            assertTrue("Preset description should not be blank", preset.description.isNotBlank())
            assertEquals(
                "Preset ${preset.name} must match 10 bands",
                TEN_BAND_FREQUENCIES_HZ.size,
                preset.bandLevelsDb.size
            )
            assertTrue(
                "Band gains out of range [-15, 15] for ${preset.name}",
                preset.bandLevelsDb.all { it in -15f..15f }
            )
            assertTrue(
                "Bass boost out of range [0, 1000] for ${preset.name}",
                preset.bassBoost in 0..1000
            )
            assertTrue(
                "Virtualizer out of range [0, 1000] for ${preset.name}",
                preset.virtualizer in 0..1000
            )
            assertTrue(
                "Hi-Res Clarity out of range [0, 1000] for ${preset.name}",
                preset.hiResClarity in 0..1000
            )
            assertTrue(preset.isBuiltIn)
        }
    }

    @Test
    fun `flat preset maintains bit-exact zero gains and strengths`() {
        val flat = BuiltInEqPresets.flat
        assertTrue(flat.bandLevelsDb.all { it == 0f })
        assertEquals(0, flat.bassBoost)
        assertEquals(0, flat.virtualizer)
        assertEquals(0, flat.hiResClarity)
    }

    @Test
    fun `walkman silk delivers warm smooth vocals, soft 4 kHz transition, and airy Hi-Res top end`() {
        val silk = BuiltInEqPresets.walkmanSilk
        assertTrue("Expected warm low-end body", silk.bandLevelsDb[1] > 0.5f && silk.bandLevelsDb[2] > 0.5f)
        assertTrue("Expected smooth forward vocals around 500 Hz–1 kHz", silk.bandLevelsDb[4] > 0.5f && silk.bandLevelsDb[5] > 1.0f)
        assertTrue("Expected open neutral 4 kHz presence", silk.bandLevelsDb[7] in -0.5f..0.5f)
        assertTrue("Expected airy 16 kHz silk treble", silk.bandLevelsDb[9] >= 2.0f)
        assertTrue("Expected subtle Hi-Res Clarity DSP strength", silk.hiResClarity in 300..600)
        // Smoothness check: adjacent bands never jump more than 2.0 dB
        for (i in 0 until silk.bandLevelsDb.lastIndex) {
            val delta = kotlin.math.abs(silk.bandLevelsDb[i + 1] - silk.bandLevelsDb[i])
            assertTrue("Jump too sharp between band $i and ${i + 1}: $delta dB", delta <= 2.1f)
        }
    }

    @Test
    fun `walkman hi-res clear delivers smooth voice transitions, crisp air, and unity headroom`() {
        val clear = BuiltInEqPresets.walkmanHiResClear
        assertEquals("walkman_hires_clear", clear.id)
        assertEquals("Signature", clear.category)
        assertTrue("Expected warm low-end foundation", clear.bandLevelsDb[1] in 1.0f..2.0f)
        assertTrue("Expected smooth warm vocal core", clear.bandLevelsDb[4] > 0.8f && clear.bandLevelsDb[5] >= 1.8f)
        assertTrue("Expected gentle fatigue-free 4 kHz presence", clear.bandLevelsDb[7] in 0.2f..1.0f)
        assertTrue("Expected crisp airy 8–16 kHz detail", clear.bandLevelsDb[8] >= 1.8f && clear.bandLevelsDb[9] >= 3.0f)
        assertEquals(720, clear.hiResClarity)
        assertTrue("Expected enhanced spatial air width", clear.virtualizer in 300..450)
        // Smoothness check: adjacent bands never jump more than 1.5 dB
        for (i in 0 until clear.bandLevelsDb.lastIndex) {
            val delta = kotlin.math.abs(clear.bandLevelsDb[i + 1] - clear.bandLevelsDb[i])
            assertTrue("Jump too sharp between band $i and ${i + 1}: $delta dB", delta <= 1.51f)
        }
        // Mirror native C++ DSP boost estimate so unity 0 dB headroom is guaranteed
        val maxPositiveGain = clear.bandLevelsDb.maxOrNull() ?: 0f
        val bassGainDb = (clear.bassBoost / 1000.0) * 9.0
        val airShelfDb = (clear.hiResClarity / 1000.0) * 3.0
        val totalBoostEstimate = maxPositiveGain * 0.35 + bassGainDb * 0.30 + airShelfDb * 0.35
        assertTrue("Expected unity 0 dB headroom (estimate=$totalBoostEstimate dB)", totalBoostEstimate <= 4.0)
    }

    @Test
    fun `bass boost and vocal enhance emphasize expected spectral regions`() {
        val bass = BuiltInEqPresets.bassBoost
        assertTrue(bass.bandLevelsDb[0] > 4f)
        assertTrue(bass.bassBoost >= 500)

        val vocal = BuiltInEqPresets.vocalEnhance
        assertTrue(vocal.bandLevelsDb[5] > 3f) // 1 kHz presence peak
        assertTrue(vocal.bandLevelsDb[0] < 0f) // sub-bass trimmed for vocal clarity
    }

    @Test
    fun `legacy custom preset JSON without hiResClarity deserializes cleanly with default 0`() {
        val legacyJson = """
            {"id":"custom_legacy","name":"Old Custom","bandLevelsDb":[1,1,0,0,0,0,0,0,1,1],"bassBoost":100,"virtualizer":150,"isBuiltIn":false}
        """.trimIndent()
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<EqualizerPreset>(legacyJson)
        assertEquals("Old Custom", parsed.name)
        assertEquals(0, parsed.hiResClarity)
    }

    @Test
    fun `findById resolves both built-in and custom presets`() {
        val custom = EqualizerPreset(
            id = "custom_warm_vinyl",
            name = "Warm Vinyl",
            bandLevelsDb = listOf(2f, 1.5f, 1f, 0.5f, 0f, 0f, -0.5f, -1f, -1.5f, -2f),
            bassBoost = 200,
            virtualizer = 100,
            hiResClarity = 250,
            isBuiltIn = false
        )

        val foundBuiltIn = BuiltInEqPresets.findById("walkman_silk", listOf(custom))
        assertNotNull(foundBuiltIn)
        assertEquals("Walkman Silk", foundBuiltIn?.name)

        val foundCustom = BuiltInEqPresets.findById("custom_warm_vinyl", listOf(custom))
        assertNotNull(foundCustom)
        assertEquals("Warm Vinyl", foundCustom?.name)
        assertEquals(250, foundCustom?.hiResClarity)

        assertNull(BuiltInEqPresets.findById("missing_id", listOf(custom)))
    }
}
