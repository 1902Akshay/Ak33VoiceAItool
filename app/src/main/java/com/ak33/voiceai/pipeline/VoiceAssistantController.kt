package com.ak33.voiceai.pipeline

import android.content.Context
import android.net.Uri
import com.ak33.voiceai.audio.AudioCaptureManager
import com.ak33.voiceai.llm.OfflineLlmEngine
import com.ak33.voiceai.llm.SentenceSplitter
import com.ak33.voiceai.memory.Ak33MemoryStore
import com.ak33.voiceai.memory.MemoryFact
import com.ak33.voiceai.memory.MemorySource
import com.ak33.voiceai.model.ModelCheckItem
import com.ak33.voiceai.model.ModelImporter
import com.ak33.voiceai.model.ModelPaths
import com.ak33.voiceai.model.ModelSlot
import com.ak33.voiceai.voice.OfflineSpeechEngines
import com.ak33.voiceai.voice.VoiceprintManager
import com.ak33.voiceai.voice.WakeWordMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AssistantStage {
    NEEDS_MODELS,
    IMPORTING_MODEL,
    LOADING,
    NEEDS_ENROLLMENT,
    IDLE,
    WAITING_FOR_AK,
    ACTIVE_LISTENING,
    VERIFYING_VOICE,
    STRANGER_BLOCKED,
    TRANSCRIBING,
    THINKING,
    SPEAKING,
    LEARNING,
    ERROR
}

data class ChatTurn(
    val isUser: Boolean,
    val text: String,
    val learnedCount: Int = 0,
    val timestampMs: Long = System.currentTimeMillis()
)

data class AssistantUiState(
    val stage: AssistantStage = AssistantStage.IDLE,
    val statusDetail: String = "Open Models tab to import offline models directly on your phone",
    val isListening: Boolean = false,
    val isImportingModel: Boolean = false,
    val isEnrolled: Boolean = false,
    val enrollmentSamplesCollected: Int = 0,
    val isRecordingEnrollment: Boolean = false,
    val verificationThreshold: Float = 0.72f,
    val requireAkWakeWord: Boolean = true,
    val autoSelfLearningEnabled: Boolean = true,
    val proactiveCuriosityEnabled: Boolean = true,
    val lastSimilarityScore: Float? = null,
    val sessionAwake: Boolean = false,
    val modelChecks: List<ModelCheckItem> = emptyList(),
    val memories: List<MemoryFact> = emptyList(),
    val messages: List<ChatTurn> = emptyList()
)

class VoiceAssistantController(context: Context) {

    private val appContext = context.applicationContext
    val modelPaths = ModelPaths(appContext)
    val memoryStore = Ak33MemoryStore(modelPaths.memoryFile)
    private val modelImporter = ModelImporter(appContext, modelPaths)

    private val audioCapture = AudioCaptureManager()
    private val voiceprintManager = VoiceprintManager(modelPaths.ownerVoiceprintFile)
    private val speechEngines = OfflineSpeechEngines(modelPaths)
    private val llmEngine = OfflineLlmEngine()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var speechJob: Job? = null
    private var lastVerifiedActivityMs: Long = 0L
    private val awakeTimeoutMs = 30_000L

    private val _state = MutableStateFlow(
        AssistantUiState(
            modelChecks = modelPaths.inspectAll(),
            memories = memoryStore.getAll()
        )
    )
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    @Volatile
    private var isInitialized = false

    fun refreshModelChecks() {
        val checks = modelPaths.inspectAll()
        val allReady = checks.filter { it.required }.all { it.isReady }
        _state.update {
            it.copy(
                modelChecks = checks,
                memories = memoryStore.getAll(),
                stage = if (!allReady && !it.isImportingModel) AssistantStage.NEEDS_MODELS else it.stage,
                statusDetail = if (!allReady && !it.isImportingModel) {
                    "Tap Import buttons in Models tab to load models from your phone"
                } else {
                    it.statusDetail
                }
            )
        }
    }

    /**
     * Mobile-only importer: copies a downloaded .litertlm or .onnx file from Downloads into Ak33.
     */
    fun importModelFile(uri: Uri, slot: ModelSlot) {
        scope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(
                    isImportingModel = true,
                    stage = AssistantStage.IMPORTING_MODEL,
                    statusDetail = "Copying model file into Ak33 storage... please wait"
                )
            }
            try {
                val savedName = modelImporter.importSingleFile(uri, slot)
                val checks = modelPaths.inspectAll()
                val allReady = checks.filter { it.required }.all { it.isReady }
                _state.update {
                    it.copy(
                        isImportingModel = false,
                        modelChecks = checks,
                        stage = if (allReady) AssistantStage.IDLE else AssistantStage.NEEDS_MODELS,
                        statusDetail = "Imported $savedName successfully!"
                    )
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        isImportingModel = false,
                        stage = AssistantStage.ERROR,
                        statusDetail = "Import failed: ${t.message ?: t.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    /**
     * Mobile-only importer: copies an extracted ASR or TTS folder directly from mobile storage.
     */
    fun importModelFolder(treeUri: Uri, slot: ModelSlot) {
        scope.launch(Dispatchers.IO) {
            _state.update {
                it.copy(
                    isImportingModel = true,
                    stage = AssistantStage.IMPORTING_MODEL,
                    statusDetail = "Copying model folder into Ak33 storage... please wait"
                )
            }
            try {
                val count = modelImporter.importFolder(treeUri, slot)
                val checks = modelPaths.inspectAll()
                val allReady = checks.filter { it.required }.all { it.isReady }
                _state.update {
                    it.copy(
                        isImportingModel = false,
                        modelChecks = checks,
                        stage = if (allReady) AssistantStage.IDLE else AssistantStage.NEEDS_MODELS,
                        statusDetail = "Imported $count files into Ak33!"
                    )
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        isImportingModel = false,
                        stage = AssistantStage.ERROR,
                        statusDetail = "Folder import failed: ${t.message ?: t.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    fun initializeEngines() {
        scope.launch(Dispatchers.IO) {
            val checks = modelPaths.inspectAll()
            if (!checks.filter { it.required }.all { it.isReady }) {
                _state.update {
                    it.copy(
                        modelChecks = checks,
                        stage = AssistantStage.NEEDS_MODELS,
                        statusDetail = "Please import all 5 models in the Models tab first."
                    )
                }
                return@launch
            }

            _state.update {
                it.copy(
                    modelChecks = checks,
                    stage = AssistantStage.LOADING,
                    statusDetail = "Loading Ak33 offline models (~5–10 seconds)..."
                )
            }

            try {
                val speakerModel = requireNotNull(modelPaths.findSpeakerModel())
                voiceprintManager.init(speakerModel.absolutePath)

                speechEngines.initAll(languageCode = "en")

                val llmModel = requireNotNull(modelPaths.findLlmModel())
                llmEngine.init(
                    modelPath = llmModel.absolutePath,
                    preferGpu = true,
                    proactiveCuriosity = _state.value.proactiveCuriosityEnabled
                )

                isInitialized = true
                val enrolled = voiceprintManager.isEnrolled()

                _state.update {
                    it.copy(
                        isEnrolled = enrolled,
                        memories = memoryStore.getAll(),
                        stage = if (enrolled) AssistantStage.IDLE else AssistantStage.NEEDS_ENROLLMENT,
                        statusDetail = if (enrolled) {
                            "Ak33 ready offline! Tap Start Ak33 and say \"Ak\"."
                        } else {
                            "Models loaded! Open Voice Lock tab to enroll your voice."
                        }
                    )
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        stage = AssistantStage.ERROR,
                        statusDetail = "Load error: ${t.message ?: t.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    fun updateThreshold(newThreshold: Float) {
        _state.update { it.copy(verificationThreshold = newThreshold.coerceIn(0.55f, 0.90f)) }
    }

    fun setRequireAkWakeWord(enabled: Boolean) {
        _state.update { it.copy(requireAkWakeWord = enabled) }
    }

    fun setAutoSelfLearning(enabled: Boolean) {
        _state.update { it.copy(autoSelfLearningEnabled = enabled) }
    }

    fun setProactiveCuriosity(enabled: Boolean) {
        _state.update { it.copy(proactiveCuriosityEnabled = enabled) }
        if (isInitialized) {
            scope.launch(Dispatchers.IO) {
                llmEngine.resetConversation(proactiveCuriosity = enabled)
            }
        }
    }

    fun addManualMemory(text: String) {
        val added = memoryStore.addFact(text, "USER_TAUGHT", MemorySource.USER_TAUGHT)
        if (added != null) {
            _state.update {
                it.copy(
                    memories = memoryStore.getAll(),
                    statusDetail = "Ak33 saved memory (${memoryStore.count()} total)"
                )
            }
        }
    }

    fun importKnowledgeText(rawText: String, fileName: String = "NOTE") {
        val added = memoryStore.importTextDocument(rawText, label = fileName.take(16).uppercase())
        _state.update {
            it.copy(
                memories = memoryStore.getAll(),
                statusDetail = "Ak33 learned $added new facts from $fileName"
            )
        }
    }

    fun deleteMemory(id: String) {
        memoryStore.deleteById(id)
        _state.update { it.copy(memories = memoryStore.getAll()) }
    }

    fun clearAllMemories() {
        memoryStore.clearAll()
        _state.update { it.copy(memories = emptyList(), statusDetail = "Cleared Ak33 local memory") }
    }

    fun recordEnrollmentSample() {
        if (_state.value.isRecordingEnrollment) return
        stopListening()

        scope.launch(Dispatchers.IO) {
            if (!voiceprintManager.isInitialized()) {
                val spk = modelPaths.findSpeakerModel()
                if (spk == null) {
                    _state.update {
                        it.copy(statusDetail = "Import Model #3 (Voice Lock .onnx) in Models tab first.")
                    }
                    return@launch
                }
                voiceprintManager.init(spk.absolutePath)
            }

            _state.update {
                it.copy(
                    isRecordingEnrollment = true,
                    statusDetail = "Speak for 3.5 seconds — e.g. \"Ak, start the AI system and remember my voice\""
                )
            }

            val clip = audioCapture.recordClipSeconds(3.5f)
            val ok = voiceprintManager.addEnrollmentSample(clip)
            val count = voiceprintManager.enrolledSampleCount()

            if (ok && count >= 3) {
                voiceprintManager.finalizeEnrollment()
                _state.update {
                    it.copy(
                        isRecordingEnrollment = false,
                        isEnrolled = true,
                        enrollmentSamplesCollected = 3,
                        stage = if (isInitialized) AssistantStage.IDLE else it.stage,
                        statusDetail = "Voiceprint locked! Only YOUR voice can wake Ak33 by saying \"Ak\"."
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        isRecordingEnrollment = false,
                        enrollmentSamplesCollected = count,
                        statusDetail = if (ok) {
                            "Sample $count / 3 saved. Record ${3 - count} more."
                        } else {
                            "Could not hear clear speech — try again in a quiet room."
                        }
                    )
                }
            }
        }
    }

    fun resetVoiceprint() {
        stopListening()
        voiceprintManager.clearEnrollment()
        _state.update {
            it.copy(
                isEnrolled = false,
                enrollmentSamplesCollected = 0,
                lastSimilarityScore = null,
                sessionAwake = false,
                stage = if (isInitialized) AssistantStage.NEEDS_ENROLLMENT else it.stage,
                statusDetail = "Voiceprint cleared. Record 3 new samples."
            )
        }
    }

    fun testVoiceLockNow() {
        if (!voiceprintManager.isEnrolled()) return
        stopListening()

        scope.launch(Dispatchers.IO) {
            _state.update { it.copy(statusDetail = "Testing lock... say \"Ak, hello\" now (2.5 sec)") }
            val clip = audioCapture.recordClipSeconds(2.5f)
            val result = voiceprintManager.verify(clip, _state.value.verificationThreshold)
            val pct = (result.similarity * 100).toInt()
            _state.update {
                it.copy(
                    lastSimilarityScore = result.similarity,
                    stage = if (result.isOwner) AssistantStage.IDLE else AssistantStage.STRANGER_BLOCKED,
                    statusDetail = if (result.isOwner) {
                        "Verified OWNER voice (match: $pct%)"
                    } else {
                        "BLOCKED stranger voice (match: $pct%)"
                    }
                )
            }
        }
    }

    fun startListening() {
        if (!isInitialized) {
            initializeEngines()
            return
        }
        if (!voiceprintManager.isEnrolled()) {
            _state.update {
                it.copy(
                    stage = AssistantStage.NEEDS_ENROLLMENT,
                    statusDetail = "Enroll your voice first in the Voice Lock tab."
                )
            }
            return
        }
        if (_state.value.isListening) return

        speechEngines.resetVad()
        val standbyStage = if (_state.value.requireAkWakeWord) {
            AssistantStage.WAITING_FOR_AK
        } else {
            AssistantStage.ACTIVE_LISTENING
        }

        _state.update {
            it.copy(
                isListening = true,
                sessionAwake = !it.requireAkWakeWord,
                stage = standbyStage,
                statusDetail = if (it.requireAkWakeWord) {
                    "Standby — say \"Ak\" in your voice to start Ak33"
                } else {
                    "Ak33 listening offline — locked to your voice"
                }
            )
        }

        audioCapture.start(scope) { frame ->
            val segments = speechEngines.feedVad(frame)
            if (segments.isNotEmpty() && speechJob?.isActive != true) {
                val utterance = segments.last()
                speechJob = scope.launch(Dispatchers.IO) {
                    handleSpokenSegment(utterance)
                }
            }
        }
    }

    fun stopListening() {
        audioCapture.stop()
        speechEngines.stopSpeaking()
        speechJob?.cancel()
        speechJob = null
        _state.update {
            it.copy(
                isListening = false,
                sessionAwake = false,
                stage = if (isInitialized && it.isEnrolled) AssistantStage.IDLE else it.stage,
                statusDetail = "Ak33 paused"
            )
        }
    }

    fun stopSpeakingNow() {
        speechEngines.stopSpeaking()
        scope.launch { llmEngine.cancelActiveGeneration() }
        audioCapture.setPaused(false)
        restoreListeningStage()
    }

    fun clearChat() {
        scope.launch {
            llmEngine.resetConversation(proactiveCuriosity = _state.value.proactiveCuriosityEnabled)
            _state.update { it.copy(messages = emptyList()) }
        }
    }

    private suspend fun handleSpokenSegment(samples: FloatArray) {
        audioCapture.setPaused(true)

        try {
            _state.update {
                it.copy(
                    stage = AssistantStage.VERIFYING_VOICE,
                    statusDetail = "Verifying your voiceprint..."
                )
            }

            val now = System.currentTimeMillis()
            val sessionStillAwake = _state.value.sessionAwake && (now - lastVerifiedActivityMs) < awakeTimeoutMs
            val threshold = _state.value.verificationThreshold
            val effectiveThreshold = if (sessionStillAwake) (threshold - 0.04f) else threshold

            val verification = voiceprintManager.verify(samples, effectiveThreshold)
            _state.update { it.copy(lastSimilarityScore = verification.similarity) }

            if (!verification.isOwner) {
                val pct = (verification.similarity * 100).toInt()
                _state.update {
                    it.copy(
                        stage = AssistantStage.STRANGER_BLOCKED,
                        statusDetail = "Blocked non-owner voice ($pct% match)"
                    )
                }
                return
            }

            _state.update {
                it.copy(
                    stage = AssistantStage.TRANSCRIBING,
                    statusDetail = "Voice verified (${(verification.similarity * 100).toInt()}%) — listening..."
                )
            }

            val rawTranscript = speechEngines.transcribe(samples)
            if (rawTranscript.length < 2 || rawTranscript.startsWith("[")) return

            val wake = WakeWordMatcher.parse(rawTranscript)

            if (wake.isSleepCommand) {
                _state.update {
                    it.copy(
                        sessionAwake = false,
                        stage = AssistantStage.SPEAKING,
                        statusDetail = "Ak33 going back to standby..."
                    )
                }
                speechEngines.prepareToSpeak()
                speechEngines.speakSentenceBlocking("Okay, standing by. Just say Ak whenever you need me.")
                return
            }

            val needsWakeWord = _state.value.requireAkWakeWord && !sessionStillAwake
            if (needsWakeWord && !wake.isWakeTriggered) {
                _state.update {
                    it.copy(
                        sessionAwake = false,
                        stage = AssistantStage.WAITING_FOR_AK,
                        statusDetail = "Heard you, waiting for wake word \"Ak\"..."
                    )
                }
                return
            }

            lastVerifiedActivityMs = System.currentTimeMillis()
            _state.update { it.copy(sessionAwake = true) }

            if (wake.isWakeTriggered && wake.remainingPrompt.isEmpty()) {
                val greeting = "Hi, Ak33 is online and listening."
                _state.update {
                    it.copy(
                        messages = it.messages + ChatTurn(true, "Ak") + ChatTurn(false, greeting),
                        stage = AssistantStage.SPEAKING,
                        statusDetail = "Ak33 awake — speak your question"
                    )
                }
                speechEngines.prepareToSpeak()
                speechEngines.speakSentenceBlocking(greeting)
                lastVerifiedActivityMs = System.currentTimeMillis()
                return
            }

            val cleanPrompt = if (wake.isWakeTriggered) wake.remainingPrompt else rawTranscript

            var newlyLearnedCount = 0
            if (_state.value.autoSelfLearningEnabled) {
                newlyLearnedCount += memoryStore.extractRuleBasedFacts(cleanPrompt).size
            }

            val recalled = memoryStore.retrieveContextFor(cleanPrompt, maxItems = 6)

            _state.update {
                it.copy(
                    memories = memoryStore.getAll(),
                    messages = it.messages + ChatTurn(true, cleanPrompt),
                    stage = AssistantStage.THINKING,
                    statusDetail = if (recalled.isNotEmpty()) {
                        "Ak33 thinking with ${recalled.size} saved memories..."
                    } else {
                        "Ak33 thinking offline..."
                    }
                )
            }

            val sentenceChannel = Channel<String>(capacity = Channel.UNLIMITED)
            speechEngines.prepareToSpeak()

            val ttsJob = scope.launch(Dispatchers.IO) {
                for (sentence in sentenceChannel) {
                    _state.update {
                        it.copy(stage = AssistantStage.SPEAKING, statusDetail = "Ak33 speaking...")
                    }
                    speechEngines.speakSentenceBlocking(sentence)
                }
            }

            val splitter = SentenceSplitter()
            val fullReply = StringBuilder()

            _state.update { it.copy(messages = it.messages + ChatTurn(false, "")) }

            llmEngine.streamReply(cleanPrompt, recalled).collect { tokenChunk ->
                fullReply.append(tokenChunk)
                val latest = fullReply.toString()
                _state.update { current ->
                    val updated = current.messages.toMutableList()
                    if (updated.isNotEmpty() && !updated.last().isUser) {
                        updated[updated.lastIndex] = updated.last().copy(text = latest)
                    }
                    current.copy(messages = updated)
                }
                for (sentence in splitter.append(tokenChunk)) {
                    sentenceChannel.send(sentence)
                }
            }

            splitter.flushRemaining()?.let { sentenceChannel.send(it) }
            sentenceChannel.close()
            ttsJob.join()

            if (_state.value.autoSelfLearningEnabled && cleanPrompt.length >= 12) {
                _state.update {
                    it.copy(stage = AssistantStage.LEARNING, statusDetail = "Ak33 updating offline memory...")
                }
                val extractedRaw = llmEngine.extractSelfLearnedFacts(cleanPrompt, fullReply.toString())
                newlyLearnedCount += memoryStore.ingestLlmExtractedFacts(extractedRaw).size

                if (newlyLearnedCount > 0) {
                    _state.update { current ->
                        val updated = current.messages.toMutableList()
                        if (updated.isNotEmpty() && !updated.last().isUser) {
                            updated[updated.lastIndex] = updated.last().copy(learnedCount = newlyLearnedCount)
                        }
                        current.copy(memories = memoryStore.getAll(), messages = updated)
                    }
                }
            }

            lastVerifiedActivityMs = System.currentTimeMillis()
        } finally {
            speechEngines.resetVad()
            audioCapture.setPaused(false)
            restoreListeningStage()
        }
    }

    private fun restoreListeningStage() {
        if (!_state.value.isListening) return
        val now = System.currentTimeMillis()
        val stillAwake = _state.value.sessionAwake && (now - lastVerifiedActivityMs) < awakeTimeoutMs
        val keepAwake = !_state.value.requireAkWakeWord || stillAwake

        _state.update {
            it.copy(
                sessionAwake = keepAwake,
                stage = if (keepAwake) AssistantStage.ACTIVE_LISTENING else AssistantStage.WAITING_FOR_AK,
                statusDetail = if (keepAwake) {
                    "Ak33 awake — keep talking (auto-locks after 30s silence)"
                } else {
                    "Standby — say \"Ak\" in your voice to start Ak33"
                }
            )
        }
    }

    fun releaseAll() {
        stopListening()
        scope.launch(Dispatchers.IO) {
            voiceprintManager.release()
            speechEngines.release()
            llmEngine.release()
            llmEngine.shutdownExecutor()
        }
    }
}
