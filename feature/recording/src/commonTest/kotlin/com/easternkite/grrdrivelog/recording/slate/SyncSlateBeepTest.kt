package com.easternkite.grrdrivelog.recording.slate

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncSlateBeepTest {
    @Test
    fun theClipIsOneHundredTwentyMillisecondsAtOneKilohertz() {
        val pcm = SyncSlateBeep.pcm()
        assertEquals(5_760, pcm.size, "48 kHz for 120 ms")
        assertEquals(5_760, SyncSlateBeep.frameCount())

        // Twelve cycles per 10 ms block, twice that many zero crossings over the whole clip.
        var crossings = 0
        for (index in 1 until pcm.size) {
            val previous = pcm[index - 1]
            val current = pcm[index]
            if ((previous < 0f && current >= 0f) || (previous > 0f && current <= 0f)) crossings += 1
        }
        assertTrue(abs(crossings - 240) <= 2, "expected about 240 zero crossings, got $crossings")
    }

    @Test
    fun thePeakSitsAtHalfScaleAndBothEndsFadeToSilence() {
        val pcm = SyncSlateBeep.pcm()
        val peak = pcm.maxOf { abs(it) }
        assertTrue(abs(peak - SyncSlateBeep.PEAK_AMPLITUDE) < 0.01f, "peak $peak should be half scale")

        // Inside the fades the clip is quiet; the 100 ms between them is at full amplitude.
        assertTrue(abs(pcm.first()) < 0.02f, "first frame ${pcm.first()} must start at silence")
        assertTrue(abs(pcm.last()) < 0.02f, "last frame ${pcm.last()} must end at silence")
        val sustained = pcm.copyOfRange(720, 5_040)
        assertTrue(
            abs(sustained.maxOf { abs(it) } - SyncSlateBeep.PEAK_AMPLITUDE) < 0.01f,
            "the sustained part should reach the peak",
        )
        assertTrue(
            abs(sustained.minOf { abs(it) }) < 0.02f,
            "the sustained part is a sine, so it still passes through zero",
        )
    }

    @Test
    fun theClipFollowsTheSampleRateItIsAskedFor() {
        val pcm = SyncSlateBeep.pcm(24_000)
        assertEquals(2_880, pcm.size, "24 kHz for 120 ms")
        assertTrue(pcm.maxOf { abs(it) } <= SyncSlateBeep.PEAK_AMPLITUDE + 0.001f)
        assertTrue(abs(SyncSlateBeep.frameCount(44_100) - 5_292) <= 1, "44.1 kHz rounds to 5,292 frames")
    }
}
