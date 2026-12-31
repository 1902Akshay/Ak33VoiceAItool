package com.ak33.voiceai.model

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * Copies downloaded offline model files or folders directly from mobile phone storage
 * (e.g. Downloads) into Ak33's app-private storage so no PC or ADB is ever needed.
 */
class ModelImporter(
    private val context: Context,
    private val paths: ModelPaths
) {

    fun importSingleFile(uri: Uri, slot: ModelSlot): String {
        val targetDir = paths.dirForSlot(slot)
        targetDir.mkdirs()

        val fileName = resolveDisplayName(uri) ?: defaultNameForSlot(slot)

        // Replace previous single-file model in LLM/VAD/SPEAKER slots to save phone storage
        if (slot == ModelSlot.LLM || slot == ModelSlot.VAD || slot == ModelSlot.SPEAKER) {
            targetDir.listFiles()?.forEach { it.deleteRecursively() }
        }

        val dest = File(targetDir, fileName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().buffered(64 * 1024).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: error("Cannot open selected file")

        return fileName
    }

    fun importFolder(treeUri: Uri, slot: ModelSlot): Int {
        val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("Cannot access selected folder")

        val targetDir = paths.dirForSlot(slot)
        targetDir.deleteRecursively()
        targetDir.mkdirs()

        return copyDocumentTree(rootDoc, targetDir)
    }

    private fun copyDocumentTree(source: DocumentFile, destDir: File): Int {
        var copiedFiles = 0
        for (child in source.listFiles()) {
            val childName = child.name ?: continue
            if (child.isDirectory) {
                val subDir = File(destDir, childName).apply { mkdirs() }
                copiedFiles += copyDocumentTree(child, subDir)
            } else if (child.isFile) {
                val destFile = File(destDir, childName)
                context.contentResolver.openInputStream(child.uri)?.use { input ->
                    destFile.outputStream().buffered(64 * 1024).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                copiedFiles++
            }
        }
        return copiedFiles
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }

    private fun defaultNameForSlot(slot: ModelSlot): String = when (slot) {
        ModelSlot.LLM -> "model.litertlm"
        ModelSlot.VAD -> "silero_vad.onnx"
        ModelSlot.SPEAKER -> "speaker_eres2net.onnx"
        ModelSlot.ASR_FOLDER -> "asr_file.onnx"
        ModelSlot.TTS_FOLDER -> "tts_file.onnx"
    }
}
