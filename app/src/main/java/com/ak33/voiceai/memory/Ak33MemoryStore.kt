package com.ak33.voiceai.memory

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class MemorySource {
    AUTO_COLLECTED,
    USER_TAUGHT,
    IMPORTED_NOTE
}

data class MemoryFact(
    val id: String = UUID.randomUUID().toString(),
    val category: String,
    val content: String,
    val source: MemorySource,
    val createdAtMs: Long = System.currentTimeMillis()
)

class Ak33MemoryStore(private val storageFile: File) {

    private val memories = mutableListOf<MemoryFact>()

    private val stopWords = setOf(
        "the", "and", "for", "with", "that", "this", "from", "have", "what", "when",
        "where", "which", "about", "into", "your", "you", "are", "was", "were", "will",
        "can", "could", "should", "would", "please", "tell", "know", "just", "like", "ak", "ak33"
    )

    private val instantRules: List<Pair<Regex, String>> = listOf(
        Regex("(?i)\\b(?:remember that|remember|note that|save this|learn this)[: ,]+(.+)") to "USER_FACT",
        Regex("(?i)\\b(?:my name is|call me)\\s+([A-Za-z][A-Za-z\\s]{1,35})") to "PROFILE",
        Regex("(?i)\\b(?:i live in|i am from|i'm from)\\s+([^.?!]{2,60})") to "PROFILE",
        Regex("(?i)\\b(?:i work at|i work on|my company is|my business is)\\s+([^.?!]{2,80})") to "WORK",
        Regex("(?i)\\b(?:i like|i love|my favorite|my favourite)\\s+([^.?!]{2,70})") to "PREFERENCE",
        Regex("(?i)\\b(?:my goal is|i want to build|i am building|i'm building)\\s+([^.?!]{2,90})") to "PROJECT"
    )

    init {
        loadFromDisk()
    }

    @Synchronized
    fun getAll(): List<MemoryFact> = memories.sortedByDescending { it.createdAtMs }

    @Synchronized
    fun count(): Int = memories.size

    @Synchronized
    fun addFact(
        content: String,
        category: String = "SELF_LEARNED",
        source: MemorySource = MemorySource.AUTO_COLLECTED
    ): MemoryFact? {
        val cleaned = content
            .trim()
            .removePrefix("-")
            .removePrefix("*")
            .removePrefix("•")
            .trim()

        if (cleaned.length < 6) return null
        if (cleaned.equals("NONE", ignoreCase = true) || cleaned.startsWith("NONE", ignoreCase = true)) {
            return null
        }

        val newTokens = tokenize(cleaned)
        val duplicate = memories.any { existing ->
            existing.content.equals(cleaned, ignoreCase = true) ||
                jaccardSimilarity(tokenize(existing.content), newTokens) >= 0.78f
        }
        if (duplicate) return null

        val fact = MemoryFact(category = category, content = cleaned, source = source)
        memories.add(fact)
        if (memories.size > 400) memories.removeAt(0)
        saveToDisk()
        return fact
    }

    @Synchronized
    fun extractRuleBasedFacts(userSpeech: String): List<MemoryFact> {
        val saved = mutableListOf<MemoryFact>()
        for ((regex, category) in instantRules) {
            val match = regex.find(userSpeech) ?: continue
            val fact = addFact(
                content = match.value.trim(),
                category = category,
                source = if (category == "USER_FACT") MemorySource.USER_TAUGHT else MemorySource.AUTO_COLLECTED
            )
            if (fact != null) saved.add(fact)
        }
        return saved
    }

    @Synchronized
    fun ingestLlmExtractedFacts(rawOutput: String): List<MemoryFact> {
        val saved = mutableListOf<MemoryFact>()
        for (line in rawOutput.split('\n')) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.equals("NONE", ignoreCase = true)) continue
            if (trimmed.lowercase().contains("no new facts") || trimmed.lowercase().contains("nothing to remember")) {
                continue
            }
            val cleaned = trimmed.replace(Regex("^[\\-•*\\d.)\\s]+"), "").trim()
            if (cleaned.length in 8..220) {
                val fact = addFact(cleaned, "SELF_LEARNED", MemorySource.AUTO_COLLECTED)
                if (fact != null) saved.add(fact)
            }
        }
        return saved
    }

    @Synchronized
    fun importTextDocument(rawText: String, label: String = "NOTE"): Int {
        val paragraphs = rawText
            .split(Regex("\\n\\s*\\n|\\r\\n\\s*\\r\\n"))
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.length >= 10 }

        var addedCount = 0
        for (p in paragraphs) {
            val chunk = if (p.length > 260) p.substring(0, 260).trim() else p
            if (addFact(chunk, category = label, source = MemorySource.IMPORTED_NOTE) != null) {
                addedCount++
            }
        }
        return addedCount
    }

    @Synchronized
    fun deleteById(id: String) {
        if (memories.removeAll { it.id == id }) saveToDisk()
    }

    @Synchronized
    fun clearAll() {
        memories.clear()
        saveToDisk()
    }

    @Synchronized
    fun retrieveContextFor(query: String, maxItems: Int = 6): List<MemoryFact> {
        if (memories.isEmpty()) return emptyList()
        val queryTokens = tokenize(query)
        val scored = memories.map { item ->
            val itemTokens = tokenize(item.content)
            val overlap = queryTokens.intersect(itemTokens).size.toFloat()
            val profileBoost = if (item.category == "PROFILE" || item.category == "WORK") 0.6f else 0f
            val recencyBoost = 0.25f * (item.createdAtMs.toDouble() / System.currentTimeMillis().toDouble()).toFloat()
            item to (overlap + profileBoost + recencyBoost)
        }
        return scored.sortedByDescending { it.second }.take(maxItems).map { it.first }
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in stopWords }
            .toSet()

    private fun jaccardSimilarity(a: Set<String>, b: Set<String>): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        val inter = a.intersect(b).size.toFloat()
        val union = a.union(b).size.toFloat()
        return if (union == 0f) 0f else inter / union
    }

    private fun saveToDisk() {
        runCatching {
            val arr = JSONArray()
            for (m in memories) {
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("category", m.category)
                        put("content", m.content)
                        put("source", m.source.name)
                        put("createdAtMs", m.createdAtMs)
                    }
                )
            }
            storageFile.parentFile?.mkdirs()
            storageFile.writeText(arr.toString(2))
        }
    }

    private fun loadFromDisk() {
        if (!storageFile.exists()) return
        runCatching {
            val arr = JSONArray(storageFile.readText())
            memories.clear()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val source = runCatching {
                    MemorySource.valueOf(obj.optString("source", MemorySource.AUTO_COLLECTED.name))
                }.getOrDefault(MemorySource.AUTO_COLLECTED)
                memories.add(
                    MemoryFact(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        category = obj.optString("category", "SELF_LEARNED"),
                        content = obj.optString("content", ""),
                        source = source,
                        createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis())
                    )
                )
            }
        }
    }
}
