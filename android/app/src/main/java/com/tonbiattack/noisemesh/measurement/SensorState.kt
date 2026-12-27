package com.tonbiattack.noisemesh.measurement

import com.tonbiattack.noisemesh.audio.AudioConfig
import com.tonbiattack.noisemesh.audio.QualityFlag
import com.tonbiattack.noisemesh.event.DetectedEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** User-visible phase of the sensor. */
enum class SensorPhase {
    IDLE,
    PERMISSION_REQUIRED,
    STARTING,
    RUNNING,
    STOPPED,
    MIC_UNAVAILABLE,
    READ_ERROR,
}

data class LatestLevel(
    val rmsDbfs: Double,
    val peakDbfs: Double,
    val capturedAtMs: Long,
    val qualityFlags: Set<QualityFlag>,
    val durationMs: Int,
)

data class SensorUiState(
    val phase: SensorPhase = SensorPhase.IDLE,
    val message: String? = null,
    val sessionId: String? = null,
    val latest: LatestLevel? = null,
    val audioConfig: AudioConfig? = null,
    val measurementsCaptured: Long = 0,
    val eventCount: Long = 0,
    val recentEvents: List<DetectedEvent> = emptyList(),
)

/**
 * Process-wide observable sensor state written by the foreground service and read by the UI.
 * Holds only the latest summary in memory; measurements are never stored here.
 */
object SensorStateStore {
    private val _state = MutableStateFlow(SensorUiState())
    val state: StateFlow<SensorUiState> = _state.asStateFlow()

    fun update(transform: (SensorUiState) -> SensorUiState) {
        _state.update(transform)
    }

    fun reset() {
        _state.value = SensorUiState()
    }
}
