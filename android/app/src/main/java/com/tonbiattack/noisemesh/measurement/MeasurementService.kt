package com.tonbiattack.noisemesh.measurement

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.tonbiattack.noisemesh.MainActivity
import com.tonbiattack.noisemesh.R
import com.tonbiattack.noisemesh.audio.AndroidPcmSource
import com.tonbiattack.noisemesh.event.BurstDetector
import com.tonbiattack.noisemesh.event.DetectedEvent
import com.tonbiattack.noisemesh.event.EventThresholds
import com.tonbiattack.noisemesh.event.toTimedWindows
import com.tonbiattack.noisemesh.sync.SensorThresholdsHolder
import com.tonbiattack.noisemesh.sync.SyncManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Foreground service (microphone type) that runs the measurement engine. It starts only
 * when the user presses start, keeps a persistent notification with a stop action, and never
 * restarts itself after a reboot or process death.
 */
class MeasurementService : Service() {
    private var engine: MeasurementEngine? = null
    private var worker: Thread? = null
    private val stopRequested = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelfSafely()
                return START_NOT_STICKY
            }
        }
        if (engine == null) {
            startForegroundWithNotification()
            startEngine()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startEngine() {
        stopRequested.set(false)
        SensorStateStore.update { it.copy(phase = SensorPhase.STARTING, message = null) }
        val source = AndroidPcmSource(sampleRateHz = SAMPLE_RATE_HZ)
        val detector = BurstDetector(SensorThresholdsHolder.value)
        val eventSeqBySession = mutableMapOf<String, Long>()
        var lastSessionId: String? = null
        fun nextEventSeq(sessionId: String): Long {
            val seq = eventSeqBySession[sessionId] ?: 0L
            eventSeqBySession[sessionId] = seq + 1
            return seq
        }
        val newEngine = MeasurementEngine(
            source = source,
            listener = object : MeasurementEngine.Listener {
                override fun onState(state: SamplingState, message: String?) {
                    if (state == SamplingState.ERROR) {
                        SensorStateStore.update {
                            it.copy(phase = SensorPhase.READ_ERROR, message = message)
                        }
                    }
                }

                override fun onAudioConfig(config: com.tonbiattack.noisemesh.audio.AudioConfig) {
                    SensorStateStore.update { it.copy(audioConfig = config) }
                }

                override fun onSample(sample: MeasurementSample) {
                    val newEvents = mutableListOf<DetectedEvent>()
                    sample.toTimedWindows(SAMPLE_RATE_HZ).forEach { window ->
                        newEvents += detector.onWindow(window)
                    }
                    SensorStateStore.update { state ->
                        val updatedEvents = (newEvents + state.recentEvents).take(RECENT_EVENTS_LIMIT)
                        state.copy(
                            phase = SensorPhase.RUNNING,
                            message = null,
                            sessionId = sample.sessionId,
                            measurementsCaptured = state.measurementsCaptured + 1,
                            latest = LatestLevel(
                                rmsDbfs = sample.rmsDbfs,
                                peakDbfs = sample.peakDbfs,
                                capturedAtMs = sample.capturedAtMs,
                                qualityFlags = sample.qualityFlags,
                                durationMs = sample.durationMs,
                            ),
                            eventCount = state.eventCount + newEvents.size,
                            recentEvents = updatedEvents,
                        )
                    }
                    updateNotification()
                    // Queue the 1-second aggregate and any finalized events for upload. Only the
                    // derived metrics leave the device; PCM is discarded in memory by the engine.
                    SyncManager.enqueueMeasurement(sample)
                    lastSessionId = sample.sessionId
                    newEvents.forEach { event ->
                        SyncManager.enqueueEvent(sample.sessionId, nextEventSeq(sample.sessionId), event)
                    }
                }
            },
            sampleRateHz = SAMPLE_RATE_HZ,
        )
        engine = newEngine
        SyncManager.onServiceStarted()
        worker = thread(name = "noise-mesh-measurement", isDaemon = true) {
            try {
                newEngine.open()
                while (!stopRequested.get() && newEngine.pumpOnce()) {
                    // loop
                }
            } catch (e: SecurityException) {
                SensorStateStore.update {
                    it.copy(phase = SensorPhase.PERMISSION_REQUIRED, message = "マイク権限がありません。設定から許可してください。")
                }
            } catch (e: Exception) {
                val phase = if (SensorStateStore.state.value.phase == SensorPhase.READ_ERROR) {
                    SensorPhase.READ_ERROR
                } else {
                    SensorPhase.MIC_UNAVAILABLE
                }
                SensorStateStore.update {
                    it.copy(phase = phase, message = e.message ?: "マイクを利用できませんでした。")
                }
            } finally {
                val remainingEvents = detector.flush()
                if (remainingEvents.isNotEmpty()) {
                    val sessionId = lastSessionId ?: SensorStateStore.state.value.sessionId
                    if (sessionId != null) {
                        remainingEvents.forEach { event ->
                            SyncManager.enqueueEvent(sessionId, nextEventSeq(sessionId), event)
                        }
                    }
                    SensorStateStore.update { state ->
                        state.copy(
                            eventCount = state.eventCount + remainingEvents.size,
                            recentEvents = (remainingEvents + state.recentEvents).take(RECENT_EVENTS_LIMIT),
                        )
                    }
                }
                newEngine.close()
                if (stopRequested.get()) {
                    SensorStateStore.update { it.copy(phase = SensorPhase.STOPPED, message = null) }
                }
                SyncManager.onServiceStopped()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun stopSelfSafely() {
        if (stopRequested.get()) return
        stopRequested.set(true)
        engine?.requestStop()
    }

    override fun onDestroy() {
        stopSelfSafely()
        worker?.join(1000)
        engine = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.channel_description)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, MeasurementService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, getString(R.string.notification_stop), stop)
            .build()
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    companion object {
        const val CHANNEL_ID = "noise_mesh_measurement"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.tonbiattack.noisemesh.action.START_MEASUREMENT"
        const val ACTION_STOP = "com.tonbiattack.noisemesh.action.STOP_MEASUREMENT"
        const val SAMPLE_RATE_HZ = 16000
        const val RECENT_EVENTS_LIMIT = 20

        /** Explicit user action only. */
        fun start(context: Context) {
            val intent = Intent(context, MeasurementService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, MeasurementService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
