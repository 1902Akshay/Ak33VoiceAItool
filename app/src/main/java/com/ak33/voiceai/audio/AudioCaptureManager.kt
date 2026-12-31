package com.ak33.voiceai.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class AudioCaptureManager {

    companion object {
        const val SAMPLE_RATE = 16000
        const val WINDOW_SAMPLES = 512
    }

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var captureJob: Job? = null
    private val isPaused = AtomicBoolean(false)

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope, onFrame: (FloatArray) -> Unit) {
        stop()

        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(WINDOW_SAMPLES * 4)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBufBytes * 2
        )

        if (AcousticEchoCanceler.isAvailable()) {
            echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
        }
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
        }

        audioRecord = recorder
        isPaused.set(false)
        recorder.startRecording()

        captureJob = scope.launch(Dispatchers.IO) {
            val shortBuf = ShortArray(WINDOW_SAMPLES)
            while (isActive) {
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                if (read > 0 && !isPaused.get()) {
                    val floatFrame = FloatArray(read) { i -> shortBuf[i] / 32768.0f }
                    onFrame(floatFrame)
                }
            }
        }
    }

    fun setPaused(paused: Boolean) {
        isPaused.set(paused)
    }

    @SuppressLint("MissingPermission")
    fun recordClipSeconds(seconds: Float): FloatArray {
        val totalSamples = (SAMPLE_RATE * seconds).toInt()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )

        val out = FloatArray(totalSamples)
        val chunk = ShortArray(1024)
        var offset = 0

        try {
            recorder.startRecording()
            while (offset < totalSamples) {
                val toRead = minOf(chunk.size, totalSamples - offset)
                val read = recorder.read(chunk, 0, toRead)
                if (read <= 0) break
                for (i in 0 until read) {
                    out[offset + i] = chunk[i] / 32768.0f
                }
                offset += read
            }
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }

        return if (offset == totalSamples) out else out.copyOf(offset)
    }

    fun stop() {
        captureJob?.cancel()
        captureJob = null
        runCatching { echoCanceler?.release() }
        runCatching { noiseSuppressor?.release() }
        echoCanceler = null
        noiseSuppressor = null
        audioRecord?.let { rec ->
            runCatching { rec.stop() }
            rec.release()
        }
        audioRecord = null
    }
}
