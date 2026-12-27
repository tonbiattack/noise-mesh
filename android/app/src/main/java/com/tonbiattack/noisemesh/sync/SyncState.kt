package com.tonbiattack.noisemesh.sync

import android.content.Context
import org.json.JSONObject

/** Non-secret sensor settings persisted across restarts. The token is kept separately in Keystore. */
data class SyncConfig(
    val baseUrl: String = "",
    val room: String = "",
    val displayName: String = "",
    val sensorId: String = "",
    val thresholds: Thresholds = Thresholds.DEFAULT,
)

interface SyncConfigStore {
    fun load(): SyncConfig
    fun save(config: SyncConfig)
}

class AndroidSyncConfigStore(context: Context) : SyncConfigStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): SyncConfig {
        val thresholds = prefs.getString(KEY_THRESHOLDS, null)?.let { raw ->
            try {
                Thresholds.fromJson(JSONObject(raw))
            } catch (_: Exception) {
                null
            }
        } ?: Thresholds.DEFAULT
        return SyncConfig(
            baseUrl = prefs.getString(KEY_BASE_URL, "") ?: "",
            room = prefs.getString(KEY_ROOM, "") ?: "",
            displayName = prefs.getString(KEY_DISPLAY_NAME, "") ?: "",
            sensorId = prefs.getString(KEY_SENSOR_ID, "") ?: "",
            thresholds = thresholds,
        )
    }

    override fun save(config: SyncConfig) {
        prefs.edit()
            .putString(KEY_BASE_URL, config.baseUrl)
            .putString(KEY_ROOM, config.room)
            .putString(KEY_DISPLAY_NAME, config.displayName)
            .putString(KEY_SENSOR_ID, config.sensorId)
            .putString(KEY_THRESHOLDS, config.thresholds.toJson().toString())
            .commit()
    }

    companion object {
        private const val PREFS_NAME = "noise_mesh_sync"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_ROOM = "room"
        private const val KEY_DISPLAY_NAME = "display_name"
        private const val KEY_SENSOR_ID = "sensor_id"
        private const val KEY_THRESHOLDS = "thresholds"
    }
}

/** Worker lifecycle command emitted by the coordinator for observers/tests. */
enum class SyncCommand {
    StartWorker,
    StopWorker,
}

/** Snapshot of sync state exposed to the Compose UI. */
data class SyncUiState(
    val baseUrl: String = "",
    val room: String = "",
    val displayName: String = "",
    val sensorId: String? = null,
    val paired: Boolean = false,
    val pairingInProgress: Boolean = false,
    val pairingMessage: String? = null,
    val queueSize: Int = 0,
    val droppedCount: Long = 0,
    val lastDroppedAtMs: Long? = null,
    val lastSuccessAtMs: Long? = null,
    val lastError: String? = null,
    val offline: Boolean = false,
    val thresholds: Thresholds? = null,
)
