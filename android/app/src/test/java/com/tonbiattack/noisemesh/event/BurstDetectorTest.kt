package com.tonbiattack.noisemesh.event

import com.tonbiattack.noisemesh.audio.QualityFlag
import com.tonbiattack.noisemesh.measurement.MeasurementSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstDetectorTest {
    private val thresholds = EventThresholds()

    private fun window(
        index: Int,
        peakDbfs: Double,
        flags: Set<QualityFlag> = emptySet(),
        durationMs: Int = 100,
    ) = TimedWindow(
        startedAtMs = index * durationMs.toLong(),
        durationMs = durationMs,
        peakDbfs = peakDbfs,
        qualityFlags = flags,
    )

    private fun feed(
        detector: BurstDetector,
        peaks: List<Double>,
        startIndex: Int = 0,
        flags: Set<QualityFlag> = emptySet(),
    ): List<DetectedEvent> {
        val emitted = mutableListOf<DetectedEvent>()
        peaks.forEachIndexed { offset, peak ->
            emitted += detector.onWindow(window(startIndex + offset, peak, flags))
        }
        return emitted
    }

    @Test
    fun singleBurstStartsAfterHoldAndEndsAfterLowerHold() {
        val detector = BurstDetector(thresholds)
        // 2 windows above start (-30), 5 windows below end (-60), then quiet windows to flush pending.
        val emitted = feed(detector, listOf(-30.0, -30.0) + List(5) { -60.0 } + List(7) { -60.0 })

        assertEquals(1, emitted.size)
        val event = emitted.single()
        assertEquals(0L, event.startedAtMs)
        assertEquals(200L, event.endedAtMs)
        assertEquals(-30.0, event.peakDbfs, 0.0001)
        assertEquals(thresholds.startDbfs, event.thresholdDbfs, 0.0001)
        assertTrue(event.qualityFlags.isEmpty())
    }

    @Test
    fun continuousSoundProducesOneEventAndFlushMarksIncomplete() {
        val detector = BurstDetector(thresholds)
        val emitted = feed(detector, List(20) { -30.0 })
        assertTrue(emitted.isEmpty())

        val flushed = detector.flush()
        assertEquals(1, flushed.size)
        val event = flushed.single()
        assertEquals(0L, event.startedAtMs)
        assertEquals(2000L, event.endedAtMs)
        assertEquals(-30.0, event.peakDbfs, 0.0001)
        assertTrue(event.qualityFlags.contains(QualityFlag.INCOMPLETE))
        assertTrue(detector.flush().isEmpty())
    }

    @Test
    fun shortSpikeBelowStartHoldIsIgnored() {
        val detector = BurstDetector(thresholds)
        val emitted = feed(detector, listOf(-30.0) + List(10) { -60.0 })
        assertTrue(emitted.isEmpty())
        assertTrue(detector.flush().isEmpty())
    }

    @Test
    fun briefDipBelowEndHoldDoesNotSplitEvent() {
        val detector = BurstDetector(thresholds)
        // 2 above start, 3 below end (300ms < 500ms), 1 above end, 5 below end, then flush.
        val peaks = listOf(-30.0, -30.0) + List(3) { -60.0 } + listOf(-40.0) + List(5) { -60.0 }
        val emitted = feed(detector, peaks)
        val flushed = detector.flush()
        val all = emitted + flushed

        assertEquals(1, all.size)
        val event = all.single()
        assertEquals(0L, event.startedAtMs)
        // Below-end run starts at window index 6 (600ms).
        assertEquals(600L, event.endedAtMs)
        assertEquals(-30.0, event.peakDbfs, 0.0001)
    }

    @Test
    fun eventsSeparatedByShortQuietGapAreMerged() {
        val detector = BurstDetector(thresholds)
        // Event 1: 0..200 above, 200..700 below -> closes with endedAt=200.
        // Quiet gap 700..800, event 2 starts at 800..1000 (within mergeGap 1000 of endedAt=200).
        val peaks = listOf(-30.0, -30.0) + List(5) { -60.0 } + listOf(-60.0) +
            listOf(-30.0, -30.0) + List(5) { -60.0 }
        val emitted = feed(detector, peaks)
        val flushed = detector.flush()
        val all = emitted + flushed

        assertEquals(1, all.size)
        val event = all.single()
        assertEquals(0L, event.startedAtMs)
        assertEquals(1000L, event.endedAtMs)
        assertEquals(-30.0, event.peakDbfs, 0.0001)
    }

    @Test
    fun missingWindowsCloseActiveEventWithGapAndIncomplete() {
        val detector = BurstDetector(thresholds)
        val emitted = mutableListOf<DetectedEvent>()
        emitted += detector.onWindow(window(0, -30.0))
        emitted += detector.onWindow(window(1, -30.0))
        // Jump from 200ms to 500ms: 300ms missing > gapTolerance 150ms.
        emitted += detector.onWindow(window(5, -60.0))

        assertEquals(1, emitted.size)
        val event = emitted.single()
        assertEquals(0L, event.startedAtMs)
        assertEquals(200L, event.endedAtMs)
        assertTrue(event.qualityFlags.contains(QualityFlag.GAP))
        assertTrue(event.qualityFlags.contains(QualityFlag.INCOMPLETE))
    }

    @Test
    fun readErrorWindowClosesActiveEventAsGap() {
        val detector = BurstDetector(thresholds)
        val emitted = mutableListOf<DetectedEvent>()
        emitted += detector.onWindow(window(0, -30.0))
        emitted += detector.onWindow(window(1, -30.0))
        emitted += detector.onWindow(window(2, -60.0, flags = setOf(QualityFlag.READ_ERROR)))

        assertEquals(1, emitted.size)
        val event = emitted.single()
        assertEquals(200L, event.endedAtMs)
        assertTrue(event.qualityFlags.contains(QualityFlag.GAP))
        assertTrue(event.qualityFlags.contains(QualityFlag.INCOMPLETE))
    }

    @Test
    fun cooldownSuppressesNewEventAfterEmission() {
        val detector = BurstDetector(thresholds.copy(cooldownMs = 2000))
        val emitted = mutableListOf<DetectedEvent>()
        // Event 1 closes at 700ms with endedAt=200; pending emitted at 1300ms -> cooldown until 2200ms.
        emitted += feed(detector, listOf(-30.0, -30.0) + List(5) { -60.0 } + List(6) { -60.0 })
        // New burst at 1300..1500 is inside cooldown and must be ignored.
        emitted += feed(detector, listOf(-30.0, -30.0), startIndex = 13)
        emitted += detector.flush()

        assertEquals(1, emitted.size)
        assertEquals(200L, emitted.single().endedAtMs)
    }

    @Test
    fun qualityFlagsFromEventWindowsPropagateButQuietTailFlagsDoNot() {
        val detector = BurstDetector(thresholds)
        val emitted = mutableListOf<DetectedEvent>()
        emitted += detector.onWindow(window(0, -30.0, setOf(QualityFlag.CLIPPED)))
        emitted += detector.onWindow(window(1, -30.0, setOf(QualityFlag.CLIPPED)))
        emitted += feed(detector, List(5) { -60.0 }, startIndex = 2, flags = setOf(QualityFlag.SILENT))
        emitted += feed(detector, List(4) { -60.0 }, startIndex = 7, flags = setOf(QualityFlag.SILENT))
        emitted += detector.flush()

        assertEquals(1, emitted.size)
        val event = emitted.single()
        assertTrue(event.qualityFlags.contains(QualityFlag.CLIPPED))
        assertFalse(event.qualityFlags.contains(QualityFlag.SILENT))
    }

    @Test
    fun separateEventsDoNotOverlapAndAlignToWindowBoundaries() {
        val detector = BurstDetector(thresholds)
        val emitted = mutableListOf<DetectedEvent>()
        // Event 1: 0..200 above, 200..700 below, then quiet until 1300 so pending emits.
        emitted += feed(detector, listOf(-30.0, -30.0) + List(5) { -60.0 } + List(6) { -60.0 })
        // Event 2: 1300..1500 above, 1500..2000 below, then flush.
        emitted += feed(detector, listOf(-30.0, -30.0) + List(5) { -60.0 }, startIndex = 13)
        emitted += detector.flush()

        assertEquals(2, emitted.size)
        val first = emitted[0]
        val second = emitted[1]
        assertEquals(0L, first.startedAtMs)
        assertEquals(200L, first.endedAtMs)
        assertEquals(1300L, second.startedAtMs)
        assertEquals(1500L, second.endedAtMs)
        assertTrue(first.endedAtMs!! <= second.startedAtMs)
        assertTrue(first.startedAtMs % 100L == 0L && first.endedAtMs % 100L == 0L)
        assertTrue(second.startedAtMs % 100L == 0L && second.endedAtMs!! % 100L == 0L)
        assertTrue(first.id != second.id)
    }

    @Test
    fun timedWindowsUseAbsoluteCaptureTimeAndSampleOffsets() {
        val sample = MeasurementSample(
            sessionId = "session",
            seq = 0,
            capturedAtMs = 1_000L,
            durationMs = 1_000,
            rmsDbfs = -30.0,
            peakDbfs = -20.0,
            qualityFlags = emptySet(),
            shortWindows = listOf(
                com.tonbiattack.noisemesh.audio.ShortWindow(0, 0, 100, -30.0, -20.0, emptySet()),
                com.tonbiattack.noisemesh.audio.ShortWindow(1, 1600, 100, -30.0, -20.0, emptySet()),
                com.tonbiattack.noisemesh.audio.ShortWindow(2, 3200, 100, -30.0, -20.0, emptySet()),
            ),
        )

        val windows = sample.toTimedWindows(16_000)

        assertEquals(listOf(1_000L, 1_100L, 1_200L), windows.map { it.startedAtMs })
        assertEquals(listOf(1_100L, 1_200L, 1_300L), windows.map { it.endedAtMs })
    }
}
