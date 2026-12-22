package dev.iris.app.data

// How a reply's text flows onto the screen while it is being written (the web app's flow.ts).

/**
 * Splits waiting text into what to show now and what waits: about a third of it, up to the end
 * of a word. Little waiting: a few letters at a time. A burst: quickly, but not at once.
 */
fun nextWords(waiting: String, all: Boolean = false): Pair<String, String> {
    var n = maxOf(12, (waiting.length + 2) / 3)
    if (all || n >= waiting.length) return waiting to ""
    val space = waiting.substring(n, minOf(waiting.length, n + 24)).indexOfFirst { it.isWhitespace() }
    if (space >= 0) n += space + 1
    // Never half of an emoji.
    else if (waiting[n - 1].isHighSurrogate()) n++
    return waiting.substring(0, n) to waiting.substring(n)
}

private val CODE_BLOCK = Regex("^\\s{0,3}(`{3,}|~{3,})|^( {4}|\\t)")
private val TABLE_HEAD = Regex("^\\s*\\|[^\\n]*(\\n[\\s|:-]*)?\\z")
private val LINK_TARGET = Regex("!?\\[([^\\]\\n]*)]\\([^)\\s]*\\z")
private val LINK_TEXT = Regex("!?\\[([^\\]\\n]{0,120})\\z")
private val TASK_BOX = Regex("^[ xX]?\\z")
private val LONE_MARK = Regex("(^|[\\s(])(\\*{1,3}|~~|_{1,2})\\z")
private val INLINE_CODE = Regex("`[^`\\n]*`")

/**
 * The last piece of a reply still being written, made whole: bold, code and links that haven't
 * been closed yet would show their raw marks for a moment.
 */
fun mend(block: String): String {
    if (CODE_BLOCK.containsMatchIn(block)) return block
    // The first lines of a table, before it can be told it is one.
    if (TABLE_HEAD.containsMatchIn(block)) return ""
    var s = block.replace(LINK_TARGET, "$1")
        .replace(LINK_TEXT) { if (TASK_BOX.containsMatchIn(it.groupValues[1])) "" else it.groupValues[1] }
    val line = s.substringAfterLast('\n')
    if (line.count { it == '`' } % 2 == 1) return if (s.endsWith('`')) s.dropLast(1) else "$s`"
    // A mark with nothing after it yet.
    s = s.replace(LONE_MARK, "$1")
    if (s.replace(INLINE_CODE, "").windowed2("**") % 2 == 1) s = if (s.endsWith('*') && !s.endsWith("**")) "$s*" else s.trimEnd() + "**"
    return s
}

/** How often [mark] is in the text, not counting overlaps. */
private fun String.windowed2(mark: String): Int {
    var n = 0
    var i = indexOf(mark)
    while (i >= 0) { n++; i = indexOf(mark, i + mark.length) }
    return n
}

/**
 * Where a reply still being written can be cut in two: everything before is finished (its blocks
 * never change again, so they aren't read and drawn anew for every word), the rest is still growing.
 */
fun settled(text: String): Int {
    var cut = 0
    var fence: String? = null
    var blank = false
    var i = 0
    while (i < text.length) {
        val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
        val line = text.substring(i, end).trimStart()
        if (fence != null) {
            if (line.startsWith(fence)) fence = null
        } else {
            // After an empty line, something that isn't indented starts a new block.
            if (blank && line.isNotEmpty() && !text[i].isWhitespace()) cut = i
            if (line.startsWith("```") || line.startsWith("~~~")) fence = line.take(3)
        }
        blank = line.isEmpty() && fence == null
        i = end + 1
    }
    return cut
}
