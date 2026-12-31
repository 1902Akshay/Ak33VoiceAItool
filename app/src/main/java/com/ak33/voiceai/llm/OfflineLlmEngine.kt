package com.ak33.voiceai.llm

import com.ak33.voiceai.memory.MemoryFact
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

class OfflineLlmEngine {

    private val singleThreadExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ak33-litertlm-worker")
    }
    private val dispatcher = singleThreadExecutor.asCoroutineDispatcher()
    private val lifecycleMutex = Mutex()

    private var engine: Engine? = null
    private var conversation: Conversation? = null

    private fun buildSystemPrompt(proactiveCuriosity: Boolean): String {
        val curiosityRule = if (proactiveCuriosity) {
            "When helpful and natural, end occasionally with one short friendly question to learn more about the user's preferences, work, or plans so you grow smarter over time."
        } else {
            "Keep replies direct and concise without unnecessary follow-up questions."
        }

        return "You are Ak33, a warm, intelligent, human-like personal AI living completely offline on the user's phone. " +
            "The user activates you by saying 'Ak' in their own verified voice. " +
            "Speak naturally in 1 to 3 crisp spoken sentences. " +
            "Never output markdown, asterisks, bullet points, or emojis because every word is spoken aloud. " +
            curiosityRule
    }

    suspend fun init(modelPath: String, preferGpu: Boolean = true, proactiveCuriosity: Boolean = true) =
        lifecycleMutex.withLock {
            closeInternal()

            withContext(dispatcher) {
                val selectedBackend = if (preferGpu) Backend.GPU() else Backend.CPU()
                val instance = try {
                    val gpuEngine = Engine(EngineConfig(modelPath = modelPath, backend = selectedBackend))
                    gpuEngine.initialize()
                    gpuEngine
                } catch (_: Throwable) {
                    val cpuEngine = Engine(EngineConfig(modelPath = modelPath, backend = Backend.CPU()))
                    cpuEngine.initialize()
                    cpuEngine
                }

                engine = instance
                conversation = instance.createConversation(buildConversationConfig(proactiveCuriosity))
            }
        }

    fun streamReply(userSpeech: String, recalledMemories: List<MemoryFact>): Flow<String> {
        val convo = requireNotNull(conversation) { "Ak33 LLM engine is not initialized" }
        val augmentedPrompt = if (recalledMemories.isEmpty()) {
            userSpeech
        } else {
            val memoryBlock = recalledMemories.joinToString(separator = "\n") { "- ${it.content}" }
            "[Ak33 Recalled Memory]\n$memoryBlock\n[User Said]\n$userSpeech"
        }

        return convo.sendMessageAsync(augmentedPrompt)
            .map { chunk -> chunk.toString() }
            .flowOn(dispatcher)
    }

    suspend fun extractSelfLearnedFacts(userSpeech: String, ak33Reply: String): String =
        lifecycleMutex.withLock {
            withContext(dispatcher) {
                val eng = engine ?: return@withContext "NONE"
                val extractorConfig = ConversationConfig(
                    systemInstruction = Contents.of(
                        "You are Ak33's silent memory collector. Extract ONLY concrete new personal facts, " +
                            "preferences, projects, names, goals, or reminders stated by the user. " +
                            "Write 1 short plain sentence per line. If there is nothing new to save, reply strictly: NONE"
                    ),
                    samplerConfig = SamplerConfig(topK = 5, topP = 0.85, temperature = 0.2)
                )

                var tempConvo: Conversation? = null
                try {
                    tempConvo = eng.createConversation(extractorConfig)
                    val prompt = "User said: \"$userSpeech\"\nAk33 replied: \"$ak33Reply\"\nNew facts to remember:"
                    val sb = StringBuilder()
                    tempConvo.sendMessageAsync(prompt).collect { chunk ->
                        sb.append(chunk.toString())
                    }
                    sb.toString().trim()
                } catch (_: Throwable) {
                    "NONE"
                } finally {
                    runCatching { tempConvo?.close() }
                }
            }
        }

    suspend fun resetConversation(proactiveCuriosity: Boolean = true) = lifecycleMutex.withLock {
        withContext(dispatcher) {
            conversation?.let {
                runCatching { it.close() }
                conversation = null
            }
            engine?.let { eng ->
                conversation = eng.createConversation(buildConversationConfig(proactiveCuriosity))
            }
        }
    }

    suspend fun cancelActiveGeneration() {
        withContext(dispatcher) {
            runCatching { conversation?.cancelProcess() }
        }
    }

    suspend fun release() = lifecycleMutex.withLock {
        closeInternal()
    }

    fun shutdownExecutor() {
        singleThreadExecutor.shutdown()
    }

    private suspend fun closeInternal() {
        withContext(dispatcher) {
            conversation?.let {
                runCatching { it.close() }
                conversation = null
            }
            engine?.let {
                runCatching { it.close() }
                engine = null
            }
        }
    }

    private fun buildConversationConfig(proactiveCuriosity: Boolean): ConversationConfig =
        ConversationConfig(
            systemInstruction = Contents.of(buildSystemPrompt(proactiveCuriosity)),
            samplerConfig = SamplerConfig(topK = 10, topP = 0.95, temperature = 0.75)
        )
}

class SentenceSplitter {
    private val buffer = StringBuilder()

    fun append(chunk: String): List<String> {
        buffer.append(chunk)
        val ready = mutableListOf<String>()
        while (true) {
            val endIndex = findBoundary(buffer)
            if (endIndex < 0) break
            val sentence = buffer.substring(0, endIndex + 1).trim()
            buffer.delete(0, endIndex + 1)
            if (sentence.isNotEmpty()) ready.add(sentence)
        }
        return ready
    }

    fun flushRemaining(): String? {
        val tail = buffer.toString().trim()
        buffer.setLength(0)
        return tail.takeIf { it.isNotEmpty() }
    }

    private fun findBoundary(sb: StringBuilder): Int {
        for (i in 0 until sb.length) {
            val c = sb[i]
            if (c == '.' || c == '?' || c == '!' || c == '\n') {
                if (i >= 18 || c == '?' || c == '!' || c == '\n') return i
            }
        }
        return -1
    }
}
