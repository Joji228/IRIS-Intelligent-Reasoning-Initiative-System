package dev.iris.app.data

/**
 * An agent's reply may have a line that is exactly `[details]`. Everything before it is what
 * matters (and what a call says aloud); everything after it is folded away in the chat (numbers,
 * tables, sources, code). Matches the engine's report rule and voice instructions in chat.rs.
 */
data class ReplyParts(val spoken: String, val details: String?)

private val DETAILS_LINE = Regex("^[ \\t]*\\[details][ \\t]*$", RegexOption.MULTILINE)

/** Agents sometimes close it, like an HTML tag. */
private val CLOSING_LINE = Regex("^[ \\t]*\\[/details][ \\t]*$\\n?", RegexOption.MULTILINE)

fun splitDetails(text: String): ReplyParts {
    // (Nearly every reply has none: don't run a search over each one.)
    val m = (if (text.contains("[details]")) DETAILS_LINE.find(text) else null) ?: return ReplyParts(text, null)
    return ReplyParts(
        text.substring(0, m.range.first).trimEnd(),
        text.substring(m.range.last + 1).replace(CLOSING_LINE, "").trim(),
    )
}

/** What Copy puts on the clipboard: the words, without the `[details]` marks. */
fun copyText(text: String): String {
    val parts = splitDetails(text)
    return if (parts.details == null) text else listOf(parts.spoken, parts.details).filter { it.isNotEmpty() }.joinToString("\n\n")
}
