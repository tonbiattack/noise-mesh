package com.tonbiattack.noisemesh.event

import com.tonbiattack.noisemesh.audio.QualityFlag
import com.tonbiattack.noisemesh.measurement.MeasurementSample
import java.util.UUID

/**
 * Per-sensor burst detection thresholds. All levels are uncalibrated dBFS.
 * Defaults are starting points to be tuned with real measurements.
 */
data class EventThresholds(
    val startDbfs: Double = -35.0,
    val endDbfs: Double = -45.0,
    val startHoldMs: Int = 200,
    val endHoldMs: Int = 500,
    val mergeGapMs: Int = 1000,
    val cooldownMs: Int = 0,
    val gapToleranceMs: Int = 150,
) {
    init {
        require(endDbfs <= startDbfs) { "endDbfs must be <= startDbfs" }
        require(startHoldMs >= 0) { "startHoldMs must be >= 0" }
        require(endHoldMs >= 0) { "endHoldMs must be >= 0" }
        require(mergeGapMs >= 0) { "mergeGapMs must be >= 0" }
        require(cooldownMs >= 0) { "cooldownMs must be >= 0" }
        require(gapToleranceMs >= 0) { "gapToleranceMs must be >= 0" }
    }
}

/** One short analysis window (100 ms by default) with its absolute start time. */
data class TimedWindow(
    val startedAtMs: Long,
    val durationMs: Int,
    val peakDbfs: Double,
    val qualityFlags: Set<QualityFlag>,
) {
    val endedAtMs: Long get() = startedAtMs + durationMs
}

/** A detected burst event. No source or person is inferred. */
data class DetectedEvent(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val peakDbfs: Double,
    val thresholdDbfs: Double,
    val qualityFlags: Set<QualityFlag>,
)

/** Converts a 1-second measurement's short windows into absolute-time windows. */
fun MeasurementSample.toTimedWindows(sampleRateHz: Int): List<TimedWindow> =
    shortWindows.map { window ->
        TimedWindow(
            startedAtMs = capturedAtMs + window.startOffset * 1000L / sampleRateHz,
            durationMs = window.durationMs,
            peakDbfs = window.peakDbfs,
            qualityFlags = window.qualityFlags,
        )
    }

/**
 * State machine for burst detection:
 * - start when peak >= startDbfs continuously for startHoldMs
 * - end when peak <= endDbfs continuously for endHoldMs
 * - merge events separated by <= mergeGapMs of quiet windows
 * - ignore new starts during cooldownMs after an event is emitted
 * - missing windows (time gap or read/mic error) close an active event with gap + incomplete
 *
 * Events are emitted once (after the merge window passes or on flush), so the same event is
 * never emitted twice and windows are never assigned to two events.
 */
class BurstDetector(
    private val thresholds: EventThresholds = EventThresholds(),
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private data class Active(
        val id: String,
        val startedAtMs: Long,
        var peakDbfs: Double,
        val qualityFlags: MutableSet<QualityFlag>,
        var lastAboveEndMs: Long,
    )

    private var active: Active? = null
    private var pending: DetectedEvent? = null
    private var lastWindowEndMs: Long? = null
    private var cooldownUntilMs: Long = Long.MIN_VALUE

    private var aboveStartRunMs = 0
    private var aboveStartCandidateMs = 0L
    private var aboveStartPeak = Double.NEGATIVE_INFINITY
    private val aboveStartFlags = mutableSetOf<QualityFlag>()

    private var belowEndRunMs = 0
    private var belowEndStartMs = 0L

    /** Feeds one short window and returns events finalized by this call. */
    fun onWindow(window: TimedWindow): List<DetectedEvent> {
        val emitted = mutableListOf<DetectedEvent>()

        val previousEnd = lastWindowEndMs
        if (previousEnd != null && window.startedAtMs - previousEnd > thresholds.gapToleranceMs) {
            // Missing data: never merge across a gap.
            pending?.let {
                emitted += it
                cooldownUntilMs = (it.endedAtMs ?: it.startedAtMs) + thresholds.cooldownMs
                pending = null
            }
            active?.let {
                val closed = DetectedEvent(
                    id = it.id,
                    startedAtMs = it.startedAtMs,
                    endedAtMs = previousEnd,
                    peakDbfs = it.peakDbfs,
                    thresholdDbfs = thresholds.startDbfs,
                    qualityFlags = it.qualityFlags + QualityFlag.GAP + QualityFlag.INCOMPLETE,
                )
                emitted += closed
                cooldownUntilMs = previousEnd + thresholds.cooldownMs
                active = null
            }
            resetStartRun()
            resetEndRun()
        }

        if (window.qualityFlags.contains(QualityFlag.READ_ERROR) ||
            window.qualityFlags.contains(QualityFlag.MIC_ERROR)
        ) {
            // A failed read is a missing window, not a quiet one.
            pending?.let {
                emitted += it
                cooldownUntilMs = (it.endedAtMs ?: it.startedAtMs) + thresholds.cooldownMs
                pending = null
            }
            active?.let {
                val closed = DetectedEvent(
                    id = it.id,
                    startedAtMs = it.startedAtMs,
                    endedAtMs = previousEnd ?: it.lastAboveEndMs,
                    peakDbfs = it.peakDbfs,
                    thresholdDbfs = thresholds.startDbfs,
                    qualityFlags = it.qualityFlags + QualityFlag.GAP + QualityFlag.INCOMPLETE,
                )
                emitted += closed
                cooldownUntilMs = (closed.endedAtMs ?: closed.startedAtMs) + thresholds.cooldownMs
                active = null
            }
            resetStartRun()
            resetEndRun()
            lastWindowEndMs = window.endedAtMs
            return emitted
        }

        pending?.let { event ->
            val endedAt = event.endedAtMs ?: event.startedAtMs
            if (window.startedAtMs - endedAt > thresholds.mergeGapMs) {
                emitted += event
                cooldownUntilMs = endedAt + thresholds.cooldownMs
                pending = null
            }
        }

        val current = active
        if (current != null) {
            if (window.peakDbfs <= thresholds.endDbfs) {
                if (belowEndRunMs == 0) belowEndStartMs = window.startedAtMs
                belowEndRunMs += window.durationMs
                if (belowEndRunMs >= thresholds.endHoldMs) {
                    val closed = DetectedEvent(
                        id = current.id,
                        startedAtMs = current.startedAtMs,
                        endedAtMs = belowEndStartMs,
                        peakDbfs = current.peakDbfs,
                        thresholdDbfs = thresholds.startDbfs,
                        qualityFlags = current.qualityFlags.toSet(),
                    )
                    pending = closed
                    active = null
                    resetEndRun()
                    resetStartRun()
                }
            } else {
                resetEndRun()
                current.peakDbfs = maxOf(current.peakDbfs, window.peakDbfs)
                current.qualityFlags += window.qualityFlags
                current.lastAboveEndMs = window.endedAtMs
            }
        } else {
            if (window.peakDbfs >= thresholds.startDbfs) {
                if (aboveStartRunMs == 0) {
                    aboveStartCandidateMs = window.startedAtMs
                    aboveStartPeak = window.peakDbfs
                    aboveStartFlags.clear()
                    aboveStartFlags += window.qualityFlags
                } else {
                    aboveStartPeak = maxOf(aboveStartPeak, window.peakDbfs)
                    aboveStartFlags += window.qualityFlags
                }
                aboveStartRunMs += window.durationMs
                if (aboveStartRunMs >= thresholds.startHoldMs) {
                    if (aboveStartCandidateMs >= cooldownUntilMs) {
                        val merged = pending
                        val endedAt = merged?.endedAtMs
                        if (merged != null && endedAt != null &&
                            aboveStartCandidateMs - endedAt <= thresholds.mergeGapMs
                        ) {
                            pending = null
                            active = Active(
                                id = merged.id,
                                startedAtMs = merged.startedAtMs,
                                peakDbfs = maxOf(merged.peakDbfs, aboveStartPeak),
                                qualityFlags = (merged.qualityFlags + aboveStartFlags).toMutableSet(),
                                lastAboveEndMs = window.endedAtMs,
                            )
                        } else {
                            active = Active(
                                id = newId(),
                                startedAtMs = aboveStartCandidateMs,
                                peakDbfs = aboveStartPeak,
                                qualityFlags = aboveStartFlags.toMutableSet(),
                                lastAboveEndMs = window.endedAtMs,
                            )
                        }
                    }
                    resetStartRun()
                }
            } else {
                resetStartRun()
            }
        }

        lastWindowEndMs = window.endedAtMs
        return emitted
    }

    /**
     * Ends the current stream. An active event is closed as incomplete; a pending event is
     * emitted. Returns all remaining events.
     */
    fun flush(): List<DetectedEvent> {
        val emitted = mutableListOf<DetectedEvent>()
        active?.let { current ->
            emitted += DetectedEvent(
                id = current.id,
                startedAtMs = current.startedAtMs,
                endedAtMs = current.lastAboveEndMs,
                peakDbfs = current.peakDbfs,
                thresholdDbfs = thresholds.startDbfs,
                qualityFlags = current.qualityFlags + QualityFlag.INCOMPLETE,
            )
            active = null
        }
        pending?.let {
            emitted += it
            pending = null
        }
        resetStartRun()
        resetEndRun()
        lastWindowEndMs = null
        cooldownUntilMs = Long.MIN_VALUE
        return emitted
    }

    private fun resetStartRun() {
        aboveStartRunMs = 0
        aboveStartPeak = Double.NEGATIVE_INFINITY
        aboveStartFlags.clear()
    }

    private fun resetEndRun() {
        belowEndRunMs = 0
    }
}
