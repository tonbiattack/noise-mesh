package com.tonbiattack.noisemesh.audio

/** Audio source configuration recorded with measurements as the contract's audio_config. */
data class AudioConfig(
    val sourceName: String,
    val sampleRateHz: Int = 16000,
    val channelCount: Int = 1,
    val encoding: String = "pcm_16bit",
    val inputProcessing: String,
) {
    fun toJsonMap(): Map<String, Any> = mapOf(
        "source" to sourceName,
        "sample_rate_hz" to sampleRateHz,
        "channel_count" to channelCount,
        "encoding" to encoding,
        "input_processing" to inputProcessing,
    )
}

/** Candidate audio sources in preference order. */
data class AudioCandidate(val sourceName: String, val sourceId: Int, val inputProcessing: String)

object AudioCandidates {
    /** MediaRecorder.AudioSource constants; kept numeric so this file has no Android dependency. */
    const val SOURCE_MIC = 1
    const val SOURCE_VOICE_RECOGNITION = 6
    const val SOURCE_UNPROCESSED = 9

    fun ordered(): List<AudioCandidate> = listOf(
        AudioCandidate("UNPROCESSED", SOURCE_UNPROCESSED, "unprocessed"),
        AudioCandidate("VOICE_RECOGNITION", SOURCE_VOICE_RECOGNITION, "possibly_processed"),
        AudioCandidate("MIC", SOURCE_MIC, "possibly_processed"),
    )
}
