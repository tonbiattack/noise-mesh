package com.tonbiattack.noisemesh.sync

import com.tonbiattack.noisemesh.event.EventThresholds

/**
 * Per-sensor burst detection thresholds shared between the sync coordinator (which receives
 * them from the server on pairing and on every ingest response) and the measurement service
 * (which builds its detector from them). Process-wide and read from the measurement thread.
 */
object SensorThresholdsHolder {
    @Volatile
    var value: EventThresholds = EventThresholds()
        private set

    fun update(thresholds: EventThresholds) {
        value = thresholds
    }

    fun reset() {
        value = EventThresholds()
    }
}
