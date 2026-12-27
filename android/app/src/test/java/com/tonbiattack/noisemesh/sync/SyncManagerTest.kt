package com.tonbiattack.noisemesh.sync

import com.tonbiattack.noisemesh.measurement.MeasurementSample
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

class SyncManagerTest {
    private class FakeConfigStore(var config: SyncConfig = SyncConfig()) : SyncConfigStore {
        override fun load(): SyncConfig = config
        override fun save(config: SyncConfig) {
            this.config = config
        }
    }

    private class FakeTransport : SyncTransport {
        val ingestBodies = mutableListOf<JSONObject>()
        val ingestTokens = mutableListOf<String>()
        var pairResponse: () -> PairOutcome = { PairOutcome.Retryable("unused") }
        var ingestHandler: (JSONObject) -> IngestOutcome = { body -> acceptAll(body) }

        override fun postPair(baseUrl: String, request: PairRequest): PairOutcome = pairResponse()
        override fun postIngest(baseUrl: String, token: String, body: JSONObject): IngestOutcome {
            ingestBodies += body
            ingestTokens += token
            return ingestHandler(body)
        }

        companion object {
            fun acceptAll(body: JSONObject): IngestOutcome {
                val keys = mutableSetOf<String>()
                body.optJSONArray("measurements")?.let { array ->
                    for (i in 0 until array.length()) {
                        val item = array.getJSONObject(i)
                        keys += "m|${item.getString("session_id")}|${item.getLong("seq")}"
                    }
                }
                body.optJSONArray("events")?.let { array ->
                    for (i in 0 until array.length()) {
                        val item = array.getJSONObject(i)
                        keys += "e|${item.getString("session_id")}|${item.getLong("seq")}"
                    }
                }
                body.optJSONArray("heartbeats")?.let { array ->
                    for (i in 0 until array.length()) {
                        val item = array.getJSONObject(i)
                        keys += "h|${item.getString("session_id")}|${item.getLong("seq")}"
                    }
                }
                return IngestOutcome.Accepted(keys, Thresholds.DEFAULT)
            }
        }
    }

    private val sensorId = "sensor-abc12345"
    private val token = "nm_0123456789abcdef0123456789abcdef"

    private fun sample(seq: Long, capturedAtMs: Long = 1_700_000_000_000L + seq * 1000) = MeasurementSample(
        sessionId = "session-1",
        seq = seq,
        capturedAtMs = capturedAtMs,
        durationMs = 1000,
        rmsDbfs = -50.0,
        peakDbfs = -40.0,
        qualityFlags = emptySet(),
        shortWindows = emptyList(),
    )

    private fun pairedManager(
        clock: () -> Long = { 1_700_000_000_000L },
        transport: FakeTransport = FakeTransport(),
        queueFile: File = File.createTempFile("sync-manager", ".jsonl").apply { delete() },
        configStore: FakeConfigStore = FakeConfigStore(
            SyncConfig(
                baseUrl = "https://noise.example.com",
                room = "Bedroom",
                displayName = "Sensor",
                sensorId = sensorId,
                thresholds = Thresholds.DEFAULT,
            ),
        ),
        secretStore: InMemorySecretStore = InMemorySecretStore().apply { saveToken(token) },
    ): Triple<FakeTransport, FakeConfigStore, InMemorySecretStore> {
        SyncManager.resetForTest(
            configStore = configStore,
            secretStore = secretStore,
            queueFile = queueFile,
            transport = transport,
            clock = clock,
            platform = { PlatformStatus(batteryPct = 80, charging = true, samplingState = "stopped") },
            random = Random(7),
        )
        return Triple(transport, configStore, secretStore)
    }

    @Test
    fun pairedStateIsLoadedFromConfigAndSecretStore() {
        pairedManager()
        val state = SyncManager.state.value
        assertTrue(state.paired)
        assertEquals(sensorId, state.sensorId)
        assertTrue(state.thresholds != null)
        assertEquals("https://noise.example.com", state.baseUrl)
        assertEquals("Bedroom", state.room)
    }

    @Test
    fun enqueuedMeasurementsAreAckedAndRemovedAfterSuccessfulFlush() {
        val (transport, _, _) = pairedManager()
        SyncManager.enqueueMeasurement(sample(0))
        SyncManager.enqueueMeasurement(sample(1))
        assertEquals(2, SyncManager.state.value.queueSize)

        val acked = SyncManager.flushOnce()
        assertEquals(2, acked)
        assertEquals(0, SyncManager.state.value.queueSize)
        assertEquals(0, SyncManager.state.value.droppedCount)
        assertEquals(1_700_000_000_000L, SyncManager.state.value.lastSuccessAtMs)
        assertFalse(SyncManager.state.value.offline)
        assertNull(SyncManager.state.value.lastError)
        assertEquals(1, transport.ingestBodies.size)
        assertEquals(token, transport.ingestTokens.single())
        val body = transport.ingestBodies.single()
        assertEquals(sensorId, body.getString("sensor_id"))
        assertEquals(2, body.getJSONArray("measurements").length())
    }

    @Test
    fun retryableFailureKeepsQueueAndMarksOfflineAfterRepeatedFailures() {
        val (transport, _, _) = pairedManager()
        transport.ingestHandler = { IngestOutcome.Retryable("connection refused") }
        SyncManager.enqueueMeasurement(sample(0))
        repeat(SyncManager.OFFLINE_AFTER_FAILURES - 1) {
            SyncManager.flushOnce()
            assertFalse(SyncManager.state.value.offline)
        }
        SyncManager.flushOnce()
        assertTrue(SyncManager.state.value.offline)
        assertEquals(1, SyncManager.state.value.queueSize)
        assertTrue(SyncManager.state.value.lastError!!.contains("connection refused"))

        // Server recovers: the same queued entry is acknowledged and the offline flag clears.
        transport.ingestHandler = { body -> FakeTransport.acceptAll(body) }
        assertEquals(1, SyncManager.flushOnce())
        assertEquals(0, SyncManager.state.value.queueSize)
        assertFalse(SyncManager.state.value.offline)
        assertNull(SyncManager.state.value.lastError)
    }

    @Test
    fun revokedTokenClearsCredentialsAndKeepsQueue() {
        val transport = FakeTransport()
        val (_, _, secretStore) = pairedManager(transport = transport)
        SyncManager.enqueueMeasurement(sample(0))
        transport.ingestHandler = { IngestOutcome.Rejected(statusCode = 403, message = "sensor token revoked") }
        assertEquals(0, SyncManager.flushOnce())
        assertFalse(SyncManager.state.value.paired)
        assertTrue(SyncManager.state.value.offline)
        assertTrue(SyncManager.state.value.lastError!!.contains("失効"))
        assertNull(secretStore.loadToken())
        assertEquals(1, SyncManager.state.value.queueSize)
        // Without a token, further flushes never call the transport.
        assertEquals(0, SyncManager.flushOnce())
        assertEquals(1, transport.ingestBodies.size)
    }

    @Test
    fun transportRefusalWithStatusZeroKeepsDataQueued() {
        val (transport, _, _) = pairedManager()
        transport.ingestHandler = { IngestOutcome.Rejected(statusCode = 0, message = "URL not allowed") }
        SyncManager.enqueueMeasurement(sample(0))
        assertEquals(0, SyncManager.flushOnce())
        assertEquals(1, SyncManager.state.value.queueSize)
        assertEquals(0, SyncManager.state.value.droppedCount)
        assertTrue(SyncManager.state.value.lastError!!.contains("URL not allowed"))
    }

    @Test
    fun permanentRejectionDropsOnlyTheOffendingBatchAndCountsLoss() {
        val (transport, _, _) = pairedManager()
        transport.ingestHandler = { IngestOutcome.Rejected(statusCode = 400, message = "schema_errors") }
        SyncManager.enqueueMeasurement(sample(0))
        SyncManager.enqueueMeasurement(sample(1))
        assertEquals(0, SyncManager.flushOnce())
        assertEquals(0, SyncManager.state.value.queueSize)
        assertEquals(2, SyncManager.state.value.droppedCount)
        assertTrue(SyncManager.state.value.lastError!!.contains("HTTP 400"))
    }

    @Test
    fun emptyAcceptedReplyIsTreatedAsRetryable() {
        val (transport, _, _) = pairedManager()
        transport.ingestHandler = { IngestOutcome.Accepted(emptySet(), Thresholds.DEFAULT) }
        SyncManager.enqueueMeasurement(sample(0))
        assertEquals(0, SyncManager.flushOnce())
        assertEquals(1, SyncManager.state.value.queueSize)
        assertTrue(SyncManager.state.value.lastError!!.isNotBlank())
    }

    @Test
    fun batchesAreCappedAt300Items() {
        val (transport, _, _) = pairedManager()
        repeat(350) { SyncManager.enqueueMeasurement(sample(it.toLong())) }
        assertEquals(350, SyncManager.state.value.queueSize)
        val acked = SyncManager.flushOnce()
        assertEquals(350, acked)
        assertEquals(0, SyncManager.state.value.queueSize)
        assertEquals(2, transport.ingestBodies.size)
        assertTrue(transport.ingestBodies[0].getJSONArray("measurements").length() <= 300)
        assertEquals(300, transport.ingestBodies[0].getJSONArray("measurements").length())
        assertEquals(50, transport.ingestBodies[1].getJSONArray("measurements").length())
    }

    @Test
    fun queuePersistsAcrossProcessRestart() {
        val file = File.createTempFile("sync-restart", ".jsonl").apply { delete() }
        pairedManager(queueFile = file)
        SyncManager.enqueueMeasurement(sample(0))
        SyncManager.enqueueMeasurement(sample(1))
        assertEquals(2, SyncManager.state.value.queueSize)

        // Simulate restart: new stores, same queue file.
        pairedManager(queueFile = file)
        assertEquals(2, SyncManager.state.value.queueSize)
        assertEquals(2, SyncManager.flushOnce())
        assertEquals(0, SyncManager.state.value.queueSize)
    }

    @Test
    fun stoppingServiceEnqueuesFinalHeartbeat() {
        val (transport, _, _) = pairedManager()
        SyncManager.enqueueHeartbeat("running")
        SyncManager.onServiceStopped()
        assertEquals(2, SyncManager.state.value.queueSize)
        val queued = SyncManager.flushOnce()
        assertEquals(2, queued)
        assertEquals(0, SyncManager.state.value.queueSize)
        val body = transport.ingestBodies.single()
        val heartbeats = body.getJSONArray("heartbeats")
        assertEquals(2, heartbeats.length())
        assertEquals("running", heartbeats.getJSONObject(0).getString("sampling_state"))
        assertEquals("stopped", heartbeats.getJSONObject(1).getString("sampling_state"))
    }

    @Test
    fun unpairedSensorDoesNotQueueAnything() {
        val configStore = FakeConfigStore(SyncConfig(baseUrl = "https://noise.example.com", room = "Bedroom"))
        val secretStore = InMemorySecretStore()
        pairedManager(configStore = configStore, secretStore = secretStore)
        assertFalse(SyncManager.state.value.paired)
        SyncManager.enqueueMeasurement(sample(0))
        assertEquals(0, SyncManager.state.value.queueSize)
        assertEquals(0, SyncManager.flushOnce())
    }

    @Test
    fun forgetSensorClearsTokenConfigAndQueue() {
        val (_, configStore, secretStore) = pairedManager()
        SyncManager.enqueueMeasurement(sample(0))
        SyncManager.forgetSensor()
        assertFalse(SyncManager.state.value.paired)
        assertNull(SyncManager.state.value.sensorId)
        assertNull(secretStore.loadToken())
        assertEquals("", configStore.load().sensorId)
        assertEquals(0, SyncManager.state.value.queueSize)
    }

    @Test
    fun updateSettingsNormalizesBaseUrlAndTrimsRoom() {
        val (_, configStore, _) = pairedManager()
        SyncManager.updateSettings(" https://noise.example.com/ ", "  Bedroom  ", "  Sensor  ")
        assertEquals("https://noise.example.com", configStore.load().baseUrl)
        assertEquals("Bedroom", configStore.load().room)
        assertEquals("Sensor", configStore.load().displayName)
        assertEquals("https://noise.example.com", SyncManager.state.value.baseUrl)
    }

    @Test
    fun parseWireTimestampHandlesFractionalSeconds() {
        assertEquals(1_700_000_000_123L, parseWireTimestampToMs("2023-11-14T22:13:20.123Z"))
        assertNull(parseWireTimestampToMs("bad"))
    }
}
