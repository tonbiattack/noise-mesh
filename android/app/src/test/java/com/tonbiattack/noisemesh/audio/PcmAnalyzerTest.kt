package com.tonbiattack.noisemesh.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmAnalyzerTest {
    private val rate = 16000

    @Test
    fun fullScaleSinePeakIsZeroDbfs() {
        val samples = PcmAnalyzer.synthesizeSine(1000.0, rate, rate, 32767)
        val result = PcmAnalyzer.analyze(samples, rate)
        assertEquals(1000, result.durationMs)
        assertEquals(0.0, result.peakDbfs, 0.1)
        assertEquals(10, result.shortWindows.size)
        assertEquals(100, result.shortWindows.first().durationMs)
        assertTrue(result.qualityFlags.contains(QualityFlag.CLIPPED))
    }

    @Test
    fun halfScaleSineHasExpectedRmsAndNoClip() {
        // amplitude 16384: peak -6.02 dBFS, RMS -9.03 dBFS
        val samples = PcmAnalyzer.synthesizeSine(1000.0, rate, rate, 16384)
        val result = PcmAnalyzer.analyze(samples, rate)
        assertEquals(-6.02, result.peakDbfs, 0.1)
        assertEquals(-9.03, result.rmsDbfs, 0.1)
        assertFalse(result.qualityFlags.contains(QualityFlag.CLIPPED))
    }

    @Test
    fun silenceClampsToFloorAndFlagsSilent() {
        val samples = ShortArray(rate)
        val result = PcmAnalyzer.analyze(samples, rate)
        assertEquals(PcmLevels.FLOOR_DBFS, result.rmsDbfs, 0.0)
        assertEquals(PcmLevels.FLOOR_DBFS, result.peakDbfs, 0.0)
        assertTrue(result.qualityFlags.contains(QualityFlag.SILENT))
    }

    @Test
    fun shortWindowFlagsAreComputedPerWindow() {
        val half = rate / 2
        val samples = ShortArray(rate)
        // First 500 ms loud, last 500 ms silent.
        val loud = PcmAnalyzer.synthesizeSine(1000.0, rate, half, 30000)
        System.arraycopy(loud, 0, samples, 0, half)
        val result = PcmAnalyzer.analyze(samples, rate)
        assertEquals(10, result.shortWindows.size)
        assertFalse(result.shortWindows[0].qualityFlags.contains(QualityFlag.SILENT))
        assertTrue(result.shortWindows[9].qualityFlags.contains(QualityFlag.SILENT))
        assertTrue(result.shortWindows[9].rmsDbfs <= PcmLevels.SILENCE_RMS_DBFS)
    }

    @Test
    fun shortWindowCountForPartialBlock() {
        val samples = ShortArray(rate * 250 / 1000)
        val result = PcmAnalyzer.analyze(samples, rate)
        assertEquals(3, result.shortWindows.size)
        assertEquals(250, result.durationMs)
    }
}
