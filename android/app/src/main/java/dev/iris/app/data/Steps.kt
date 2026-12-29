package dev.iris.app.data

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

// How an agent's steps and the engine's own messages read in the chat (the web app's steps.ts).

private val ENGINE = Regex("^\\[(I\\.R\\.I\\.S\\. |Routine:|Task from )")

/** A "user" message the engine or another agent wrote, not the user. */
fun fromEngine(content: String) = content.startsWith('[') && ENGINE.containsMatchIn(content)

/** [status]: todo, doing, done, skipped. */
data class PlanStep(val step: String, val status: String)

/** The agent's to-do list as it last wrote it (`update_plan`), if this reply has one. */
fun planOf(rounds: List<Round>): List<PlanStep>? {
    val last = rounds.asReversed().firstNotNullOfOrNull { r -> r.tools.lastOrNull { it.name == "update_plan" && it.status == "done" } } ?: return null
    return runCatching {
        irisJson.parseToJsonElement(last.arguments).jsonObject["steps"]!!.jsonArray.map {
            val s = it.jsonObject
            PlanStep(
                (s["step"] as? JsonPrimitive)?.content.orEmpty().trim(),
                when ((s["status"] as? JsonPrimitive)?.content) {
                    "doing", "in_progress" -> "doing"
                    "done", "completed" -> "done"
                    "skipped", "cancelled" -> "skipped"
                    else -> "todo"
                },
            )
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}

/** What an agent saved to its memory ("learned"), or took out ("forgot"), for the card under its reply. */
fun learned(step: ToolStep): Pair<String, String> {
    val args = runCatching { irisJson.parseToJsonElement(step.arguments).jsonObject }.getOrNull()
    fun arg(k: String) = (args?.get(k) as? JsonPrimitive)?.content
    val said = step.summary.substringAfter('“', "").substringBeforeLast('”', "")
    return if (arg("action") == "remove") "forgot" to said else "learned" to (arg("content")?.trim() ?: said)
}

/** The steps of a reply that changed a memory. */
fun memories(rounds: List<Round>) = rounds.flatMap { it.tools }.filter { it.name == "memory" && it.status == "done" && it.changeId != null }

/** Rounds that are an answer, not a remark between steps: no tools, only text. */
fun saidEarlier(rounds: List<Round>) = rounds.filter { it.content.isNotBlank() && it.tools.isEmpty() }

private val FENCED = Regex("```[\\s\\S]*?(```|\\z)")
private val SENTENCE = Regex("(?<=[.!?;:\\u037e])\\s+|\\n+")
private val LINE_START = Regex("^\\s*(?:[-*#>]+|\\d+[.)])\\s+")
private val WORD = Regex("\\p{L}{2}")

/**
 * One sentence of the model's thoughts: the last whole one, without Markdown. While they are
 * still coming in ([live]), nothing until there is a whole one.
 */
fun thought(text: String, live: Boolean = false): String {
    // (Only the end matters, and thoughts can be very long.)
    val parts = text.takeLast(4000).replace(FENCED, " ").split(SENTENCE)
        .map { it.replace(LINE_START, "").replace(Regex("[*_`]"), "").trim() }
        .filter { WORD.containsMatchIn(it) && !it.contains(NOT_SHOWN) }
    return parts.lastOrNull { it.length > 15 && it.last() in ".!?" } ?: if (live) "" else parts.lastOrNull().orEmpty()
}

/** In an output the engine shortened for the chat. */
const val NOT_SHOWN = "characters in the middle not shown"

/** What the agent says a command does, in a few words ("Checking free disk space"). */
fun purposeOf(arguments: String) = textArg(arguments, "purpose").removeSuffix(".").take(90)

/** What an approval would let through, in full: the command, or the tool's input. */
fun askedFor(arguments: String): String = runCatching {
    val v = irisJson.parseToJsonElement(arguments.ifEmpty { "{}" }).jsonObject
    (v["command"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: v.entries.joinToString("\n") { (k, x) -> "${k.replace('_', ' ')}: ${if (x is JsonPrimitive && x.isString) x.content else x.toString()}" }
}.getOrDefault(arguments)

/**
 * What an approval's card shows: a remark to read first, and what the step would do, in full.
 * The engine's [PendingApproval.detail] is the whole change for steps on I.R.I.S.'s own code; for
 * any other step it is a warning about it (private text that may be leaving), so what would be
 * sent has to stay in view.
 */
data class ToReview(val remark: String, val body: String, val isChange: Boolean)

fun toReview(a: PendingApproval): ToReview {
    val detail = a.detail.orEmpty().trim()
    val change = detail.isNotEmpty() && a.tool.startsWith("code_")
    return if (change) ToReview("", detail, true) else ToReview(detail, askedFor(a.arguments), false)
}

/**
 * [text] in pieces a list can show one by one: its lines, and very long lines cut in parts.
 * Nothing is left out. A change can have 200,000 characters: laid out as one text it freezes
 * the app for seconds.
 */
fun reviewLines(text: String, longest: Int = 1000): List<String> =
    text.split('\n').flatMap { if (it.length <= longest) listOf(it) else it.chunked(longest) }

/** A step in plain words. A command goes by what it is for; its text is only shown when opened. */
fun stepTitle(step: ToolStep): String {
    if (step.name != "run_command") return step.summary.ifEmpty { "Working…" }.removeSuffix(" · auto-approved")
    val purpose = purposeOf(step.arguments)
    return when (step.status) {
        "running" -> purpose.ifEmpty { "Running a command" }
        "done" -> purpose.ifEmpty { "Ran a command" }
        "awaiting_approval" -> "Wants to run a command"
        "error" -> "A command failed"
        "denied" -> "Command not allowed"
        "cancelled" -> "Command stopped"
        else -> "Ran a command"
    }
}

/** What goes dimmed next to a command's title: what it was for, if the title doesn't say so. */
fun noteOf(step: ToolStep): String {
    val purpose = if (step.name == "run_command") purposeOf(step.arguments) else ""
    return if (purpose == stepTitle(step)) "" else purpose
}

/** "X finished its task" says nothing new when the reply under it opens with that same step. */
fun repeatedBelow(message: Message, next: Message?) =
    message.role == "user" && message.content.startsWith(Prefixes.UPDATE) && next?.role == "assistant" &&
        next.rounds.any { r -> r.tools.any { it.name == "check_task" || it.name == "check_command" } }

/** Replies in a row from one agent, minutes apart, read as one. */
fun continues(message: Message, before: Message?) =
    message.role == "assistant" && before?.role == "assistant" && message.createdAt - before.createdAt < 5 * 60_000
