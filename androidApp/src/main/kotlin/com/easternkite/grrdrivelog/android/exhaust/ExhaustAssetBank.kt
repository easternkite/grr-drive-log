package com.easternkite.grrdrivelog.android.exhaust

import android.content.Context
import android.util.Log
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustBand
import com.easternkite.grrdrivelog.recording.exhaust.ExhaustPreset
import org.json.JSONObject

/**
 * In-memory PCM band bank for one [ExhaustPreset].
 *
 * [bands] and [samples] are index-aligned and ordered from lowest to highest RPM; each entry of
 * [samples] holds mono floating-point audio normalized to `-1f..1f`.
 */
internal data class LoadedExhaustBank(
    val preset: ExhaustPreset,
    val sampleRate: Int,
    val bands: List<ExhaustBand>,
    val samples: List<FloatArray>,
)

/**
 * Loads pre-rendered exhaust loop bands from `assets/<preset.assetDir>/manifest.json` and the raw
 * little-endian signed 16-bit mono `.pcm` files it names.
 *
 * Keeps at most one preset cached in memory; requesting another preset replaces the cache. Missing
 * or unreadable assets are logged and return `null` instead of crashing playback.
 */
internal class ExhaustAssetBank(
    private val context: Context,
) {
    private var cached: LoadedExhaustBank? = null

    /** Returns the cached bank for [preset], loading it from assets on a miss. */
    @Synchronized
    fun load(preset: ExhaustPreset): LoadedExhaustBank? {
        val current = cached
        if (current != null && current.preset == preset) return current
        val loaded = runCatching { readPreset(preset) }
            .onFailure { error ->
                Log.w(TAG, "Failed to load exhaust bank for ${preset.id}", error)
            }
            .getOrNull()
        if (loaded != null) {
            cached = loaded
        }
        return loaded
    }

    /** Drops the cached PCM buffers. */
    @Synchronized
    fun clear() {
        cached = null
    }

    private fun readPreset(preset: ExhaustPreset): LoadedExhaustBank {
        val manifestText = context.assets
            .open("${preset.assetDir}/manifest.json")
            .bufferedReader()
            .use { it.readText() }
        val root = JSONObject(manifestText)
        val sampleRate = root.optInt("sampleRate", DEFAULT_SAMPLE_RATE)
        val bandsJson = root.getJSONArray("bands")
        val bands = ArrayList<ExhaustBand>(bandsJson.length())
        val samples = ArrayList<FloatArray>(bandsJson.length())

        for (index in 0 until bandsJson.length()) {
            val entry = bandsJson.getJSONObject(index)
            val file = entry.getString("file")
            val rpm = entry.getDouble("rpm")
            val expectedFrames = entry.getInt("frames")
            val raw = context.assets
                .open("${preset.assetDir}/$file")
                .use { it.readBytes() }
            val availableFrames = raw.size / BYTES_PER_SAMPLE
            val frameCount = minOf(expectedFrames, availableFrames)
            require(frameCount > 0) { "Empty PCM band: ${preset.assetDir}/$file" }
            bands.add(ExhaustBand(rpm = rpm, frames = frameCount))
            samples.add(decodePcm16LeToFloat(raw, frameCount))
        }

        return LoadedExhaustBank(
            preset = preset,
            sampleRate = sampleRate,
            bands = bands,
            samples = samples,
        )
    }

    private fun decodePcm16LeToFloat(raw: ByteArray, frameCount: Int): FloatArray {
        val pcm16 = ShortArray(frameCount)
        val floats = FloatArray(frameCount)
        for (frame in 0 until frameCount) {
            val byteOffset = frame * BYTES_PER_SAMPLE
            val lo = raw[byteOffset].toInt() and 0xFF
            val hi = raw[byteOffset + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            pcm16[frame] = sample
            floats[frame] = sample / PCM16_SCALE
        }
        return floats
    }

    private companion object {
        const val TAG: String = "ExhaustAssetBank"
        const val DEFAULT_SAMPLE_RATE: Int = 22_050
        const val BYTES_PER_SAMPLE: Int = 2
        const val PCM16_SCALE: Float = 32_768f
    }
}
