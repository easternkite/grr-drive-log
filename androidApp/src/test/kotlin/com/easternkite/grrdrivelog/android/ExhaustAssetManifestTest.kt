package com.easternkite.grrdrivelog.android

import com.easternkite.grrdrivelog.android.exhaust.ExhaustAssetBank
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.sqrt

/** Verifies every bundled exhaust preset manifest and raw 16-bit PCM band asset. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = GrrApplication::class)
class ExhaustAssetManifestTest {
    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun allFourPresetsHaveTenAscendingBandsWithMatchingPcmSizes() {
        val assets = RuntimeEnvironment.getApplication().assets

        ExhaustPreset.entries.forEach { preset ->
            val manifestJson = assets
                .open("${preset.assetDir}/manifest.json")
                .bufferedReader()
                .use { it.readText() }
            val root = JSONObject(manifestJson)
            val bands = root.getJSONArray("bands")
            assertEquals("Expected 10 bands for ${preset.id}", 10, bands.length())

            var previousRpm = Double.NEGATIVE_INFINITY
            for (index in 0 until bands.length()) {
                val band = bands.getJSONObject(index)
                val file = band.getString("file")
                val rpm = band.getDouble("rpm")
                val frames = band.getInt("frames")

                assertTrue(
                    "Bands must be in ascending RPM order for ${preset.id} at index $index ($previousRpm -> $rpm)",
                    rpm > previousRpm,
                )
                previousRpm = rpm

                val bytes = assets.open("${preset.assetDir}/$file").use { it.readBytes() }
                assertEquals(
                    "PCM byte size must match frames * 2 for ${preset.id}/$file",
                    frames * 2,
                    bytes.size,
                )
            }
        }
    }

    @Test
    fun bmwFirstAndLastBandsAreNonSilentAndLoadThroughBank() {
        val app = RuntimeEnvironment.getApplication()
        val bank = ExhaustAssetBank(app)
        val loaded = bank.load(ExhaustPreset.BMW_M52B28)
        assertNotNull("ExhaustAssetBank should load bmw-m52b28", loaded)
        val resolved = loaded!!

        assertEquals(10, resolved.bands.size)
        assertEquals(10, resolved.samples.size)

        val firstRms = rmsOfPrefix(resolved.samples.first(), 512)
        val lastRms = rmsOfPrefix(resolved.samples.last(), 512)
        assertTrue("First BMW band RMS should exceed 0.001, got $firstRms", firstRms > 0.001)
        assertTrue("Last BMW band RMS should exceed 0.001, got $lastRms", lastRms > 0.001)
    }

    private fun rmsOfPrefix(samples: FloatArray, count: Int): Double {
        val n = minOf(samples.size, count)
        require(n > 0)
        var sumSquares = 0.0
        for (i in 0 until n) {
            val s = samples[i].toDouble()
            sumSquares += s * s
        }
        return sqrt(sumSquares / n)
    }
}
