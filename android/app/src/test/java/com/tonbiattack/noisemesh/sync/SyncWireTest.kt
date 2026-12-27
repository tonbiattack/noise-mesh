package com.tonbiattack.noisemesh.sync

import com.tonbiattack.noisemesh.audio.QualityFlag
import com.tonbiattack.noisemesh.event.DetectedEvent
import com.tonbiattack.noisemesh.measurement.MeasurementSample
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SyncWireTest {
    @Test
    fun measurementPayloadUsesUtcMillisAndClampedDbfs() {
        val sample = MeasurementSample(
            sessionId = "session-1",
            seq = 4,
            capturedAtMs = 1_700_000_000_123,
            durationMs = 1000,
            rmsDbfs = -12.3456,
            peakDbfs = 5.0,
            qualityFlags = setOf(QualityFlag.CLIPPED, QualityFlag.SILENT),
            shortWindows = emptyList(),
        )
        val payload = sample.toWirePayload("sensor-abc12345")
        assertEquals("sensor-abc12345", payload.getString("sensor_id"))
        assertEquals("session-1", payload.getString("session_id"))
        assertEquals(4, payload.getLong("seq"))
        assertEquals("2023-11-14T22:13:20.123Z", payload.getString("captured_at"))
        assertEquals(1000, payload.getInt("duration_ms"))
        assertEquals(-12.35, payload.getDouble("rms_dbfs"), 0.0001)
        assertEquals(0.0, payload.getDouble("peak_dbfs"), 0.0)
        val flags = payload.getJSONArray("quality_flags")
        assertEquals("silent", flags.getString(0))
        assertEquals("clipped", flags.getString(1))
    }

    @Test
    fun eventPayloadAllowsNullEndedAt() {
        val event = DetectedEvent(
            id = "event-1",
            startedAtMs = 1_700_000_000_000,
            endedAtMs = null,
            peakDbfs = -20.0,
            thresholdDbfs = -30.0,
            qualityFlags = setOf(QualityFlag.INCOMPLETE),
        )
        val payload = eventToWirePayload("sensor-abc12345", "session-1", 7, event)
        assertEquals("event-1", payload.getString("id"))
        assertEquals(7, payload.getLong("seq"))
        assertTrue(payload.isNull("ended_at"))
        assertEquals(-20.0, payload.getDouble("peak_dbfs"), 0.0)
        assertEquals(-30.0, payload.getDouble("threshold_dbfs"), 0.0)
        assertEquals("incomplete", payload.getJSONArray("quality_flags").getString(0))
    }

    @Test
    fun heartbeatPayloadClampsAndValidatesFields() {
        val payload = heartbeatToWirePayload(
            sensorId = "sensor-abc12345",
            sessionId = "h-session",
            seq = 0,
            capturedAtMs = 1_700_000_000_000,
            batteryPct = 150,
            charging = true,
            samplingState = "weird",
            queueSize = 5_000_000,
            appVersion = "version-that-is-far-too-long-for-contract",
        )
        assertEquals(100, payload.getInt("battery_pct"))
        assertTrue(payload.getBoolean("charging"))
        assertEquals("stopped", payload.getString("sampling_state"))
        assertEquals(1_000_000, payload.getInt("queue_size"))
        assertEquals(32, payload.getString("app_version").length)
        val empty = heartbeatToWirePayload(
            "sensor-abc12345", "h-session", 1, 1_700_000_000_000,
            batteryPct = null, charging = null, samplingState = "running",
            queueSize = 0, appVersion = "0.1.0",
        )
        assertTrue(empty.isNull("battery_pct"))
        assertTrue(empty.isNull("charging"))
        assertEquals("running", empty.getString("sampling_state"))
    }

    @Test
    fun ingestBodyOmitsEmptyArraysAndParsesAcceptedKeys() {
        val measurement = QueuedEntry(
            kind = EntryKind.MEASUREMENT,
            sensorId = "sensor-abc12345",
            sessionId = "s1",
            seq = 0,
            capturedAtMs = 1000,
            payloadJson = JSONObject().apply {
                put("sensor_id", "sensor-abc12345")
                put("session_id", "s1")
                put("seq", 0)
                put("captured_at", "2023-11-14T22:13:20.000Z")
            }.toString(),
        )
        val body = buildIngestBody("sensor-abc12345", 1_700_000_000_000L, listOf(measurement))
        assertEquals(1, body.getInt("version"))
        assertEquals("sensor-abc12345", body.getString("sensor_id"))
        assertEquals("2023-11-14T22:13:20.000Z", body.getString("sent_at"))
        assertEquals(1, body.getJSONArray("measurements").length())
        assertFalse(body.has("events"))
        assertFalse(body.has("heartbeats"))

        val response = """
            {
              "version": 1,
              "accepted": {
                "measurements": [{"session_id": "s1", "seq": 0}],
                "events": [{"id": "e1", "session_id": "s2", "seq": 3}],
                "heartbeats": [{"session_id": "h1", "seq": 1}]
              },
              "server_time": "2023-11-14T22:13:20.000Z",
              "thresholds": {
                "start_dbfs": -30.0, "end_dbfs": -36.0,
                "start_hold_ms": 200, "end_hold_ms": 1000,
                "merge_gap_ms": 500, "cooldown_ms": 2000
              }
            }
        """.trimIndent()
        val parsed = parseIngestResponse(response)
        assertEquals(
            setOf("m|s1|0", "e|s2|3", "h|h1|1"),
            parsed.acceptedKeys,
        )
        assertEquals(-30.0, parsed.thresholds.startDbfs, 0.0)
        assertEquals(1000, parsed.thresholds.endHoldMs)
    }

    @Test
    fun parsePairResponseValidatesVersionAndIdentity() {
        val valid = """
            {
              "version": 1,
              "sensor_id": "sensor-abc12345",
              "token": "nm_0123456789abcdef0123456789abcdef",
              "thresholds": {
                "start_dbfs": -30.0, "end_dbfs": -36.0,
                "start_hold_ms": 200, "end_hold_ms": 1000,
                "merge_gap_ms": 500, "cooldown_ms": 2000
              }
            }
        """.trimIndent()
        val parsed = parsePairResponse(valid)
        assertEquals("sensor-abc12345", parsed.sensorId)
        assertEquals("nm_0123456789abcdef0123456789abcdef", parsed.token)
        assertThrows(IllegalArgumentException::class.java) {
            parsePairResponse(valid.replace("\"version\": 1", "\"version\": 2"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            parsePairResponse(valid.replace("sensor-abc12345", "SENSOR-bad"))
        }
    }

    @Test
    fun pairingCodeRequiresExactlyEightLettersOrDigits() {
        assertEquals("ABCD-2345", normalizePairingCode(" abcd 2345 "))
        assertEquals("ABCD-2345", normalizePairingCode("ABCD-2345"))
        assertThrows(IllegalArgumentException::class.java) { normalizePairingCode("ABCD-234") }
        assertThrows(IllegalArgumentException::class.java) { normalizePairingCode("ABCD_2345") }
    }

    @Test
    fun transportGuardOnlyAllowsHttpsOrLoopbackHttp() {
        assertTrue(TransportGuard.isAllowedBaseUrl("https://noise.example.com:8443"))
        assertTrue(TransportGuard.isAllowedBaseUrl("http://localhost:8000"))
        assertTrue(TransportGuard.isAllowedBaseUrl("http://127.0.0.1:8000"))
        assertTrue(TransportGuard.isAllowedBaseUrl("http://[::1]:8000"))
        assertFalse(TransportGuard.isAllowedBaseUrl("http://192.168.1.10:8000"))
        assertFalse(TransportGuard.isAllowedBaseUrl("http://localhost.example.com:8000"))
        assertFalse(TransportGuard.isAllowedBaseUrl("ftp://localhost"))
        assertFalse(TransportGuard.isAllowedBaseUrl(""))
        assertEquals("https://example.com/api", TransportGuard.normalizeBaseUrl(" https://example.com/api/ "))
    }

    @Test
    fun retryPolicyStaysWithinExponentialCap() {
        val random = Random(1234)
        for (attempt in 0..20) {
            val expectedCap = minOf(RetryPolicy.MAX_DELAY_MS, RetryPolicy.BASE_DELAY_MS shl minOf(attempt, 16))
            repeat(20) {
                val delay = RetryPolicy.delayForAttempt(attempt, random)
                assertTrue(delay >= 0)
                assertTrue(delay <= expectedCap)
            }
        }
    }

    @Test
    fun timestampParserAcceptsContractFormats() {
        assertEquals(1_700_000_000_000, parseWireTimestampToMs("2023-11-14T22:13:20Z"))
        assertEquals(1_700_000_000_123, parseWireTimestampToMs("2023-11-14T22:13:20.123Z"))
        assertNull(parseWireTimestampToMs("not-a-timestamp"))
    }

    @Test
    fun queueEntryRoundTripsAndReusesIdempotencyKey() {
        val entry = QueuedEntry(
            kind = EntryKind.EVENT,
            sensorId = "sensor-abc12345",
            sessionId = "s1",
            seq = 2,
            capturedAtMs = 1234,
            payloadJson = JSONObject().put("sensor_id", "sensor-abc12345").toString(),
        )
        val restored = QueuedEntry.fromJsonObject(entry.toLineJson())
        assertEquals(entry, restored)
        assertEquals("sensor-abc12345|e|s1|2", entry.key)
    }
}
