package dev.iris.app.data

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

// A message as one plain line, for the chat list, Home and notifications, and which replies
// deserve a notification. The same rules as the web app's text.ts and alert-text.ts.

private val TAG = Regex("^\\[(Deep research|Voice call)]\\s*")
private val FENCED = Regex("```[\\s\\S]*?(```|\\z)")
private val DETAILS = Regex("(^|\\n)[ \\t]*\\[details][ \\t]*(\\n[\\s\\S]*)?\\z")
private val LINK = Regex("!?\\[([^\\]\\n]+)]\\([^)\\s]*\\)")
private val BULLET = Regex("^\\s*(?:[-*+]|\\d+[.)])\\s+", RegexOption.MULTILINE)
private val UNDERSCORES = Regex("(^|\\s)_+(?=\\S)|(?<=\\S)_+(?=\\s|\\z)")
private val MARKS = Regex("[#*`>|]+")
private val SPACE = Regex("\\s+")

/** What the user reads first: no code, cards or folded details, no Markdown marks. */
fun plain(text: String, max: Int = 0): String {
    val line = text.replace(TAG, "")
        .replace(FENCED, " ")
        .replace(DETAILS, " ")
        .replace(LINK, "$1")
        .replace(BULLET, "")
        .replace(UNDERSCORES) { it.groupValues[1] }
        .replace(MARKS, "")
        .replace(SPACE, " ")
        .trim()
    return if (max > 0 && line.length > max) line.take(max - 1).trimEnd() + "…" else line
}

data class AlertText(val title: String, val body: String)

private val ALL_CLEAR = Regex("^[\\s`*.]*HEARTBEAT_OK[\\s`*.]*\\z", RegexOption.IGNORE_CASE)

/** A scheduled check that found nothing (the engine's routines::HEARTBEAT_OK). */
fun allClear(content: String) = ALL_CLEAR.containsMatchIn(content)

/** The question a reply ends on, if it does (ask_user). */
fun questionOf(m: Message): String? =
    m.rounds.lastOrNull()?.tools?.lastOrNull { it.name == "ask_user" }?.let { textArg(it.arguments, "question") }?.takeIf { it.isNotEmpty() }

/** One text value of a step's arguments ("" when it isn't there). */
fun textArg(arguments: String, key: String): String = runCatching {
    (irisJson.parseToJsonElement(arguments.ifEmpty { "{}" }).jsonObject[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
}.getOrNull().orEmpty()

/** The note before a morning brief (the engine's brief::NAME). */
fun isBrief(trigger: String) = trigger.startsWith("[Routine: Morning brief]")

/** What a finished reply's notification says; null when it deserves none. [trigger]: the message it answers. */
fun replyAlert(name: String, m: Message, trigger: String = ""): AlertText? {
    // Work Iris handed to another agent stays quiet: she reports it herself.
    if (m.role != "assistant" || trigger.startsWith(Prefixes.TASK)) return null
    if (m.status == "error") return AlertText("$name couldn't finish", plain(m.error.orEmpty(), 160))
    if (m.status != "complete" || allClear(m.content)) return null
    questionOf(m)?.let { return AlertText("$name has a question", plain(it, 180)) }
    // The answer, not its remarks between steps (like the engine's previews).
    val answer = m.rounds.firstOrNull { it.content.isNotBlank() && it.tools.isEmpty() }?.content ?: m.content
    return AlertText(if (isBrief(trigger)) "Your morning brief" else "$name is done", plain(answer, 180).ifEmpty { "Open the chat to see it." })
}

fun approvalAlert(name: String, a: PendingApproval) =
    AlertText("$name needs your OK", plain(textArg(a.arguments, "purpose").ifEmpty { a.summary }, 180))

/** What was held back in the quiet hours, as one notification. */
fun heldAlert(held: List<AlertText>): AlertText? {
    if (held.size < 2) return held.firstOrNull()
    val lines = held.takeLast(4).map { "${it.title}: ${plain(it.body, 60)}" } + listOfNotNull("and ${held.size - 4} more".takeIf { held.size > 4 })
    return AlertText("${held.size} things came in while it was quiet", lines.joinToString("\n"))
}
