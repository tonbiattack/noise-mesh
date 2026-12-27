package com.tonbiattack.noisemesh.sync

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import org.json.JSONObject

/**
 * Persistent send/retry queue. Entries are stored as JSON lines (measurement/event/heartbeat
 * payloads only; never audio samples) and survive process restart. The queue keeps at most
 * [maxEntries] entries and at most [maxAgeMs] of history (default 24 hours); entries that do not
 * fit are dropped oldest-first and counted so the UI can show an overflow warning.
 *
 * Deduplication key is (sensor_id, kind, session_id, seq), matching the server's unique
 * constraints and idempotency key.
 */
class SyncQueue(
    private val file: File,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val entries = LinkedHashMap<String, QueuedEntry>()
    private var droppedCount: Long = 0
    private var lastDroppedAtMs: Long? = null

    init {
        load()
        prune(clock())
    }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun dropped(): Long = droppedCount

    @Synchronized
    fun lastDroppedAt(): Long? = lastDroppedAtMs

    @Synchronized
    fun snapshot(): List<QueuedEntry> = orderedEntries()

    @Synchronized
    fun contains(key: String): Boolean = entries.containsKey(key)

    /** True when at least one entry of [kind] for [sensorId] is queued. */
    @Synchronized
    fun containsKind(sensorId: String, kind: EntryKind): Boolean =
        entries.values.any { it.sensorId == sensorId && it.kind == kind }

    /** Adds an entry unless the dedupe key is already queued. Returns false for duplicates. */
    @Synchronized
    fun append(entry: QueuedEntry): Boolean {
        if (entries.containsKey(entry.key)) return false
        entries[entry.key] = entry
        appendLine(entry)
        enforceLimits(clock())
        return true
    }

    /** Drops entries older than maxAgeMs and trims to maxEntries, counting each drop as overflow. */
    @Synchronized
    fun prune(nowMs: Long) {
        val cutoff = nowMs - maxAgeMs
        var changed = false
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.capturedAtMs < cutoff) {
                iterator.remove()
                recordDropped(nowMs)
                changed = true
            }
        }
        if (entries.size > maxEntries) {
            val ordered = orderedEntries()
            for (i in 0 until (entries.size - maxEntries)) {
                entries.remove(ordered[i].key)
                recordDropped(nowMs)
                changed = true
            }
        }
        if (changed) rewrite()
    }

    /**
     * Removes acknowledged entries. An entry is removed only when its exact
     * (sensor_id, kind, session_id, seq) key was returned as accepted by the server.
     */
    @Synchronized
    fun acknowledge(acceptedKeys: Set<String>): Int {
        var removed = 0
        for (key in acceptedKeys) {
            if (entries.remove(key) != null) removed += 1
        }
        if (removed > 0) rewrite()
        return removed
    }

    /**
     * Permanently rejects entries (e.g. the server refused the payload as invalid). They are
     * counted as dropped so the UI can report that data was lost, rather than silently discarded.
     */
    @Synchronized
    fun discard(keys: Set<String>, nowMs: Long = clock()): Int {
        var removed = 0
        for (key in keys) {
            if (entries.remove(key) != null) {
                removed += 1
                recordDropped(nowMs)
            }
        }
        if (removed > 0) rewrite()
        return removed
    }

    /** Drops every queued entry (used when a new sensor registration replaces the old identity). */
    @Synchronized
    fun clear(): Int {
        val removed = entries.size
        entries.clear()
        if (removed > 0) rewrite()
        return removed
    }

    private fun enforceLimits(nowMs: Long): Boolean {
        var changed = false
        if (entries.size > maxEntries) {
            val ordered = orderedEntries()
            for (i in 0 until (entries.size - maxEntries)) {
                entries.remove(ordered[i].key)
                recordDropped(nowMs)
                changed = true
            }
        }
        if (changed) rewrite()
        return changed
    }

    private fun orderedEntries(): List<QueuedEntry> = entries.values.sortedWith(
        compareBy<QueuedEntry> { it.capturedAtMs }
            .thenBy { it.kind.ordinal }
            .thenBy { it.sessionId }
            .thenBy { it.seq },
    )

    private fun recordDropped(nowMs: Long) {
        droppedCount += 1
        lastDroppedAtMs = nowMs
    }

    private fun load() {
        if (!file.exists()) return
        try {
            file.readLines(StandardCharsets.UTF_8).forEach { line ->
                if (line.isBlank()) return@forEach
                try {
                    val json = JSONObject(line)
                    when (json.optString("type")) {
                        "meta" -> {
                            droppedCount = json.optLong("dropped_count", 0L)
                            val at = json.optLong("last_dropped_at_ms", -1L)
                            lastDroppedAtMs = if (at >= 0) at else null
                        }
                        "entry" -> {
                            QueuedEntry.fromJsonObject(json.getJSONObject("entry"))
                                ?.let { entries.putIfAbsent(it.key, it) }
                        }
                        else -> {
                            QueuedEntry.fromLineJson(line)
                                ?.let { entries.putIfAbsent(it.key, it) }
                        }
                    }
                } catch (_: Exception) {
                    // A torn line at the end of a crash can be skipped; that entry is simply
                    // lost from the queue file.
                }
            }
        } catch (_: Exception) {
            // Unreadable queue file: start empty rather than crashing the sensor.
        }
    }

    private fun appendLine(entry: QueuedEntry) {
        try {
            file.parentFile?.mkdirs()
            FileOutputStream(file, true).use { out ->
                val line = JSONObject()
                    .put("type", "entry")
                    .put("entry", entry.toLineJson())
                    .toString() + "\n"
                out.write(line.toByteArray(StandardCharsets.UTF_8))
                out.fd.sync()
            }
        } catch (_: Exception) {
            // Keep the in-memory entry; the next rewrite persists it.
        }
    }

    private fun rewrite() {
        try {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            FileOutputStream(temp, false).use { out ->
                val meta = JSONObject()
                    .put("type", "meta")
                    .put("dropped_count", droppedCount)
                    .put("last_dropped_at_ms", lastDroppedAtMs ?: -1L)
                    .toString() + "\n"
                out.write(meta.toByteArray(StandardCharsets.UTF_8))
                for (entry in orderedEntries()) {
                    val line = JSONObject()
                        .put("type", "entry")
                        .put("entry", entry.toLineJson())
                        .toString() + "\n"
                    out.write(line.toByteArray(StandardCharsets.UTF_8))
                }
                out.fd.sync()
            }
            if (!temp.renameTo(file)) {
                temp.copyTo(file, overwrite = true)
                temp.delete()
            }
        } catch (_: Exception) {
            // Ignore write errors; queue remains in memory.
        }
    }

    companion object {
        const val DEFAULT_MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L
        const val DEFAULT_MAX_ENTRIES: Int = 50_000
    }
}
