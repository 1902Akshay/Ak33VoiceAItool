package com.ak33.voiceai.voice

import com.ak33.voiceai.audio.AudioCaptureManager
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.sqrt

data class VerificationResult(
    val isOwner: Boolean,
    val similarity: Float,
    val threshold: Float
)

class VoiceprintManager(private val voiceprintFile: File) {

    private var extractor: SpeakerEmbeddingExtractor? = null
    private var ownerEmbedding: FloatArray? = null
    private val enrollmentSamples = mutableListOf<FloatArray>()

    @Synchronized
    fun init(speakerModelPath: String, numThreads: Int = 2) {
        release()
        val config = SpeakerEmbeddingExtractorConfig(
            model = speakerModelPath,
            numThreads = numThreads,
            debug = false,
            provider = "cpu"
        )
        extractor = SpeakerEmbeddingExtractor(assetManager = null, config = config)
        ownerEmbedding = loadSavedVoiceprint()
    }

    fun isInitialized(): Boolean = extractor != null

    fun isEnrolled(): Boolean = ownerEmbedding != null

    fun enrolledSampleCount(): Int = enrollmentSamples.size

    @Synchronized
    fun extractEmbedding(samples: FloatArray): FloatArray? {
        val ext = extractor ?: return null
        if (samples.size < AudioCaptureManager.SAMPLE_RATE / 3) return null

        val stream = ext.createStream()
        return try {
            stream.acceptWaveform(samples, AudioCaptureManager.SAMPLE_RATE)
            stream.inputFinished()
            if (!ext.isReady(stream)) return null
            l2Normalize(ext.compute(stream))
        } finally {
            stream.release()
        }
    }

    @Synchronized
    fun addEnrollmentSample(samples: FloatArray): Boolean {
        val emb = extractEmbedding(samples) ?: return false
        enrollmentSamples.add(emb)
        return true
    }

    @Synchronized
    fun finalizeEnrollment(): Boolean {
        if (enrollmentSamples.isEmpty()) return false
        val dim = enrollmentSamples.first().size
        val avg = FloatArray(dim)
        for (vec in enrollmentSamples) {
            for (i in 0 until dim) avg[i] += vec[i]
        }
        for (i in 0 until dim) avg[i] /= enrollmentSamples.size.toFloat()

        val normalized = l2Normalize(avg)
        ownerEmbedding = normalized
        saveVoiceprint(normalized)
        enrollmentSamples.clear()
        return true
    }

    @Synchronized
    fun clearEnrollment() {
        enrollmentSamples.clear()
        ownerEmbedding = null
        if (voiceprintFile.exists()) voiceprintFile.delete()
    }

    @Synchronized
    fun verify(samples: FloatArray, threshold: Float): VerificationResult {
        val reference = ownerEmbedding
            ?: return VerificationResult(false, 0f, threshold)
        val candidate = extractEmbedding(samples)
            ?: return VerificationResult(false, 0f, threshold)
        val score = cosineSimilarity(reference, candidate).coerceIn(-1f, 1f)
        return VerificationResult(score >= threshold, score, threshold)
    }

    @Synchronized
    fun release() {
        extractor?.release()
        extractor = null
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += (v * v).toDouble()
        val norm = sqrt(sumSq).toFloat().coerceAtLeast(1e-8f)
        return FloatArray(vec.size) { i -> vec[i] / norm }
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        val len = minOf(a.size, b.size)
        var dot = 0f
        for (i in 0 until len) dot += a[i] * b[i]
        return dot
    }

    private fun saveVoiceprint(vec: FloatArray) {
        voiceprintFile.parentFile?.mkdirs()
        DataOutputStream(voiceprintFile.outputStream().buffered()).use { out ->
            out.writeInt(vec.size)
            for (v in vec) out.writeFloat(v)
        }
    }

    private fun loadSavedVoiceprint(): FloatArray? {
        if (!voiceprintFile.exists()) return null
        return runCatching {
            DataInputStream(voiceprintFile.inputStream().buffered()).use { input ->
                val size = input.readInt()
                if (size <= 0 || size > 4096) return null
                FloatArray(size) { input.readFloat() }
            }
        }.getOrNull()
    }
}
