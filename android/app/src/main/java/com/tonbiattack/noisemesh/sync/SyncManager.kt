package com.tonbiattack.noisemesh.sync

import android.content.Context
import android.os.BatteryManager
import com.tonbiattack.noisemesh.BuildConfig
import com.tonbiattack.noisemesh.audio.AudioConfig
import com.tonbiattack.noisemesh.audio.AudioCandidates
import com.tonbiattack.noisemesh.event.DetectedEvent
import com.tonbiattack.noisemesh.measurement.MeasurementSample
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Process-wide sync coordinator. It owns the persistent queue, the Keystore-protected token and
 * the pairing/upload loop. Nothing here runs unless the user explicitly started measurement or
 * pressed the registration button; the HTTP loop is only active while the foreground measurement
 * service is running.
 */
object SyncManager {
    const val BATCH_INTERVAL_MS: Long = 30_000
    const val HEARTBEAT_INTERVAL_MS: Long = 60_000
    const val MAX_BATCH_ITEMS: Int = 300
    const val MAX_BODY_BYTES: Int = 1024 * 1024
    const val QUEUE_FILE_NAME: String = "sync-queue.jsonl"
    const val POLL_INTERVAL_MS: Long = 1_000
    const val MAX_ROUNDS_PER_FLUSH: Int = 50
    const val OFFLINE_AFTER_FAILURES: Int = 5

    private val _state = MutableStateFlow(SyncUiState())
    val state: StateFlow<SyncUiState> = _state.asStateFlow()

    private val _command = MutableStateFlow<SyncCommand?>(null)
    val command: StateFlow<SyncCommand?> = _command.asStateFlow()

    @Volatile
    private var initialized = false
    private var appContext: Context? = null
    private lateinit var configStore: SyncConfigStore
    private lateinit var secretStore: SecretStore
    private lateinit var queue: SyncQueue
    private var transport: SyncTransport = HttpTransport
    private var clock: () -> Long = { System.currentTimeMillis() }
    private var platform: () -> PlatformStatus = { PlatformStatus(null, null, "stopped") }
    private var random: kotlin.random.Random = kotlin.random.Random.Default

    @Volatile
    private var started = false
    private val workerActive = AtomicBoolean(false)

    @Volatile
    private var workerThread: Thread? = null

    private var heartbeatSessionId: String = ""
    private var heartbeatSeq: Long = 0
    private var consecutiveFailures: Int = 0

    /** Must be called once from the Application before any other member is used. */
    fun initialize(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            appContext = app
            configStore = AndroidSyncConfigStore(app)
            secretStore = KeystoreSecretStore(app)
            queue = SyncQueue(File(app.filesDir, QUEUE_FILE_NAME))
            transport = HttpTransport
            platform = { readPlatformStatus(app) }
            applyLoadedState()
            initialized = true
        }
    }

    /** Test seam: swaps dependencies without Android and resets singleton state. */
    fun resetForTest(
        configStore: SyncConfigStore,
        secretStore: SecretStore,
        queueFile: File,
        transport: SyncTransport,
        clock: () -> Long = { System.currentTimeMillis() },
        platform: () -> PlatformStatus = { PlatformStatus(null, null, "stopped") },
        random: kotlin.random.Random = kotlin.random.Random.Default,
    ) {
        this.configStore = configStore
        this.secretStore = secretStore
        this.clock = clock
        this.queue = SyncQueue(queueFile, clock = clock)
        this.transport = transport
        this.clock = clock
        this.platform = platform
        this.random = random
        this.heartbeatSessionId = UUID.randomUUID().toString()
        this.heartbeatSeq = 0
        this.consecutiveFailures = 0
        this.started = false
        this.workerThread = null
        this.workerActive.set(false)
        this._command.value = null
        applyLoadedState()
        this.initialized = true
    }

    private fun applyLoadedState() {
        val config = configStore.load()
        val hasToken = secretStore.loadToken() != null && config.sensorId.isNotBlank()
        _state.value = SyncUiState(
            baseUrl = config.baseUrl,
            room = config.room,
            displayName = config.displayName,
            sensorId = config.sensorId.takeIf { it.isNotBlank() },
            paired = hasToken,
            queueSize = queue.size(),
            droppedCount = queue.dropped(),
            lastDroppedAtMs = queue.lastDroppedAt(),
            thresholds = if (hasToken) config.thresholds else null,
        )
        if (hasToken) {
            SensorThresholdsHolder.update(config.thresholds.toEventThresholds())
        } else {
            SensorThresholdsHolder.reset()
        }
    }

    // --- configuration / registration ---------------------------------------

    fun updateSettings(baseUrl: String, room: String, displayName: String) {
        if (!initialized) return
        val normalizedUrl = TransportGuard.normalizeBaseUrl(baseUrl)
        val config = currentConfig().copy(
            baseUrl = normalizedUrl,
            room = room.trim().take(64),
            displayName = displayName.trim().take(64),
        )
        configStore.save(config)
        _state.update { it.copy(baseUrl = config.baseUrl, room = config.room, displayName = config.displayName) }
    }

    fun register(code: String, baseUrl: String, room: String, displayName: String, audioConfig: AudioConfig) {
        if (!initialized) return
        if (!TransportGuard.isAllowedBaseUrl(baseUrl)) {
            _state.update {
                it.copy(pairingMessage = "サーバー URL は https:// で始まる必要があります（http:// は localhost デバッグ時のみ）。")
            }
            return
        }
        val normalizedCode = try {
            normalizePairingCode(code)
        } catch (e: IllegalArgumentException) {
            _state.update { it.copy(pairingMessage = e.message) }
            return
        }
        val normalizedRoom = room.trim().take(64)
        if (normalizedRoom.isEmpty()) {
            _state.update { it.copy(pairingMessage = "部屋名を入力してください。") }
            return
        }
        val normalizedUrl = TransportGuard.normalizeBaseUrl(baseUrl)
        _state.update { it.copy(pairingInProgress = true, pairingMessage = null) }
        // Pairing must not block the caller (Compose click handler); run on a short-lived thread.
        thread(name = "noise-mesh-pair", isDaemon = true) {
            try {
                val request = PairRequest(
                    code = normalizedCode,
                    room = normalizedRoom,
                    displayName = displayName.trim().take(64).ifBlank { null },
                    appVersion = BuildConfig.VERSION_NAME,
                    deviceModel = androidDeviceModel(),
                    audioConfig = audioConfig,
                )
                when (val outcome = transport.postPair(normalizedUrl, request)) {
                    is PairOutcome.Paired -> onPaired(normalizedUrl, normalizedRoom, displayName, outcome.result)
                    is PairOutcome.Rejected -> _state.update {
                        it.copy(pairingInProgress = false, pairingMessage = outcome.message.ifBlank { "登録に失敗しました。" })
                    }
                    is PairOutcome.Retryable -> _state.update {
                        it.copy(
                            pairingInProgress = false,
                            pairingMessage = "登録に失敗しました（通信エラー: ${outcome.reason}）。サーバー URL と接続を確認して再試行してください。",
                        )
                    }
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(pairingInProgress = false, pairingMessage = "登録に失敗しました: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun onPaired(baseUrl: String, room: String, displayName: String, result: PairResult) {
        val previousSensor = currentConfig().sensorId
        // A newly issued token belongs to a new sensor identity; entries queued under another
        // identity must not be sent with it (the server rejects mismatched sensor_id).
        if (previousSensor.isNotBlank() && previousSensor != result.sensorId) {
            queue.clear()
        }
        secretStore.saveToken(result.token)
        val config = SyncConfig(
            baseUrl = baseUrl,
            room = room,
            displayName = displayName.trim().take(64),
            sensorId = result.sensorId,
            thresholds = result.thresholds,
        )
        configStore.save(config)
        consecutiveFailures = 0
        _state.update {
            it.copy(
                baseUrl = config.baseUrl,
                room = config.room,
                displayName = config.displayName,
                sensorId = result.sensorId,
                paired = true,
                pairingInProgress = false,
                pairingMessage = "登録しました（${result.sensorId}）。",
                thresholds = result.thresholds,
                queueSize = queue.size(),
                droppedCount = queue.dropped(),
                lastDroppedAtMs = queue.lastDroppedAt(),
                lastError = null,
                offline = false,
            )
        }
        SensorThresholdsHolder.update(result.thresholds.toEventThresholds())
        if (started) startWorker()
    }

    /** Revokes locally held credentials; the server-side revocation is done by the administrator. */
    fun forgetSensor() {
        if (!initialized) return
        secretStore.clearToken()
        val config = currentConfig().copy(sensorId = "")
        configStore.save(config)
        queue.clear()
        SensorThresholdsHolder.reset()
        _state.update {
            it.copy(
                sensorId = null,
                paired = false,
                pairingMessage = null,
                thresholds = null,
                queueSize = 0,
                lastError = null,
                offline = false,
            )
        }
    }

    // --- measurement hooks --------------------------------------------------

    /** Service calls this after a sample has been turned into its wire payload. */
    fun enqueueMeasurement(sample: MeasurementSample) {
        if (!initialized) return
        val sensorId = currentSensorId() ?: return
        if (!isPaired()) return
        enqueue(EntryKind.MEASUREMENT, sensorId, sample.toWirePayload(sensorId))
    }

    fun enqueueEvent(sessionId: String, seq: Long, event: DetectedEvent) {
        if (!initialized) return
        val sensorId = currentSensorId() ?: return
        if (!isPaired()) return
        enqueue(EntryKind.EVENT, sensorId, eventToWirePayload(sensorId, sessionId, seq, event))
    }

    private fun enqueue(kind: EntryKind, sensorId: String, payload: JSONObject) {
        val sessionId = payload.optString("session_id").ifBlank { return }
        val seq = payload.optLong("seq", -1L)
        if (seq < 0) return
        val capturedAt = parseWireTimestampToMs(
            payload.optString(if (kind == EntryKind.EVENT) "started_at" else "captured_at"),
        ) ?: clock()
        val entry = QueuedEntry(
            kind = kind,
            sensorId = sensorId,
            sessionId = sessionId,
            seq = seq,
            capturedAtMs = capturedAt,
            payloadJson = payload.toString(),
        )
        if (queue.append(entry)) {
            _state.update {
                it.copy(
                    queueSize = queue.size(),
                    droppedCount = queue.dropped(),
                    lastDroppedAtMs = queue.lastDroppedAt(),
                )
            }
        }
    }

    // --- service lifecycle ---------------------------------------------------

    /** Called by MeasurementService when the foreground service starts. */
    fun onServiceStarted() {
        if (!initialized) return
        started = true
        consecutiveFailures = 0
        _state.update { it.copy(offline = false, lastError = null) }
        startHeartbeatSessionIfNeeded()
        _command.value = SyncCommand.StartWorker
        startWorker()
    }

    /** Called by MeasurementService when the foreground service stops. */
    fun onServiceStopped() {
        if (!initialized) return
        started = false
        _command.value = SyncCommand.StopWorker
        // Record a final "stopped" heartbeat and let the worker make one best-effort flush before
        // it exits; the queue stays on disk if the network is still unavailable.
        enqueueHeartbeat("stopped")
        stopWorker()
    }

    private fun startHeartbeatSessionIfNeeded() {
        if (heartbeatSessionId.isBlank()) {
            heartbeatSessionId = UUID.randomUUID().toString()
            heartbeatSeq = 0
        }
    }

    /** Enqueues a heartbeat carrying battery/charging/sampling_state/queue_size/app_version. */
    fun enqueueHeartbeat(samplingState: String) {
        if (!initialized) return
        val sensorId = currentSensorId() ?: return
        if (!isPaired()) return
        startHeartbeatSessionIfNeeded()
        val status = platform()
        val seq = heartbeatSeq++
        val payload = heartbeatToWirePayload(
            sensorId = sensorId,
            sessionId = heartbeatSessionId,
            seq = seq,
            capturedAtMs = clock(),
            batteryPct = status.batteryPct,
            charging = status.charging,
            samplingState = samplingState,
            queueSize = queue.size(),
            appVersion = BuildConfig.VERSION_NAME,
        )
        enqueue(EntryKind.HEARTBEAT, sensorId, payload)
    }

    // --- worker: batching, retry with jitter, ack ----------------------------------

    private fun startWorker() {
        if (!started) return
        if (workerActive.compareAndSet(false, true)) {
            workerThread = thread(name = "noise-mesh-sync", isDaemon = true) { runWorker() }
        }
    }

    private fun stopWorker() {
        workerThread?.interrupt()
    }

    /** Test seam: runs one flush/upload cycle synchronously; returns the number of entries acked. */
    fun flushOnce(): Int {
        if (!initialized) return 0
        val token = secretStore.loadToken() ?: return 0
        val sensorId = currentSensorId() ?: return 0
        return flushCycle(token, sensorId)
    }

    private fun runWorker() {
        try {
            var lastBatchAt = 0L
            var lastHeartbeatAt = 0L
            while (true) {
                if (!started) {
                    // Final best-effort flush while the service is stopping; the queue stays on
                    // disk if this fails, so the next start resends the same entries.
                    val token = secretStore.loadToken()
                    val sensorId = currentSensorId()
                    if (token != null && sensorId != null) flushCycle(token, sensorId)
                    break
                }
                val now = clock()
                queue.prune(now)
                _state.update {
                    it.copy(
                        queueSize = queue.size(),
                        droppedCount = queue.dropped(),
                        lastDroppedAtMs = queue.lastDroppedAt(),
                    )
                }
                val token = secretStore.loadToken()
                val sensorId = currentSensorId()
                if (token != null && sensorId != null) {
                    if (now - lastHeartbeatAt >= HEARTBEAT_INTERVAL_MS) {
                        lastHeartbeatAt = now
                        enqueueHeartbeat(samplingStateForService())
                    }
                    // Send measurements as soon as they exist (first batch immediately), then batch
                    // every BATCH_INTERVAL_MS so normal traffic is ~1 request/30 s.
                    val hasEntries = queue.snapshot().any { it.sensorId == sensorId }
                    if (hasEntries && (lastBatchAt == 0L || now - lastBatchAt >= BATCH_INTERVAL_MS)) {
                        lastBatchAt = now
                        val sent = flushCycle(token, sensorId)
                        if (sent > 0) lastBatchAt = clock()
                    }
                }
                // Short-sleep poll loop with exponential backoff when uploads keep failing.
                val delay = if (consecutiveFailures > 0) {
                    minOf(RetryPolicy.delayForAttempt(consecutiveFailures - 1, random), 5_000L)
                } else {
                    POLL_INTERVAL_MS
                }
                try {
                    Thread.sleep(maxOf(delay, 1L))
                } catch (_: InterruptedException) {
                    // Re-check started at the top of the loop.
                }
            }
        } finally {
            workerActive.set(false)
            workerThread = null
            // Service may have been restarted before this thread exited; start a fresh worker.
            if (started) startWorker()
        }
    }

    private fun samplingStateForService(): String {
        val phase = com.tonbiattack.noisemesh.measurement.SensorStateStore.state.value.phase
        return when (phase) {
            com.tonbiattack.noisemesh.measurement.SensorPhase.RUNNING,
            com.tonbiattack.noisemesh.measurement.SensorPhase.STARTING -> "running"
            com.tonbiattack.noisemesh.measurement.SensorPhase.MIC_UNAVAILABLE,
            com.tonbiattack.noisemesh.measurement.SensorPhase.READ_ERROR,
            com.tonbiattack.noisemesh.measurement.SensorPhase.PERMISSION_REQUIRED -> "error"
            else -> "stopped"
        }
    }

    /**
     * Sends queued entries in batches until the queue for [sensorId] is empty, a permanent error
     * occurs, or [MAX_ROUNDS_PER_FLUSH] rounds have been sent. Returns the number of accepted
     * entries. Authentication failures clear the token so the loop stops sending until re-paired.
     */
    private fun flushCycle(token: String, sensorId: String): Int {
        var total = 0
        var rounds = 0
        while (rounds < MAX_ROUNDS_PER_FLUSH) {
            val pending = queue.snapshot().filter { it.sensorId == sensorId }
            if (pending.isEmpty()) break
            val batch = buildBatch(pending, sensorId, clock())
            if (batch.entries.isEmpty()) break
            rounds += 1
            when (val outcome = transport.postIngest(currentConfig().baseUrl, token, batch.body)) {
                is IngestOutcome.Accepted -> {
                    // The server always echoes accepted ids; an empty ack for a non-empty batch is
                    // a protocol violation, so treat it as retryable instead of losing data.
                    val prefixed = outcome.acceptedKeys.map { "$sensorId|$it" }.toSet()
                    val removed = if (prefixed.isEmpty()) 0 else queue.acknowledge(prefixed)
                    if (removed == 0) {
                        consecutiveFailures += 1
                        markFailure("サーバーの応答に受理済み ID がありませんでした")
                        return total
                    }
                    total += removed
                    consecutiveFailures = 0
                    _state.update {
                        it.copy(
                            paired = true,
                            queueSize = queue.size(),
                            droppedCount = queue.dropped(),
                            lastDroppedAtMs = queue.lastDroppedAt(),
                            lastSuccessAtMs = clock(),
                            lastError = null,
                            offline = false,
                            thresholds = outcome.thresholds,
                        )
                    }
                    SensorThresholdsHolder.update(outcome.thresholds.toEventThresholds())
                    val config = currentConfig()
                    if (config.thresholds != outcome.thresholds) {
                        configStore.save(config.copy(thresholds = outcome.thresholds))
                    }
                }
                is IngestOutcome.Rejected -> {
                    if (outcome.statusCode == 401 || outcome.statusCode == 403) {
                        val revoked = outcome.statusCode == 403
                        secretStore.clearToken()
                        consecutiveFailures += 1
                        _state.update {
                            it.copy(
                                paired = false,
                                offline = true,
                                lastError = if (revoked) {
                                    "sensor token が失効しました。管理画面で再登録コードを発行し、再登録してください。"
                                } else {
                                    "sensor token が無効です。管理画面でセンサーが失効した可能性があります。再登録が必要です。"
                                },
                            )
                        }
                        return total
                    }
                    if (outcome.statusCode == 0) {
                        // Local transport refusal (e.g. URL not allowed); keep data queued.
                        consecutiveFailures += 1
                        markFailure(outcome.message.ifBlank { "サーバーに接続できません" })
                        return total
                    }
                    // Validation errors (400/413/...) are permanent for this batch. Drop only the
                    // offending batch so other queued data is not stuck behind it, and count as lost.
                    val keys = batch.entries.map { it.key }.toSet()
                    val dropped = queue.discard(keys, clock())
                    _state.update {
                        it.copy(
                            queueSize = queue.size(),
                            droppedCount = queue.dropped(),
                            lastDroppedAtMs = queue.lastDroppedAt(),
                            lastError = "サーバーがバッチを拒否しました（HTTP ${outcome.statusCode}${if (outcome.message.isNotBlank()) ": ${outcome.message}" else ""}）。${dropped} 件を破棄しました。",
                        )
                    }
                    return total
                }
                is IngestOutcome.Retryable -> {
                    consecutiveFailures += 1
                    markFailure(outcome.reason)
                    return total
                }
            }
        }
        return total
    }

    private fun buildBatch(pending: List<QueuedEntry>, sensorId: String, sentAtMs: Long): Batch {
        // Keep the request under the server's 300-item and 1 MiB limits: pack entries in capture
        // order, stopping before the first one that would overflow either limit.
        val entries = mutableListOf<QueuedEntry>()
        var baseBytes = 256
        for (entry in pending) {
            if (entries.size >= MAX_BATCH_ITEMS) break
            val estimated = entry.payloadJson.toByteArray(Charsets.UTF_8).size + 64
            if (entries.isNotEmpty() && baseBytes + estimated > MAX_BODY_BYTES - 4096) break
            entries += entry
            baseBytes += estimated
        }
        if (entries.isEmpty()) return Batch(emptyList(), JSONObject())
        return Batch(entries, buildIngestBody(sensorId, sentAtMs, entries))
    }

    private data class Batch(val entries: List<QueuedEntry>, val body: JSONObject)

    private fun markFailure(reason: String) {
        val offline = consecutiveFailures >= OFFLINE_AFTER_FAILURES
        _state.update {
            it.copy(
                offline = offline,
                lastError = if (offline) "オフライン（${consecutiveFailures} 回連続失敗）: $reason" else reason,
                queueSize = queue.size(),
            )
        }
    }

    private fun currentConfig(): SyncConfig = configStore.load()

    private fun currentSensorId(): String? = currentConfig().sensorId.takeIf { it.isNotBlank() }

    private fun isPaired(): Boolean = secretStore.loadToken() != null && currentSensorId() != null

    private fun androidDeviceModel(): String {
        return try {
            listOfNotNull(android.os.Build.MANUFACTURER, android.os.Build.MODEL)
                .joinToString(" ")
                .trim()
                .take(64)
                .ifBlank { "Android" }
        } catch (_: Exception) {
            "Android"
        }
    }

    private fun readPlatformStatus(context: Context): PlatformStatus {
        return try {
            val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val pct = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            val charging = manager?.isCharging
            PlatformStatus(batteryPct = pct, charging = charging, samplingState = "stopped")
        } catch (_: Exception) {
            PlatformStatus(null, null, "stopped")
        }
    }
}

data class PlatformStatus(
    val batteryPct: Int?,
    val charging: Boolean?,
    val samplingState: String,
)

/** Audio config defaults used when the user registers before any measurement started. */
fun defaultAudioConfig(): AudioConfig {
    val preferred = AudioCandidates.ordered().first()
    return AudioConfig(
        sourceName = preferred.sourceName,
        sampleRateHz = 16_000,
        inputProcessing = preferred.inputProcessing,
    )
}

/** Parses either `2026-12-27T09:00:00Z` or with fractional seconds into epoch milliseconds. */
fun parseWireTimestampToMs(text: String): Long? {
    return try {
        Instant.parse(text).toEpochMilli()
    } catch (_: Exception) {
        null
    }
}
