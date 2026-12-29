package dev.iris.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.ApiException
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.MemoryEntry
import dev.iris.app.data.MemoryPage
import dev.iris.app.data.ToolStep
import dev.iris.app.data.learned
import kotlinx.coroutines.launch

// What agents remember, the same as the desktop's MemoryList.svelte and LearnedCard.svelte.

/** Fact by fact, with where each came from. [target]: "user" (shared by all agents) or an agent's id. */
@Composable
fun MemoryList(vm: IrisViewModel, target: String, empty: String, placeholder: String) {
    val scope = rememberCoroutineScope()
    var page by remember(target) { mutableStateOf<MemoryPage?>(null) }
    var old by remember { mutableStateOf(false) }
    // The entry being reworded; "" while adding one.
    var editing by remember(target) { mutableStateOf<String?>(null) }
    var text by remember(target) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // Again whenever something was learned, forgotten or undone.
    LaunchedEffect(target, vm.changesVersion) {
        vm.quiet { memoryPage(target) }.onSuccess { page = it }.onFailure { if (it is ApiException && it.status == 404) old = true }
    }
    fun save(was: String, now: String) {
        if (busy) return
        busy = true
        scope.launch {
            vm.attempt { editMemory(target, was, now.trim()) }?.let {
                page = it
                editing = null
                if (now.isBlank()) vm.showToast("Forgotten")
            }
            busy = false
        }
    }

    @Composable
    fun Editor(was: String) {
        TextArea(text, { text = it }, placeholder, minHeight = 60)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button("Save", { save(was, text) }, enabled = text.isNotBlank(), busy = busy)
            Button("Cancel", { editing = null }, primary = false)
        }
    }

    val p = page
    if (old) return Hint("Update I.R.I.S. on the server to see this here.")
    if (p == null) return Hint("Loading…")
    if (p.entries.isEmpty() && editing == null) Hint(empty)
    p.entries.forEachIndexed { i, e ->
        if (i > 0) Divider()
        if (editing == e.text) Editor(e.text)
        else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SelectionContainer { Txt(e.text, 14.5.sp, C.text, lineHeight = 20.sp) }
                Txt(from(vm, e), 12.5.sp, C.faint)
                if (e.messageId.isNotEmpty() && vm.agent(e.agentId) != null) Txt(
                    "Open the chat", 12.5.sp, C.accentHi, FontWeight.Medium,
                    Modifier.press { vm.openMessage(e.agentId, e.messageId) }.heightIn(min = 36.dp).padding(vertical = 8.dp),
                )
            }
            IconButton(Lucide.Pencil, { text = e.text; editing = e.text }, size = 17.dp, label = "Reword: ${e.text}")
            IconButton(Lucide.Trash, { save(e.text, "") }, size = 17.dp, label = "Forget: ${e.text}", enabled = !busy)
        }
    }
    if (editing == "") Editor("")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Txt("${p.used} of ${p.limit} characters", 12.sp, C.faint, modifier = Modifier.weight(1f))
        if (editing != "") Button("Add", { text = ""; editing = "" }, primary = false)
    }
    if (p.forgotten > 0) {
        val (stay, them) = if (p.forgotten == 1) "1 forgotten fact stays" to "it" else "${p.forgotten} forgotten facts stay" to "them"
        Hint("$stay forgotten: agents can't save $them again unless you ask.")
        Txt("Let agents learn $them again", 13.sp, C.accentHi, FontWeight.Medium, Modifier.press { scope.launch { vm.attempt { clearForgotten() } } }.heightIn(min = 44.dp).padding(vertical = 12.dp))
    }
}

private fun from(vm: IrisViewModel, e: MemoryEntry) = listOfNotNull(
    if (e.agentId.isNotEmpty()) vm.agent(e.agentId)?.name ?: "removed agent" else if (e.edited) "You" else null,
    e.at?.let { relativeTime(it) } ?: "saved before dates were kept",
    "reworded by you".takeIf { e.edited && e.agentId.isNotEmpty() },
).joinToString(" · ")

/** Under a reply: what the agent just saved to memory (or took out), with Undo. */
@Composable
fun LearnedCard(vm: IrisViewModel, step: ToolStep, name: String, live: Boolean) {
    val (verb, what) = remember(step.arguments, step.summary) { learned(step) }
    Row(
        Modifier.background(C.surface, RoundedCornerShape(Radius.md)).border(1.dp, C.line, RoundedCornerShape(Radius.md)).padding(start = 12.dp, end = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Lucide.Brain, C.accentHi, 15.dp)
        SelectionContainer(Modifier.weight(1f, fill = false).padding(vertical = 9.dp)) {
            BasicText(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = if (step.undone) C.faint else C.text)) { append("$name $verb: ") }
                    withStyle(SpanStyle(textDecoration = if (step.undone) TextDecoration.LineThrough else null)) { append(what) }
                },
                style = style(13.sp, if (step.undone) C.faint else C.muted, lineHeight = 18.sp),
            )
        }
        if (!live) UndoButton(vm, step.changeId!!, step.undone)
    }
}
