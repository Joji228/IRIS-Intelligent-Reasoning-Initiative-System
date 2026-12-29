package dev.iris.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.NOT_SHOWN
import dev.iris.app.data.PlanStep
import dev.iris.app.data.Round
import dev.iris.app.data.ToolStep
import dev.iris.app.data.askedFor
import dev.iris.app.data.noteOf
import dev.iris.app.data.stepTitle
import dev.iris.app.data.textArg
import dev.iris.app.data.thought
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// What an agent does on its way to an answer: its thoughts, its plan and its steps, each one
// quiet line in the chat until you want to see more.

/** Each thought stays at least this long, so the line can be read. */
private const val HOLD = 1400L

/**
 * The model's thoughts. Usually one line: the sentence it is at, or was last at. With Settings →
 * Look & chat → "Show full thinking", all of them, foldable.
 */
@Composable
fun Thinking(vm: IrisViewModel, text: String, live: Boolean) {
    if (vm.fullThinking) {
        if (text.isBlank() && !live) return
        var open by rememberSaveable { mutableStateOf(true) }
        Column {
            FoldLine(open, { open = !open }) {
                Icon(Lucide.Sparkles, if (live) C.accentHi else C.faint, 14.dp)
                if (live) Shimmer("Thinking…", 13.5.sp) else Txt("Thoughts", 13.5.sp, C.muted)
            }
            Fold(open) { Indented { SelectionContainer { Txt(text.trim(), 13.sp, C.muted, lineHeight = 20.sp) } } }
        }
        return
    }
    val latest by rememberUpdatedState(text)
    var line by remember { mutableStateOf(thought(text, live)) }
    LaunchedEffect(live) {
        if (!live) line = thought(latest)
        while (live) {
            delay(if (line.isEmpty()) 250 else HOLD)
            thought(latest, live = true).takeIf { it.isNotEmpty() }?.let { line = it }
        }
    }
    if (line.isEmpty() && !live) return
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Lucide.Sparkles, if (live) C.accentHi else C.faint, 14.dp)
        if (live) AnimatedContent(line, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) }, label = "thought") {
            Shimmer(it.ifEmpty { "Thinking…" }, 13.5.sp, FontWeight.Normal)
        } else Txt(line, 13.5.sp, C.faint, maxLines = 1)
    }
}

/** The agent's to-do list for a longer job, ticked off as it goes; folded once the reply is over. */
@Composable
fun PlanCard(plan: List<PlanStep>, live: Boolean) {
    var chosen by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val open = chosen ?: live
    val done = plan.count { it.status == "done" || it.status == "skipped" }
    Column {
        FoldLine(open, { chosen = !open }) {
            Icon(Lucide.ListChecks, if (live) C.accentHi else C.faint, 16.dp)
            Txt("Plan", 13.5.sp, if (live) C.text else C.muted, FontWeight.Medium)
            Txt("$done of ${plan.size} done", 13.sp, C.faint)
        }
        Fold(open) {
            Indented {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in plan) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.padding(top = 3.dp)) {
                            when {
                                s.status == "done" -> Icon(Lucide.Check, C.success, 15.dp)
                                s.status == "skipped" -> Icon(Lucide.CircleSlash, C.faint, 15.dp)
                                s.status == "doing" && live -> Spinner(15.dp)
                                else -> Icon(Lucide.Circle, C.faint, 15.dp)
                            }
                        }
                        val color = when (s.status) { "doing" -> C.text; "todo" -> C.muted; else -> C.faint }
                        BasicText(
                            s.step, Modifier.weight(1f),
                            style(14.sp, color, lineHeight = 20.sp).let { if (s.status == "skipped") it.copy(textDecoration = TextDecoration.LineThrough) else it },
                        )
                    }
                }
            }
        }
    }
}

private fun toolIcon(name: String) = when (name) {
    "web_search" -> Lucide.Search
    "web_fetch" -> Lucide.Globe
    "get_time" -> Lucide.Clock
    "list_files", "read_file", "write_file", "edit_file", "search_files" -> Lucide.FileText
    "run_command", "check_command" -> Lucide.Terminal
    "list_agents", "create_agent", "dismiss_agent", "check_task" -> Lucide.Users
    "delegate_task" -> Lucide.Send
    else -> Lucide.Wrench
}

fun args(arguments: String): JsonObject? = runCatching { Json.parseToJsonElement(arguments.ifEmpty { "{}" }).jsonObject }.getOrNull()

/** One step: what it was for. A tap shows the command or input in full, and what came back. */
@Composable
private fun StepLine(vm: IrisViewModel, messageId: String, step: ToolStep, startOpen: Boolean) {
    var open by rememberSaveable { mutableStateOf(startOpen) }
    val bad = step.status == "error" || step.status == "denied"
    Column {
        FoldLine(open, { open = !open }, Modifier.fillMaxWidth()) {
            if (step.status == "running") Spinner(14.dp)
            else Icon(if (bad) Lucide.CircleAlert else toolIcon(step.name), if (bad) C.danger else C.faint, 14.dp)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val note = noteOf(step)
                Txt(stepTitle(step), 13.5.sp, C.muted, maxLines = 1, modifier = if (note.isEmpty()) Modifier.weight(1f) else Modifier)
                if (note.isNotEmpty()) Txt(note, 13.sp, C.faint, maxLines = 1, modifier = Modifier.weight(1f))
            }
            if (step.undone) Txt("undone", 12.sp, C.faint)
            val fin = step.finishedAt
            if (fin != null && step.startedAt > 0 && fin - step.startedAt > 950) Txt(took(fin - step.startedAt), 11.sp, C.faint)
        }
        Fold(open) {
            Column(Modifier.padding(start = 2.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val input = remember(step.arguments) { askedFor(step.arguments) }
                if (input.isNotBlank()) CodeBox((if (step.name == "run_command") "› " else "") + input, 200)
                step.changeId?.let { UndoButton(vm, it, step.undone) }
                step.autoApproved?.let { Txt("Ran without asking: $it", 12.sp, C.faint, lineHeight = 16.sp) }
                if (step.output.isNotBlank()) CodeBox(step.output, 280)
                if (step.output.contains(NOT_SHOWN)) Box(Modifier.heightIn(min = 40.dp).press { vm.loadWhole(messageId) }.padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                    Txt("Show all of it", 13.sp, C.accentHi, FontWeight.Medium)
                }
            }
        }
    }
}

private fun took(ms: Long) = if (ms < 60_000) "${(ms + 500) / 1000}s" else "${ms / 60_000}m ${ms % 60_000 / 1000}s"

@Composable
fun CodeBox(text: String, maxHeight: Int) {
    SelectionContainer {
        Txt(
            text, 12.sp, C.muted, mono = true, lineHeight = 18.sp,
            modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight.dp)
                .background(C.code, RoundedCornerShape(Radius.sm))
                .verticalScroll(rememberScrollState()).padding(10.dp),
        )
    }
}

/** Step names in words, for the work card's tally. */
private val WORK_KINDS = mapOf(
    "run_command" to ("command" to "commands"),
    "write_file" to ("file written" to "files written"),
    "code_write" to ("file written" to "files written"),
    "code_edit" to ("edit" to "edits"),
    "edit_file" to ("edit" to "edits"),
    "search_files" to ("file search" to "file searches"),
    "check_command" to ("command check" to "command checks"),
    "request_tools" to ("tool request" to "tool requests"),
    "read_file" to ("file read" to "files read"),
    "code_read" to ("file read" to "files read"),
    "list_files" to ("folder listed" to "folders listed"),
    "web_search" to ("search" to "searches"),
    "web_fetch" to ("page read" to "pages read"),
    "browser_open" to ("page opened" to "pages opened"),
    "browser_read" to ("page read" to "pages read"),
    "search_chats" to ("chat search" to "chat searches"),
    "system_status" to ("health check" to "health checks"),
    "app_updates" to ("update check" to "update checks"),
    "windows_updates" to ("update check" to "update checks"),
    "search_apps" to ("app search" to "app searches"),
    "update_apps" to ("install" to "installs"),
    "install_app" to ("install" to "installs"),
    "uninstall_app" to ("removal" to "removals"),
    "power" to ("power action" to "power actions"),
    "memory" to ("memory note" to "memory notes"),
    "view_image" to ("image viewed" to "images viewed"),
    "browser_click" to ("click" to "clicks"),
    "browser_type" to ("entry typed" to "entries typed"),
    "get_settings" to ("settings look" to "settings looks"),
    "change_setting" to ("setting changed" to "settings changed"),
    "about_iris" to ("guide lookup" to "guide lookups"),
    "check_task" to ("task check" to "task checks"),
)

/** An agent's behind-the-scenes work (or Iris's team) as one line with a live status. */
@Composable
fun WorkCard(vm: IrisViewModel, messageId: String, rounds: List<Round>, live: Boolean) {
    // Folded, unless all of the thinking is to be seen: it is in here, between the steps.
    var picked by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val open = picked ?: vm.fullThinking
    val steps = remember(rounds) { rounds.flatMap { it.tools } }
    // The agents put to work, in order, as they exist now (one-offs may be gone).
    val names = remember(rounds) {
        steps.map { if (it.name == "delegate_task") textArg(it.arguments, "agent") else if (it.name == "create_agent") textArg(it.arguments, "name") else "" }
            .filter(String::isNotEmpty).distinctBy { it.lowercase() }
    }
    val helpers = names.map { name -> name to vm.agents.firstOrNull { it.name.equals(name, true) } }
    val waitingOn = helpers.firstOrNull { (_, a) -> a != null && vm.isWaiting(a.id) }
    val workingOn = helpers.firstOrNull { (_, a) -> a != null && vm.isWorking(a.id) }
    val lastStep = steps.last()
    val active = live || waitingOn != null || workingOn != null
    val asking = steps.any { it.status == "awaiting_approval" }
    val failed = steps.count { it.status == "error" || it.status == "denied" }
    val title = when {
        helpers.isNotEmpty() ->
            "${names.joinToString(", ")} ${if (active) (if (helpers.size > 1) "are" else "is") + " on it" else if (helpers.size > 1) "helped" else "helped out"}"
        active || steps.size == 1 -> stepTitle(lastStep)
        else -> "Worked through ${steps.size} steps"
    }
    val status = when {
        waitingOn != null -> "${waitingOn.first} needs your OK"
        workingOn != null -> "${workingOn.first}: ${vm.statusLine(workingOn.second!!.id)}"
        live && helpers.isNotEmpty() -> stepTitle(lastStep)
        live -> listOf(if (steps.size > 1) "step ${steps.size}" else "", noteOf(lastStep)).filter(String::isNotEmpty).joinToString(" · ")
        helpers.isNotEmpty() -> "${steps.size} ${if (steps.size == 1) "step" else "steps"}"
        // One step: its real outcome (a "task was stopped" summary shouldn't read "Done").
        steps.size == 1 -> if (lastStep.name == "run_command") noteOf(lastStep) else when (lastStep.status) {
            "error" -> "failed"
            "denied" -> "not allowed"
            "cancelled" -> "stopped"
            else -> ""
        }
        // What the steps were, in words: "9 commands, 1 file written, 2 searches".
        else -> steps.groupBy { WORK_KINDS[it.name] ?: ("other step" to "other steps") }
            .entries.joinToString(", ") { (kind, list) -> "${list.size} ${if (list.size == 1) kind.first else kind.second}" } +
            if (failed > 0) " · $failed failed" else ""
    }
    Column {
        FoldLine(open, { picked = !open }, Modifier.fillMaxWidth()) {
            when {
                helpers.any { it.second != null } -> Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                    for ((_, a) in helpers.filter { it.second != null }.take(3)) {
                        Orb(a, 22.dp, working = vm.isWorking(a!!.id), waiting = vm.isWaiting(a.id), still = !active)
                    }
                }
                asking -> Icon(Lucide.ShieldAlert, C.warn, 15.dp)
                active -> Spinner(15.dp)
                failed > 0 && steps.size == 1 -> Icon(Lucide.CircleAlert, C.danger, 15.dp)
                else -> Icon(if (helpers.isNotEmpty()) Lucide.Users else Lucide.Wrench, C.faint, 15.dp)
            }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(
                    title, 13.5.sp, if (active) C.text else C.muted, FontWeight.Medium, maxLines = 1,
                    modifier = if (status.isEmpty()) Modifier.weight(1f) else Modifier.widthIn(max = with(LocalDensity.current) { 210.sp.toDp() }),
                )
                if (status.isNotEmpty()) {
                    if (active && waitingOn == null && !asking) Shimmer(status, 13.sp, FontWeight.Normal, Modifier.weight(1f))
                    else Txt(status, 13.sp, if (waitingOn != null) C.warn else C.faint, maxLines = 1, modifier = Modifier.weight(1f))
                }
            }
        }
        Fold(open) {
            Indented {
                Column {
                    rounds.forEachIndexed { i, round ->
                        if (round.reasoning.isNotEmpty()) Thinking(vm, round.reasoning, live && i == rounds.size - 1 && round.content.isEmpty() && round.tools.isEmpty())
                        if (round.content.isNotEmpty()) Markdown(round.content, Modifier.padding(vertical = 4.dp), C.muted, 14f)
                        // (A step waiting for your OK is asked about above the message box.)
                        for (step in round.tools) if (step.status != "awaiting_approval") StepLine(vm, messageId, step, startOpen = steps.size == 1)
                    }
                }
            }
        }
    }
}
