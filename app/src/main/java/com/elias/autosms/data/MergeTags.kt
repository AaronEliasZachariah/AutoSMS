package com.elias.autosms.data

/** `{name}` merge tag: replaced per recipient with their first name. */
object MergeTags {

    const val NAME_TAG = "{name}"
    // Both braces must be escaped: Android's ICU regex engine rejects an unescaped `}`
    // (PatternSyntaxException), even though the desktop JVM accepts it.
    internal const val NAME_TAG_PATTERN = """\{name\}"""
    private val tagRegex = Regex(NAME_TAG_PATTERN, RegexOption.IGNORE_CASE)

    fun hasTags(message: String): Boolean = tagRegex.containsMatchIn(message)

    /**
     * First name of [fullName], or "" when there isn't one (blank, or it is just a phone
     * number because the person was added by number).
     */
    fun firstName(fullName: String?): String {
        val trimmed = fullName?.trim().orEmpty()
        if (trimmed.none { it.isLetter() }) return ""
        return trimmed.split(Regex("\\s+")).first()
    }

    /**
     * Replaces `{name}` with the recipient's first name. When there is no name the tag is
     * dropped and the leftover spacing is tidied ("Hi {name}, hello" -> "Hi, hello").
     * Messages without the tag are returned untouched.
     */
    fun apply(message: String, recipientName: String?): String {
        if (!hasTags(message)) return message
        val first = firstName(recipientName)
        val replaced = tagRegex.replace(message) { first }
        if (first.isNotEmpty()) return replaced
        return replaced
                .replace(Regex("[ \\t]+([,.!?;:])"), "$1")
                .replace(Regex("[ \\t]{2,}"), " ")
                .lines().joinToString("\n") { it.trim() }
                .trim()
    }
}
