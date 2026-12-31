package com.ak33.voiceai.model

import android.content.Context
import java.io.File

enum class ModelSlot {
    LLM,
    VAD,
    SPEAKER,
    ASR_FOLDER,
    TTS_FOLDER
}

data class ModelCheckItem(
    val slot: ModelSlot,
    val name: String,
    val folderRelative: String,
    val isReady: Boolean,
    val required: Boolean,
    val detail: String,
    val isFolderImport: Boolean
)

/**
 * Manages offline model and memory files in Ak33's app-private storage.
 */
class ModelPaths(context: Context) {

    val rootDir: File = File(context.filesDir, "models").apply { mkdirs() }

    val llmDir: File = File(rootDir, "llm").apply { mkdirs() }
    val vadDir: File = File(rootDir, "vad").apply { mkdirs() }
    val speakerDir: File = File(rootDir, "speaker").apply { mkdirs() }
    val asrDir: File = File(rootDir, "asr").apply { mkdirs() }
    val ttsDir: File = File(rootDir, "tts").apply { mkdirs() }

    val ownerVoiceprintFile: File = File(context.filesDir, "ak33_owner_voiceprint.bin")
    val memoryFile: File = File(context.filesDir, "ak33_memory.json")

    fun dirForSlot(slot: ModelSlot): File = when (slot) {
        ModelSlot.LLM -> llmDir
        ModelSlot.VAD -> vadDir
        ModelSlot.SPEAKER -> speakerDir
        ModelSlot.ASR_FOLDER -> asrDir
        ModelSlot.TTS_FOLDER -> ttsDir
    }

    fun findLlmModel(): File? =
        llmDir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".litertlm") }

    fun findVadModel(): File? =
        vadDir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".onnx") }

    fun findSpeakerModel(): File? =
        speakerDir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".onnx") }

    fun findWhisperEncoder(): File? =
        asrDir.walkTopDown().firstOrNull { it.isFile && it.name.contains("encoder") && it.name.endsWith(".onnx") }

    fun findWhisperDecoder(): File? =
        asrDir.walkTopDown().firstOrNull { it.isFile && it.name.contains("decoder") && it.name.endsWith(".onnx") }

    fun findAsrTokens(): File? =
        asrDir.walkTopDown().firstOrNull { it.isFile && it.name.endsWith("tokens.txt") }

    fun findTtsModel(): File? =
        ttsDir.walkTopDown().firstOrNull { it.isFile && it.name.endsWith(".onnx") }

    fun findTtsTokens(): File? =
        ttsDir.walkTopDown().firstOrNull { it.isFile && it.name == "tokens.txt" }

    fun findTtsVoicesBin(): File? =
        ttsDir.walkTopDown().firstOrNull { it.isFile && it.name == "voices.bin" }

    fun findTtsDataDir(): File? =
        ttsDir.walkTopDown().firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }

    fun inspectAll(): List<ModelCheckItem> {
        val llm = findLlmModel()
        val vad = findVadModel()
        val spk = findSpeakerModel()
        val enc = findWhisperEncoder()
        val dec = findWhisperDecoder()
        val tok = findAsrTokens()
        val tts = findTtsModel()
        val ttsTok = findTtsTokens()

        return listOf(
            ModelCheckItem(
                slot = ModelSlot.LLM,
                name = "1. Ak33 Brain (.litertlm)",
                folderRelative = "Select .litertlm file from Downloads",
                isReady = llm != null,
                required = true,
                detail = llm?.name ?: "Missing — tap Import File (e.g. gemma-4-E2B-it.litertlm)",
                isFolderImport = false
            ),
            ModelCheckItem(
                slot = ModelSlot.VAD,
                name = "2. Voice Detector (silero_vad.onnx)",
                folderRelative = "Select silero_vad.onnx from Downloads",
                isReady = vad != null,
                required = true,
                detail = vad?.name ?: "Missing — tap Import File",
                isFolderImport = false
            ),
            ModelCheckItem(
                slot = ModelSlot.SPEAKER,
                name = "3. Your Voice Lock (ERes2Net .onnx)",
                folderRelative = "Select 3dspeaker .onnx from Downloads",
                isReady = spk != null,
                required = true,
                detail = spk?.name ?: "Missing — tap Import File",
                isFolderImport = false
            ),
            ModelCheckItem(
                slot = ModelSlot.ASR_FOLDER,
                name = "4. Speech-to-Text (Whisper Folder)",
                folderRelative = "Unzip whisper-tiny.en & pick its folder",
                isReady = enc != null && dec != null && tok != null,
                required = true,
                detail = if (enc != null && dec != null && tok != null) {
                    "${enc.name}, ${dec.name}"
                } else {
                    "Missing — tap Import Folder (encoder, decoder, tokens.txt)"
                },
                isFolderImport = true
            ),
            ModelCheckItem(
                slot = ModelSlot.TTS_FOLDER,
                name = "5. Human Voice TTS (Piper/Kokoro Folder)",
                folderRelative = "Unzip vits-piper-en & pick its folder",
                isReady = tts != null && ttsTok != null,
                required = true,
                detail = if (tts != null && ttsTok != null) {
                    val mode = if (findTtsVoicesBin() != null) "Kokoro" else "Piper/VITS"
                    "$mode (${tts.name})"
                } else {
                    "Missing — tap Import Folder (model.onnx, tokens.txt, espeak-ng-data)"
                },
                isFolderImport = true
            )
        )
    }
}
