package com.example.ai

/**
 * Cleans a transcript copied from the Gemini app: drops the chat around it ("Here's the transcript…" before,
 * "Would you like a summary?" after) and code fences, and keeps the transcript itself untouched.
 */
object PastedTranscript {
    private val timestamp = Regex("""\[\d{1,2}:\d{2}(:\d{2})?]""")
    private val separator = Regex("""^[-*_]{3,}$""")
    private val heading = Regex("""^#{1,6}\s.*$|^\*\*[^*]{1,40}:?\*\*:?$""")
    private val headerChat = Regex(
        """^(here('s| is| are)|sure|okay|ok\b|certainly|of course|absolutely|below is|this is the|i('ve| have) transcribed)""",
        RegexOption.IGNORE_CASE,
    )
    private val footerChat = Regex(
        """^(let me know|would you like|do you want|want me to|i hope|hope this|if you('d| would| want| need)|is there anything|feel free|i can also|note:|please note|shall i|should i)""",
        RegexOption.IGNORE_CASE,
    )

    fun clean(text: String): String {
        val body = text.trim().removePrefix("```markdown").removePrefix("```text").removePrefix("```").removeSuffix("```")
        val paragraphs = body.split(Regex("""\n\s*\n""")).map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        val hasTimestamps = paragraphs.any { timestamp.containsMatchIn(it) }

        fun isChat(p: String, footer: Boolean): Boolean {
            if (separator.matches(p)) return true
            if (hasTimestamps && timestamp.containsMatchIn(p)) return false
            if (!footer && (headerChat.containsMatchIn(p) || heading.matches(p))) return true
            if (footer && footerChat.containsMatchIn(p)) return true
            // After the last timestamped line, a question is Gemini asking what to do next.
            return footer && hasTimestamps && (p.endsWith("?") || p.endsWith("؟"))
        }

        if (hasTimestamps) {
            // The prompt asks for speaker lines only, so everything before the first one is chat or a heading.
            while (paragraphs.isNotEmpty() && !timestamp.containsMatchIn(paragraphs.first())) paragraphs.removeAt(0)
        } else {
            while (paragraphs.isNotEmpty() && isChat(paragraphs.first(), footer = false)) paragraphs.removeAt(0)
        }
        while (paragraphs.isNotEmpty() && isChat(paragraphs.last(), footer = true)) paragraphs.removeAt(paragraphs.lastIndex)
        return paragraphs.joinToString("\n\n")
    }
}
