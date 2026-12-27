package com.tonbiattack.noisemesh.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.max

/**
 * A single opened 16-bit mono PCM capture source. Only PCM samples are read into memory;
 * nothing is written to disk or the network.
 */
interface PcmSource {
    val config: AudioConfig
    val bufferSizeSamples: Int

    /** Opens and starts recording. Throws [MicUnavailableException] when the mic is busy or refuses. */
    fun open()

    /** Reads up to [count] samples, appending them at [buffer]&#91;[offset] onward. Returns the number read (> 0), or a negative AudioRecord error. */
    fun read(buffer: ShortArray, offset: Int, count: Int): Int

    fun close()
}

class MicUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

class AndroidPcmSource(
    private val sampleRateHz: Int = 16000,
) : PcmSource {

    private var record: AudioRecord? = null
    private var openedConfig: AudioConfig? = null
    private var bufferBytes: Int = 0

    override val config: AudioConfig
        get() = openedConfig ?: defaultConfig()

    override val bufferSizeSamples: Int
        get() = bufferBytes / 2

    private fun defaultConfig() = AudioConfig("UNPROCESSED", sampleRateHz, inputProcessing = "unprocessed")

    @SuppressLint("MissingPermission")
    override fun open() {
        if (record != null) return
        var lastError: Exception? = null
        for (candidate in AudioCandidates.ordered()) {
            try {
                val minBuffer = AudioRecord.getMinBufferSize(
                    sampleRateHz,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                if (minBuffer <= 0) {
                    lastError = MicUnavailableException("getMinBufferSize failed: $minBuffer")
                    continue
                }
                val bytes = max(minBuffer * 2, sampleRateHz * 2 / 5 * 2)
                val created = AudioRecord(
                    candidate.sourceId,
                    sampleRateHz,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bytes,
                )
                if (created.state != AudioRecord.STATE_INITIALIZED) {
                    created.release()
                    lastError = MicUnavailableException("AudioRecord not initialized for ${candidate.sourceName}")
                    continue
                }
                created.startRecording()
                if (created.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    created.release()
                    lastError = MicUnavailableException("AudioRecord did not enter RECORDING for ${candidate.sourceName}")
                    continue
                }
                record = created
                bufferBytes = bytes
                openedConfig = AudioConfig(
                    sourceName = candidate.sourceName,
                    sampleRateHz = sampleRateHz,
                    inputProcessing = candidate.inputProcessing,
                )
                return
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw MicUnavailableException(
            "マイクを開けませんでした。他のアプリがマイクを使用中の可能性があります。",
            lastError,
        )
    }

    override fun read(buffer: ShortArray, offset: Int, count: Int): Int {
        val current = record ?: return AudioRecord.ERROR_INVALID_OPERATION
        val toRead = minOf(count, buffer.size - offset)
        if (toRead <= 0) return 0
        return try {
            current.read(buffer, offset, toRead)
        } catch (e: Exception) {
            AudioRecord.ERROR
        }
    }

    override fun close() {
        val current = record
        record = null
        if (current != null) {
            try {
                if (current.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    current.stop()
                }
            } catch (_: Exception) {
            } finally {
                current.release()
            }
        }
    }
}
