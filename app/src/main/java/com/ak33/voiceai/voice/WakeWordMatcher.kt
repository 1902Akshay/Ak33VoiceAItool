package com.ak33.voiceai.voice

data class WakeParseResult(
    val isWakeTriggered: Boolean,
    val isSleepCommand: Boolean,
    val remainingPrompt: String
)

object WakeWordMatcher {

    private val wakePrefixRegex = Regex(
        pattern = "^(?:(?:hey|hi|hello|ok|okay|yo)\\s+)?(?:a\\.?\\s*k\\.?\\s*33|ak33|a\\.?\\s*k\\.?|ak|ack|ek)(?:[,:\\-!?\\s]+|$)",
        option = RegexOption.IGNORE_CASE
    )

    private val sleepRegex = Regex(
        pattern = "^(?:(?:a\\.?\\s*k\\.?|ak33|ak)\\s+)?(?:sleep|go to sleep|standby|lock now|stop listening|goodbye|bye)(?:\\s+(?:ak|ak33))?[.!?\\s]*$",
        option = RegexOption.IGNORE_CASE
    )

    fun parse(rawTranscript: String): WakeParseResult {
        val trimmed = rawTranscript.trim()
        if (trimmed.isEmpty()) {
            return WakeParseResult(false, false, "")
        }

        if (sleepRegex.matches(trimmed)) {
            return WakeParseResult(false, true, "")
        }

        val match = wakePrefixRegex.find(trimmed)
        if (match != null) {
            val rest = trimmed.substring(match.range.last + 1).trim()
            return WakeParseResult(true, false, rest)
        }

        return WakeParseResult(false, false, trimmed)
    }
}
