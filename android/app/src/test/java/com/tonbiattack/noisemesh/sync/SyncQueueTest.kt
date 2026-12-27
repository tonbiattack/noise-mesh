package com.tonbiattack.noisemesh.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SyncQueueTest {
    private fun entry(
        sensorId: String = "sensor-abc12345",
        kind: EntryKind = EntryKind.MEASUREMENT,
        sessionId: String = "s1",
        seq: Long = 0,
        capturedAtMs: Long = 1000,
    ) = QueuedEntry(
        kind = kind,
        sensorId = sensorId,
        sessionId = sessionId,
        seq = seq,
        capturedAtMs = capturedAtMs,
        payloadJson = JSONObject().put("sensor_id", sensorId).put("seq", seq).toString(),
    )

    private fun tempFile(): File = File.createTempFile("noise-mesh-queue", ".jsonl").apply { delete() }

    @Test
    fun appendIsIdempotentByQueueKey() {
        val queue = SyncQueue(tempFile())
        assertTrue(queue.append(entry(seq = 1)))
        assertFalse(queue.append(entry(seq = 1)))
        assertEquals(1, queue.size())
        assertTrue(queue.contains("sensor-abc12345|m|s1|1"))
        assertTrue(queue.containsKind("sensor-abc12345", EntryKind.MEASUREMENT))
        assertFalse(queue.containsKind("sensor-abc12345", EntryKind.EVENT))
    }

    @Test
    fun entriesSurviveReloadFromDisk() {
        val file = tempFile()
        val queue = SyncQueue(file, clock = { 5000 })
        queue.append(entry(kind = EntryKind.MEASUREMENT, seq = 0, capturedAtMs = 1000))
        queue.append(entry(kind = EntryKind.EVENT, seq = 1, capturedAtMs = 2000))
        queue.append(
            entry(
                kind = EntryKind.HEARTBEAT,
                sessionId = "h1",
                seq = 0,
                capturedAtMs = 3000,
            ),
        )
        val reloaded = SyncQueue(file, clock = { 5000 })
        assertEquals(3, reloaded.size())
        assertEquals(listOf(0L, 1L, 0L), reloaded.snapshot().map { it.seq })
        assertEquals(EntryKind.HEARTBEAT, reloaded.snapshot().last().kind)
    }

    @Test
    fun maxEntriesDropsOldestAndCountsDrops() {
        val file = tempFile()
        val queue = SyncQueue(file, maxEntries = 3, clock = { 10_000 })
        repeat(5) { queue.append(entry(seq = it.toLong(), capturedAtMs = 1000L + it)) }
        assertEquals(3, queue.size())
        assertEquals(listOf(2L, 3L, 4L), queue.snapshot().map { it.seq })
        assertEquals(2L, queue.dropped())
        assertNotNull(queue.lastDroppedAt())
        val reloaded = SyncQueue(file, maxEntries = 3, clock = { 10_000 })
        assertEquals(2L, reloaded.dropped())
        assertEquals(3, reloaded.size())
    }

    @Test
    fun pruneDropsEntriesOlderThanMaxAge() {
        val queue = SyncQueue(tempFile(), maxAgeMs = 1000, clock = { 10_000 })
        queue.append(entry(seq = 0, capturedAtMs = 1000))
        queue.append(entry(seq = 1, capturedAtMs = 9000))
        queue.prune(10_000)
        assertEquals(listOf(1L), queue.snapshot().map { it.seq })
        assertEquals(1L, queue.dropped())
    }

    @Test
    fun acknowledgeOnlyRemovesExactAcceptedKeys() {
        val queue = SyncQueue(tempFile())
        queue.append(entry(seq = 0))
        queue.append(entry(seq = 1))
        queue.append(entry(sensorId = "sensor-other999", seq = 0))
        val removed = queue.acknowledge(setOf("sensor-abc12345|m|s1|0", "sensor-abc12345|m|s1|99"))
        assertEquals(1, removed)
        assertEquals(2, queue.size())
        assertFalse(queue.contains("sensor-abc12345|m|s1|0"))
        assertTrue(queue.contains("sensor-abc12345|m|s1|1"))
        assertTrue(queue.contains("sensor-other999|m|s1|0"))
    }

    @Test
    fun discardCountsLostEntriesAndClearRemovesEverything() {
        val queue = SyncQueue(tempFile())
        queue.append(entry(seq = 0))
        queue.append(entry(seq = 1))
        val dropped = queue.discard(setOf("sensor-abc12345|m|s1|0"), 5000)
        assertEquals(1, dropped)
        assertEquals(1L, queue.dropped())
        assertEquals(5000L, queue.lastDroppedAt())
        assertEquals(1, queue.size())
        assertEquals(1, queue.clear())
        assertEquals(0, queue.size())
    }

    @Test
    fun corruptOrUnknownLinesAreSkippedWithoutLosingValidEntries() {
        val file = tempFile()
        file.writeText(
            "not-json\n" +
                "{\"type\":\"entry\",\"entry\":{\"kind\":\"m\",\"sensor_id\":\"sensor-abc12345\"," +
                "\"session_id\":\"s1\",\"seq\":0,\"captured_at_ms\":1000," +
                "\"payload\":{\"sensor_id\":\"sensor-abc12345\"}}}\n" +
                "{\"type\":\"meta\",\"dropped_count\":4,\"last_dropped_at_ms\":2000}\n",
        )
        val queue = SyncQueue(file, clock = { 5000 })
        assertEquals(1, queue.size())
        assertEquals(4L, queue.dropped())
        assertEquals(2000L, queue.lastDroppedAt())
    }

    @Test
    fun missingFileStartsEmpty() {
        val file = File(File.createTempFile("noise-mesh-missing", ".tmp").apply { delete() }.parentFile, "does-not-exist-${System.nanoTime()}.jsonl")
        val queue = SyncQueue(file)
        assertEquals(0, queue.size())
        assertNull(queue.lastDroppedAt())
    }
}
