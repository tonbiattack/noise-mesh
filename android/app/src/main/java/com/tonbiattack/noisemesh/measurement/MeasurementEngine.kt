package com.tonbiattack.noisemesh.measurement

import com.tonbiattack.noisemesh.audio.PcmAnalyzer
import com.tonbiattack.noisemesh.audio.PcmSource
import com.tonbiattack.noisemesh.audio.QualityFlag
import com.tonbiattack.noisemesh.audio.ShortWindow
import java.util.UUID

/** One accepted 1-second measurement window, in memory only. */
data class MeasurementSample(
    val sessionId: String,
    val seq: Long,
    val capturedAtMs: Long,
    val durationMs: Int,
    val rmsDbfs: Double,
    val peakDbfs: Double,
    val qualityFlags: Set<QualityFlag>,
    val shortWindows: List<ShortWindow>,
)

enum class SamplingState {
    STOPPED,
    RUNNING,
    ERROR,
}

/**
 * Reads fixed-length windows from a [PcmSource], computes dBFS levels and quality flags,
 * and forwards in-memory results to the listener. It never writes PCM to disk or network.
 */
class MeasurementEngine(
    private val source: PcmSource,
    private val listener: Listener,
    private val sampleRateHz: Int = 16000,
    private val measurementWindowMs: Int = 1000,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val newSessionId: () -> String = { UUID.randomUUID().toString() },
    private val sleepMs: (Long) -> Unit = { Thread.sleep(it) },
    private val maxConsecutiveReadErrors: Int = 5,
) {
    interface Listener {
        fun onState(state: SamplingState, message: String?)
        fun onAudioConfig(config: com.tonbiattack.noisemesh.audio.AudioConfig)
        fun onSample(sample: MeasurementSample)
    }

    private val windowSamples: Int = sampleRateHz * measurementWindowMs / 1000
    private var windowBuffer = ShortArray(0)
    private var opened = false
    private var sessionId: String = ""
    private var seq: Long = 0

    @Volatile
    private var stopRequested = false

    @Volatile
    private var consecutiveReadErrors = 0

    val isRunning: Boolean
        get() = opened && !stopRequested

    /** Opens the capture source and emits RUNNING. Throws if the source cannot open. */
    fun open() {
        if (opened) return
        stopRequested = false
        source.open()
        opened = true
        windowBuffer = ShortArray(windowSamples)
        sessionId = newSessionId()
        seq = 0
        consecutiveReadErrors = 0
        listener.onAudioConfig(source.config)
        listener.onState(SamplingState.RUNNING, null)
    }

    fun requestStop() {
        stopRequested = true
    }

    /**
     * Collects and emits one measurement window. Returns true while the loop should continue,
     * false when stopped or on a fatal read error.
     */
    fun pumpOnce(): Boolean {
        if (!opened || stopRequested) return false
        val startedAt = clock()
        var filled = 0
        var readFailed = false
        while (filled < windowSamples && !stopRequested) {
            val read = source.read(windowBuffer, filled, windowSamples - filled)
            if (read > 0) {
                filled += read
                consecutiveReadErrors = 0
                continue
            }
            if (read == READ_FATAL_DEAD_OBJECT || read == READ_FATAL_INVALID_OPERATION) {
                opened = false
                listener.onState(SamplingState.ERROR, "マイクの読み取りが中断されました (code=$read)")
                return false
            }
            consecutiveReadErrors += 1
            if (consecutiveReadErrors >= maxConsecutiveReadErrors) {
                opened = false
                listener.onState(SamplingState.ERROR, "マイクの読み取りに失敗しました (code=$read)")
                return false
            }
            readFailed = true
            if (filled > 0) break
            sleepMs(20)
        }
        if (stopRequested || filled == 0) return !stopRequested
        val samples = if (filled == windowSamples) windowBuffer else windowBuffer.copyOf(filled)
        val aggregate = PcmAnalyzer.analyze(samples, sampleRateHz)
        val flags = aggregate.qualityFlags.toMutableSet()
        if (readFailed) flags += QualityFlag.READ_ERROR
        val sample = MeasurementSample(
            sessionId = sessionId,
            seq = seq,
            capturedAtMs = startedAt,
            durationMs = aggregate.durationMs,
            rmsDbfs = aggregate.rmsDbfs,
            peakDbfs = aggregate.peakDbfs,
            qualityFlags = flags,
            shortWindows = aggregate.shortWindows,
        )
        seq += 1
        listener.onSample(sample)
        return true
    }

    /** Stops reading and releases the source. */
    fun close() {
        stopRequested = true
        opened = false
        source.close()
    }

    companion object {
        // AudioRecord error codes; duplicated as constants so JVM tests do not need Android.
        const val READ_FATAL_DEAD_OBJECT = -6
        const val READ_FATAL_INVALID_OPERATION = -3
    }
}
