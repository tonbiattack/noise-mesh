package com.tonbiattack.noisemesh.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Quality flags for a measurement or event. Wire names match
 * contracts/schema/common.schema.json#/$defs/qualityFlag.
 */
enum class QualityFlag(val wireName: String) {
    SILENT("silent"),
    CLIPPED("clipped"),
    MIC_ERROR("mic_error"),
    READ_ERROR("read_error"),
    GAP("gap"),
    INCOMPLETE("incomplete"),
    TIME_UNCERTAIN("time_uncertain"),
}

/**
 * Uncalibrated digital level maths. Values are dBFS (relative to 16-bit full scale)
 * and are never dB SPL / dBA.
 */
object PcmLevels {
    const val FULL_SCALE = 32768.0
    /** Lower bound used when there is no signal (the contract minimum for *_dbfs). */
    const val FLOOR_DBFS = -160.0
    /** RMS at or below this is treated as silence. */
    const val SILENCE_RMS_DBFS = -80.0
    const val DEFAULT_SHORT_WINDOW_MS = 100
    const val MEASUREMENT_WINDOW_MS = 1000

    fun rmsDbfs(samples: ShortArray, from: Int = 0, to: Int = samples.size): Double {
        val count = to - from
        if (count <= 0) return FLOOR_DBFS
        var sumSquares = 0.0
        for (i in from until to) {
            val s = samples[i].toDouble()
            sumSquares += s * s
        }
        val rms = sqrt(sumSquares / count)
        return amplitudeToDbfs(rms)
    }

    fun peakDbfs(samples: ShortArray, from: Int = 0, to: Int = samples.size): Double {
        if (to <= from) return FLOOR_DBFS
        var maxAbs = 0
        for (i in from until to) {
            maxAbs = max(maxAbs, abs(samples[i].toInt()))
        }
        return amplitudeToDbfs(maxAbs.toDouble())
    }

    fun amplitudeToDbfs(amplitude: Double): Double {
        if (amplitude <= 0.0) return FLOOR_DBFS
        return (20.0 * log10(amplitude / FULL_SCALE)).coerceAtLeast(FLOOR_DBFS)
    }

    /** Full-scale sample values indicate clipping. */
    fun isClipped(samples: ShortArray, from: Int = 0, to: Int = samples.size): Boolean {
        for (i in from until to) {
            val v = samples[i].toInt()
            if (v >= Short.MAX_VALUE || v <= Short.MIN_VALUE) return true
        }
        return false
    }

    fun isSilent(rmsDbfs: Double): Boolean = rmsDbfs <= SILENCE_RMS_DBFS
}

data class ShortWindow(
    val index: Int,
    val startOffset: Int,
    val durationMs: Int,
    val rmsDbfs: Double,
    val peakDbfs: Double,
    val qualityFlags: Set<QualityFlag>,
)

data class SecondAggregate(
    val durationMs: Int,
    val rmsDbfs: Double,
    val peakDbfs: Double,
    val qualityFlags: Set<QualityFlag>,
    val shortWindows: List<ShortWindow>,
)

/**
 * Pure PCM analysis: splits a block into short windows (100 ms by default) and computes
 * 1 s RMS / peak dBFS and quality flags. No audio is retained anywhere.
 */
object PcmAnalyzer {
    fun analyze(
        samples: ShortArray,
        sampleRateHz: Int,
        windowMs: Int = PcmLevels.DEFAULT_SHORT_WINDOW_MS,
    ): SecondAggregate {
        require(sampleRateHz > 0) { "sampleRateHz must be positive" }
        require(windowMs > 0) { "windowMs must be positive" }
        val windowSize = max(1, sampleRateHz * windowMs / 1000)
        val windows = mutableListOf<ShortWindow>()
        var index = 0
        var offset = 0
        while (offset < samples.size) {
            val end = minOf(offset + windowSize, samples.size)
            val count = end - offset
            val rms = PcmLevels.rmsDbfs(samples, offset, end)
            val peak = PcmLevels.peakDbfs(samples, offset, end)
            val flags = mutableSetOf<QualityFlag>()
            if (PcmLevels.isSilent(rms)) flags += QualityFlag.SILENT
            if (PcmLevels.isClipped(samples, offset, end)) flags += QualityFlag.CLIPPED
            windows += ShortWindow(
                index = index,
                startOffset = offset,
                durationMs = count * 1000 / sampleRateHz,
                rmsDbfs = rms,
                peakDbfs = peak,
                qualityFlags = flags,
            )
            index += 1
            offset = end
        }
        val rms = PcmLevels.rmsDbfs(samples)
        val peak = PcmLevels.peakDbfs(samples)
        val flags = mutableSetOf<QualityFlag>()
        if (PcmLevels.isSilent(rms)) flags += QualityFlag.SILENT
        if (PcmLevels.isClipped(samples)) flags += QualityFlag.CLIPPED
        return SecondAggregate(
            durationMs = samples.size * 1000 / sampleRateHz,
            rmsDbfs = rms,
            peakDbfs = peak,
            qualityFlags = flags,
            shortWindows = windows,
        )
    }

    /** Utility for tests and synthetic verification: a sine wave at [amplitude] (<= 32767). */
    fun synthesizeSine(
        frequencyHz: Double,
        sampleRateHz: Int,
        sampleCount: Int,
        amplitude: Int,
    ): ShortArray {
        val out = ShortArray(sampleCount)
        val omega = 2.0 * Math.PI * frequencyHz / sampleRateHz
        for (i in 0 until sampleCount) {
            out[i] = (amplitude * kotlin.math.sin(omega * i)).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
