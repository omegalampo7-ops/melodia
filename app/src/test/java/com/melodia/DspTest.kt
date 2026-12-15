/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

package com.melodia

import com.melodia.dsp.Analyzer
import com.melodia.dsp.Audio
import com.melodia.dsp.MatchMode
import com.melodia.dsp.Matcher
import com.melodia.dsp.Norm
import com.melodia.dsp.TrackFeatures
import com.melodia.dsp.WavCodec
import com.melodia.dsp.octaveDistance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Runs the whole analysis pipeline against the synthetic fixtures (known BPM and key).
 * These validate the maths, not musical taste: real-music sanity is a separate, manual check.
 */
class DspTest {

    private fun load(name: String): Audio {
        val bytes = javaClass.classLoader!!.getResourceAsStream("fx/$name")!!.readBytes()
        return WavCodec.read(bytes)
    }

    private fun track(name: String): TrackFeatures = Analyzer.analyze(load(name), name, name)

    private val chordKeys = mapOf(
        "chords_C_major.wav" to (0 to true),
        "chords_A_minor.wav" to (9 to false),
        "chords_G_major.wav" to (7 to true),
        "chords_E_minor.wav" to (4 to false),
        "chords_D_major.wav" to (2 to true)
    )

    @Test
    fun keysAreDetectedExactly() {
        for ((file, expected) in chordKeys) {
            val t = track(file)
            assertEquals("key pitch class of $file", expected.first, t.keyPc)
            assertEquals("mode of $file", expected.second, t.isMajor)
        }
        val mixC = track("mix_Cmaj_120.wav")
        assertEquals(0, mixC.keyPc)
        assertTrue(mixC.isMajor)
        val mixA = track("mix_Amin_70.wav")
        assertEquals(9, mixA.keyPc)
        assertFalse(mixA.isMajor)
    }

    @Test
    fun temposAreWithinTolerance() {
        val expected = mapOf(
            "click_60bpm.wav" to 60.0,
            "click_70bpm.wav" to 70.0,
            "click_90bpm.wav" to 90.0,
            "click_120bpm.wav" to 120.0,
            "click_174bpm.wav" to 174.0,
            "mix_Cmaj_120.wav" to 120.0,
            "mix_Amin_70.wav" to 70.0
        )
        for ((file, bpm) in expected) {
            val got = track(file).bpm
            assertTrue("$file bpm $got should be within 2 of $bpm", abs(got - bpm) <= 2.0)
        }
    }

    @Test
    fun octavePairIsRecognised() {
        val d = octaveDistance(track("click_70bpm.wav").bpm, track("click_140bpm.wav").bpm)
        assertTrue("70 vs 140 octave-folded distance was $d", d < 0.05)
    }

    @Test
    fun degenerateInputsAreSafe() {
        val silence = track("silence.wav")
        assertTrue("silence must be flagged unanalyzable", silence.unanalyzable)
        val noise = track("white_noise.wav")
        val sine = track("sine_440_pure.wav")
        assertTrue("noise flatness ${noise.flatness}", noise.flatness > 0.5)
        assertTrue("sine flatness ${sine.flatness}", sine.flatness < 0.05)
        for (t in listOf(noise, sine)) {
            assertFalse("no NaN in ${t.id}", t.mfccMean.any { it.isNaN() } || t.chroma.any { it.isNaN() } || t.bpm.isNaN())
        }
    }

    @Test
    fun everyTrackFindsItselfFirst() {
        val names = chordKeys.keys + listOf("click_60bpm.wav", "click_70bpm.wav", "click_90bpm.wav", "click_120bpm.wav",
            "click_140bpm.wav", "click_174bpm.wav", "mix_Cmaj_120.wav", "mix_Amin_70.wav", "white_noise.wav", "sine_440_pure.wav")
        val lib = names.map { track(it) }
        val norm = Norm.of(lib)
        for (q in lib) {
            val ranked = lib.map { it to Matcher.similarity(q, it, norm, MatchMode.VIBE).first }
                .sortedByDescending { it.second }
            assertEquals("self match for ${q.id}", q.id, ranked.first().first.id)
            assertTrue("self score for ${q.id} was ${ranked.first().second}", ranked.first().second > 0.95)
        }
    }

    @Test
    fun chordQueryRanksTheMatchingMixFirst() {
        val lib = listOf("chords_C_major.wav", "chords_A_minor.wav", "chords_D_major.wav", "chords_G_major.wav",
            "chords_E_minor.wav", "mix_Cmaj_120.wav", "mix_Amin_70.wav", "white_noise.wav", "click_120bpm.wav")
            .map { track(it) }
        val norm = Norm.of(lib)
        val q = lib.first { it.id == "chords_C_major.wav" }
        val ranked = Matcher.rank(q, lib, norm, MatchMode.VIBE, 1.0).map { it.track.id }
        assertEquals("mix_Cmaj_120.wav", ranked.first())
        val posA = ranked.indexOf("chords_A_minor.wav")
        val posNoise = ranked.indexOf("white_noise.wav")
        assertTrue("A minor ($posA) should rank above white noise ($posNoise)", posA < posNoise)
    }
}
