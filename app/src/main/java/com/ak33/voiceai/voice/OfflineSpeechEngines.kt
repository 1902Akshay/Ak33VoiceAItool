package com.ak33.voiceai.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.ak33.voiceai.audio.AudioCaptureManager
import com.ak33.voiceai.model.ModelPaths
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.util.concurrent.atomic.AtomicBoolean

class OfflineSpeechEngines(private val paths: ModelPaths) {

    private var vad: Vad? = null
    private var recognizer: OfflineRecognizer? = null
    private var tts: OfflineTts? = null

    @Volatile
    private var activeTrack: AudioTrack? = null
    private val stopSpeakingFlag = AtomicBoolean(false)

    @Synchronized
    fun initAll(languageCode: String = "en") {
        release()

        val vadFile = requireNotNull(paths.findVadModel()) { "Silero VAD model missing" }
        vad = Vad(
            assetManager = null,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = vadFile.absolutePath,
                    threshold = 0.50f,
                    minSilenceDuration = 0.65f,
                    minSpeechDuration = 0.25f,
                    windowSize = AudioCaptureManager.WINDOW_SAMPLES
                ),
                sampleRate = AudioCaptureManager.SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu"
            )
        )

        val encoder = requireNotNull(paths.findWhisperEncoder()) { "Whisper encoder missing" }
        val decoder = requireNotNull(paths.findWhisperDecoder()) { "Whisper decoder missing" }
        val asrTokens = requireNotNull(paths.findAsrTokens()) { "Whisper tokens.txt missing" }

        recognizer = OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(
                    sampleRate = AudioCaptureManager.SAMPLE_RATE,
                    featureDim = 80
                ),
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = encoder.absolutePath,
                        decoder = decoder.absolutePath,
                        language = languageCode,
                        task = "transcribe"
                    ),
                    tokens = asrTokens.absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    debug = false
                )
            )
        )

        val ttsModel = requireNotNull(paths.findTtsModel()) { "TTS model.onnx missing" }
        val ttsTokens = requireNotNull(paths.findTtsTokens()) { "TTS tokens.txt missing" }
        val dataDirPath = paths.findTtsDataDir()?.absolutePath ?: ""
        val voicesBin = paths.findTtsVoicesBin()

        val ttsModelConfig = if (voicesBin != null) {
            OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = ttsModel.absolutePath,
                    voices = voicesBin.absolutePath,
                    tokens = ttsTokens.absolutePath,
                    dataDir = dataDirPath
                ),
                numThreads = 2,
                provider = "cpu"
            )
        } else {
            OfflineTtsModelConfig(
                vits = OfflineTtsVitsModelConfig(
                    model = ttsModel.absolutePath,
                    tokens = ttsTokens.absolutePath,
                    dataDir = dataDirPath
                ),
                numThreads = 2,
                provider = "cpu"
            )
        }

        tts = OfflineTts(assetManager = null, config = OfflineTtsConfig(model = ttsModelConfig))
    }

    @Synchronized
    fun feedVad(frame: FloatArray): List<FloatArray> {
        val currentVad = vad ?: return emptyList()
        currentVad.acceptWaveform(frame)
        val completed = mutableListOf<FloatArray>()
        while (!currentVad.empty()) {
            val segment = currentVad.front()
            currentVad.pop()
            if (segment.samples.isNotEmpty()) completed.add(segment.samples)
        }
        return completed
    }

    @Synchronized
    fun resetVad() {
        vad?.clear()
    }

    @Synchronized
    fun transcribe(samples: FloatArray): String {
        val rec = recognizer ?: return ""
        val stream = rec.createStream()
        return try {
            stream.acceptWaveform(samples, AudioCaptureManager.SAMPLE_RATE)
            rec.decode(stream)
            rec.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun speakSentenceBlocking(text: String, speakerId: Int = 0, speed: Float = 1.0f) {
        val engine = tts ?: return
        val clean = text.trim()
        if (clean.isEmpty() || stopSpeakingFlag.get()) return

        val audio = engine.generate(text = clean, sid = speakerId, speed = speed)
        if (audio.samples.isEmpty() || stopSpeakingFlag.get()) return

        val sampleRate = audio.sampleRate
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf * 2)
            .build()

        activeTrack = track
        try {
            track.play()
            val samples = audio.samples
            var offset = 0
            val chunkSize = 2048
            while (offset < samples.size && !stopSpeakingFlag.get()) {
                val count = minOf(chunkSize, samples.size - offset)
                track.write(samples, offset, count, AudioTrack.WRITE_BLOCKING)
                offset += count
            }
        } finally {
            runCatching {
                track.stop()
                track.release()
            }
            if (activeTrack === track) activeTrack = null
        }
    }

    fun prepareToSpeak() {
        stopSpeakingFlag.set(false)
    }

    fun stopSpeaking() {
        stopSpeakingFlag.set(true)
        activeTrack?.let { track ->
            runCatching {
                track.pause()
                track.flush()
                track.stop()
            }
        }
    }

    @Synchronized
    fun release() {
        stopSpeaking()
        vad?.release()
        recognizer?.release()
        tts?.release()
        vad = null
        recognizer = null
        tts = null
    }
}
