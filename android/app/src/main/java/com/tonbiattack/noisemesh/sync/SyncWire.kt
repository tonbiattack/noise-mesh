package com.tonbiattack.noisemesh.sync

import com.tonbiattack.noisemesh.audio.AudioConfig
import com.tonbiattack.noisemesh.event.DetectedEvent
import com.tonbiattack.noisemesh.event.EventThresholds
import com.tonbiattack.noisemesh.measurement.MeasurementSample
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Contract v1 UTC timestamp formatter (always millisecond precision with trailing Z). */
private val UTC_MILLIS: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

fun formatUtcMillis(epochMs: Long): String = UTC_MILLIS.format(Instant.ofEpochMilli(epochMs))

private fun clampDbfs(value: Double): Double {
    val clamped = value.coerceIn(-160.0, 0.0)
    val rounded = Math.round(clamped * 100.0) / 100.0
    return if (rounded == 0.0) 0.0 else rounded
}

private fun flagsArray(flags: Set<com.tonbiattack.noisemesh.audio.QualityFlag>): JSONArray {
    val array = JSONArray()
    flags.sortedBy { it.ordinal }.forEach { array.put(it.wireName) }
    return array
}

/** Contributes schema common.schema.json#/$defs/thresholds. */
data class Thresholds(
    val startDbfs: Double,
    val endDbfs: Double,
    val startHoldMs: Int,
    val endHoldMs: Int,
    val mergeGapMs: Int,
    val cooldownMs: Int,
) {
    init {
        require(endDbfs <= startDbfs) { "end_dbfs must be <= start_dbfs" }
        require(startDbfs in -160.0..0.0 && endDbfs in -160.0..0.0) { "threshold dBFS out of range" }
        require(startHoldMs in 0..60_000) { "start_hold_ms out of range" }
        require(endHoldMs in 0..600_000) { "end_hold_ms out of range" }
        require(mergeGapMs in 0..600_000) { "merge_gap_ms out of range" }
        require(cooldownMs in 0..600_000) { "cooldown_ms out of range" }
    }

    fun toEventThresholds(): EventThresholds = EventThresholds(
        startDbfs = startDbfs,
        endDbfs = endDbfs,
        startHoldMs = startHoldMs,
        endHoldMs = endHoldMs,
        mergeGapMs = mergeGapMs,
        cooldownMs = cooldownMs,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("start_dbfs", startDbfs)
        put("end_dbfs", endDbfs)
        put("start_hold_ms", startHoldMs)
        put("end_hold_ms", endHoldMs)
        put("merge_gap_ms", mergeGapMs)
        put("cooldown_ms", cooldownMs)
    }

    companion object {
        /** Server default thresholds from server/noise_mesh/config.py. */
        val DEFAULT = Thresholds(
            startDbfs = -30.0,
            endDbfs = -36.0,
            startHoldMs = 200,
            endHoldMs = 1000,
            mergeGapMs = 500,
            cooldownMs = 2000,
        )

        fun fromJson(json: JSONObject): Thresholds = Thresholds(
            startDbfs = json.getDouble("start_dbfs"),
            endDbfs = json.getDouble("end_dbfs"),
            startHoldMs = json.getInt("start_hold_ms"),
            endHoldMs = json.getInt("end_hold_ms"),
            mergeGapMs = json.getInt("merge_gap_ms"),
            cooldownMs = json.getInt("cooldown_ms"),
        )
    }
}

fun MeasurementSample.toWirePayload(sensorId: String): JSONObject = JSONObject().apply {
    put("sensor_id", sensorId)
    put("session_id", sessionId)
    put("seq", seq)
    put("captured_at", formatUtcMillis(capturedAtMs))
    put("duration_ms", durationMs.coerceIn(1, 60_000))
    put("rms_dbfs", clampDbfs(rmsDbfs))
    put("peak_dbfs", clampDbfs(peakDbfs))
    put("quality_flags", flagsArray(qualityFlags))
}

fun eventToWirePayload(
    sensorId: String,
    sessionId: String,
    seq: Long,
    event: DetectedEvent,
): JSONObject = JSONObject().apply {
    put("sensor_id", sensorId)
    put("id", event.id)
    put("session_id", sessionId)
    put("seq", seq)
    put("started_at", formatUtcMillis(event.startedAtMs))
    put("ended_at", event.endedAtMs?.let { formatUtcMillis(it) } ?: JSONObject.NULL)
    put("peak_dbfs", clampDbfs(event.peakDbfs))
    put("threshold_dbfs", clampDbfs(event.thresholdDbfs))
    put("quality_flags", flagsArray(event.qualityFlags))
}

fun heartbeatToWirePayload(
    sensorId: String,
    sessionId: String,
    seq: Long,
    capturedAtMs: Long,
    batteryPct: Int?,
    charging: Boolean?,
    samplingState: String,
    queueSize: Int,
    appVersion: String,
): JSONObject = JSONObject().apply {
    put("sensor_id", sensorId)
    put("session_id", sessionId)
    put("seq", seq)
    put("captured_at", formatUtcMillis(capturedAtMs))
    put("battery_pct", batteryPct?.coerceIn(0, 100) ?: JSONObject.NULL)
    put("charging", charging ?: JSONObject.NULL)
    put(
        "sampling_state",
        when (samplingState) {
            "running", "stopped", "error" -> samplingState
            else -> "stopped"
        },
    )
    put("queue_size", queueSize.coerceIn(0, 1_000_000))
    put("app_version", appVersion.ifBlank { "unknown" }.take(32))
}

data class PairRequest(
    val code: String,
    val room: String,
    val displayName: String?,
    val appVersion: String,
    val deviceModel: String?,
    val audioConfig: AudioConfig,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version", 1)
        put("code", code)
        put("room", room)
        displayName?.takeIf { it.isNotBlank() }?.let { put("display_name", it.take(64)) }
        deviceModel?.takeIf { it.isNotBlank() }?.let { put("device_model", it.take(64)) }
        put("app_version", appVersion.ifBlank { "unknown" }.take(32))
        put("audio_config", JSONObject(audioConfig.toJsonMap()))
    }
}

data class PairResult(
    val sensorId: String,
    val token: String,
    val thresholds: Thresholds,
)

private val SENSOR_ID_RE = Regex("^[a-z0-9][a-z0-9-]{7,63}$")

fun parsePairResponse(body: String): PairResult {
    val json = JSONObject(body)
    if (json.optInt("version", -1) != 1) throw IllegalArgumentException("unexpected response version")
    val sensorId = json.getString("sensor_id")
    if (!SENSOR_ID_RE.matches(sensorId)) throw IllegalArgumentException("invalid sensor id")
    val token = json.getString("token")
    if (token.length !in 32..256) throw IllegalArgumentException("invalid token")
    val thresholds = Thresholds.fromJson(json.getJSONObject("thresholds"))
    return PairResult(sensorId = sensorId, token = token, thresholds = thresholds)
}

enum class EntryKind(val code: String, val jsonField: String) {
    MEASUREMENT("m", "measurements"),
    EVENT("e", "events"),
    HEARTBEAT("h", "heartbeats"),
}

/**
 * One queued payload. The idempotency key is (sensor_id, kind, session_id, seq) matching the
 * server's unique constraints; event identity additionally carries the client-generated UUID in
 * the payload.
 */
data class QueuedEntry(
    val kind: EntryKind,
    val sensorId: String,
    val sessionId: String,
    val seq: Long,
    val capturedAtMs: Long,
    val payloadJson: String,
) {
    val key: String get() = queueKey(sensorId, kind, sessionId, seq)

    fun toLineJson(): JSONObject = JSONObject().apply {
        put("kind", kind.code)
        put("sensor_id", sensorId)
        put("session_id", sessionId)
        put("seq", seq)
        put("captured_at_ms", capturedAtMs)
        put("payload", JSONObject(payloadJson))
    }

    companion object {
        fun queueKey(sensorId: String, kind: EntryKind, sessionId: String, seq: Long): String =
            "$sensorId|${kind.code}|$sessionId|$seq"

        fun fromJsonObject(json: JSONObject): QueuedEntry? {
            return try {
                val kind = EntryKind.values().firstOrNull { it.code == json.getString("kind") }
                    ?: return null
                val payload = json.getJSONObject("payload")
                val sensorId = json.optString("sensor_id").ifBlank { payload.optString("sensor_id") }
                if (sensorId.isBlank()) return null
                QueuedEntry(
                    kind = kind,
                    sensorId = sensorId,
                    sessionId = json.getString("session_id"),
                    seq = json.getLong("seq"),
                    capturedAtMs = json.getLong("captured_at_ms"),
                    payloadJson = payload.toString(),
                )
            } catch (_: Exception) {
                null
            }
        }

        fun fromLineJson(line: String): QueuedEntry? {
            return try {
                fromJsonObject(JSONObject(line))
            } catch (_: Exception) {
                null
            }
        }
    }
}

data class IngestResult(
    /** Keys as "kind|session_id|seq"; the coordinator prefixes the authenticated sensor id. */
    val acceptedKeys: Set<String>,
    val thresholds: Thresholds,
)

fun parseIngestResponse(body: String): IngestResult {
    val json = JSONObject(body)
    if (json.optInt("version", -1) != 1) throw IllegalArgumentException("unexpected response version")
    val accepted = json.getJSONObject("accepted")
    val keys = mutableSetOf<String>()

    fun readAccepted(arrayName: String, kind: EntryKind) {
        val array = accepted.optJSONArray(arrayName) ?: throw IllegalArgumentException("missing $arrayName")
        for (i in 0 until array.length()) {
            val item = array.getJSONObject(i)
            keys += "${kind.code}|${item.getString("session_id")}|${item.getLong("seq")}"
        }
    }
    readAccepted("measurements", EntryKind.MEASUREMENT)
    readAccepted("events", EntryKind.EVENT)
    readAccepted("heartbeats", EntryKind.HEARTBEAT)

    val thresholds = Thresholds.fromJson(json.getJSONObject("thresholds"))
    return IngestResult(acceptedKeys = keys, thresholds = thresholds)
}

fun buildIngestBody(sensorId: String, sentAtMs: Long, entries: List<QueuedEntry>): JSONObject {
    val envelope = JSONObject().apply {
        put("version", 1)
        put("sensor_id", sensorId)
        put("sent_at", formatUtcMillis(sentAtMs))
    }
    val groups = EntryKind.values().associateWith { JSONArray() }.toMutableMap()
    for (entry in entries) {
        require(entry.sensorId == sensorId) { "entry sensor_id does not match batch sensor_id" }
        val payload = JSONObject(entry.payloadJson)
        require(payload.optString("sensor_id") == sensorId) { "payload sensor_id does not match batch sensor_id" }
        groups.getValue(entry.kind).put(payload)
    }
    for (kind in EntryKind.values()) {
        val array = groups.getValue(kind)
        if (array.length() > 0) envelope.put(kind.jsonField, array)
    }
    return envelope
}

private val PAIR_CODE_COMPACT = Regex("^[A-Z0-9]{8}$")

fun normalizePairingCode(raw: String): String {
    val compact = raw.trim().uppercase().replace("-", "").replace(" ", "")
    if (!PAIR_CODE_COMPACT.matches(compact)) {
        throw IllegalArgumentException("登録コードは「XXXX-XXXX」の形式で入力してください。")
    }
    return compact.substring(0, 4) + "-" + compact.substring(4)
}
