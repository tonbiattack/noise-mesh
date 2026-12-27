package com.tonbiattack.noisemesh.measurement

import com.tonbiattack.noisemesh.audio.AudioConfig
import com.tonbiattack.noisemesh.audio.PcmAnalyzer
import com.tonbiattack.noisemesh.audio.PcmSource
import com.tonbiattack.noisemesh.audio.QualityFlag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasurementEngineTest {
    private class FakeSource(
        private val pcm: ShortArray,
        private val chunkSize: Int = 1600,
        private val readErrors: MutableList<Int> = mutableListOf(),
    ) : PcmSource {
        override val config = AudioConfig("TEST", 16000, 1, "pcm_16bit", "unprocessed")
        override val bufferSizeSamples = pcm.size
        var opened = false
        var closed = false
        private var cursor = 0

        override fun open() {
            opened = true
            cursor = 0
        }

        override fun read(buffer: ShortArray, offset: Int, count: Int): Int {
            if (readErrors.isNotEmpty()) {
                val next = readErrors.removeAt(0)
                if (next <= 0) return next
            }
            if (cursor >= pcm.size) return 0
            val n = minOf(count, chunkSize, pcm.size - cursor, buffer.size - offset)
            if (n <= 0) return 0
            System.arraycopy(pcm, cursor, buffer, offset, n)
            cursor += n
            return n
        }

        override fun close() {
            closed = true
        }
    }

    private class RecordingListener : MeasurementEngine.Listener {
        val states = mutableListOf<SamplingState>()
        val configs = mutableListOf<AudioConfig>()
        val samples = mutableListOf<MeasurementSample>()

        override fun onState(state: SamplingState, message: String?) {
            states += state
        }

        override fun onAudioConfig(config: AudioConfig) {
            configs += config
        }

        override fun onSample(sample: MeasurementSample) {
            samples += sample
        }
    }

    @Test
    fun oneSecondWindowEmitsSampleWithSameSessionAndIncreasingSeq() {
        val pcm = PcmAnalyzer.synthesizeSine(1000.0, 16000, 16000 * 2, 16384)
        val source = FakeSource(pcm)
        val listener = RecordingListener()
        val engine = MeasurementEngine(
            source = source,
            listener = listener,
            newSessionId = { "sess-1" },
            sleepMs = {},
        )
        engine.open()
        assertTrue(engine.pumpOnce())
        assertTrue(engine.pumpOnce())
        engine.close()

        assertTrue(source.opened)
        assertTrue(source.closed)
        assertEquals(listOf(SamplingState.RUNNING), listener.states)
        assertEquals(1, listener.configs.size)
        assertEquals(2, listener.samples.size)
        assertEquals("sess-1", listener.samples[0].sessionId)
        assertEquals("sess-1", listener.samples[1].sessionId)
        assertEquals(0L, listener.samples[0].seq)
        assertEquals(1L, listener.samples[1].seq)
        assertEquals(1000, listener.samples[0].durationMs)
        assertEquals(-9.03, listener.samples[0].rmsDbfs, 0.2)
        assertFalse(listener.samples[0].qualityFlags.contains(QualityFlag.CLIPPED))
    }

    @Test
    fun stopRequestStopsPumping() {
        val pcm = ShortArray(16000)
        val source = FakeSource(pcm)
        val listener = RecordingListener()
        val engine = MeasurementEngine(source, listener, newSessionId = { "s" }, sleepMs = {})
        engine.open()
        engine.requestStop()
        assertFalse(engine.pumpOnce())
        engine.close()
        assertTrue(listener.samples.isEmpty())
    }

    @Test
    fun fatalReadErrorReportsErrorState() {
        val source = FakeSource(ShortArray(16000), readErrors = mutableListOf(MeasurementEngine.READ_FATAL_DEAD_OBJECT))
        val listener = RecordingListener()
        val engine = MeasurementEngine(source, listener, newSessionId = { "s" }, sleepMs = {})
        engine.open()
        assertFalse(engine.pumpOnce())
        assertEquals(SamplingState.ERROR, listener.states.last())
        engine.close()
    }

    @Test
    fun transientReadErrorIsRetried() {
        val pcm = PcmAnalyzer.synthesizeSine(1000.0, 16000, 16000, 16384)
        val source = FakeSource(pcm, readErrors = mutableListOf(-4, -4))
        val listener = RecordingListener()
        val engine = MeasurementEngine(source, listener, newSessionId = { "s" }, sleepMs = {})
        engine.open()
        assertTrue(engine.pumpOnce())
        engine.close()
        assertEquals(1, listener.samples.size)
    }
}
