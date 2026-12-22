package dev.iris.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.plain
import kotlinx.coroutines.delay

/** Looks for words in every agent's chat; a tap opens the message where it was said. */
@Composable
fun SearchScreen(vm: IrisViewModel) {
    val overlays = LocalOverlays.current
    val words = vm.searchWords
    val who = vm.searchIn
    val asked = "$who\n${words.trim()}"
    var failed by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (words.isEmpty()) runCatching { focus.requestFocus() } }
    LaunchedEffect(words.trim(), who) {
        val q = words.trim()
        failed = false
        if (q.length < 2) { vm.found = null; return@LaunchedEffect }
        // (Back from a message: what was found is still there.)
        if (vm.found?.first == asked) return@LaunchedEffect
        delay(220)
        val found = vm.quiet { searchChats(q, who) }
        failed = found.isFailure
        vm.found = if (failed) null else asked to found.getOrDefault(emptyList())
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Lucide.ChevronLeft, { vm.back() }, C.muted, 24.dp)
            BasicTextField(
                value = words,
                onValueChange = { vm.searchWords = it },
                singleLine = true,
                textStyle = style(16.sp, C.text),
                cursorBrush = SolidColor(C.accentHi),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                modifier = Modifier.weight(1f).focusRequester(focus),
                decorationBox = { inner ->
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.CenterStart) {
                        if (words.isEmpty()) Txt("What was said about…", 16.sp, C.faint)
                        inner()
                    }
                },
            )
            if (words.isNotEmpty()) IconButton(Lucide.X, { vm.searchWords = "" }, C.muted, 18.dp, label = "Clear")
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))
        if (vm.agents.size > 1) Row(
            Modifier.fillMaxWidth().press {
                val options = listOf("" to "All agents") + vm.orderedAgents.map { it.id to it.name }
                overlays.picker("Search in", options, who) { vm.searchIn = it }
            }.heightIn(min = 48.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Txt("In", 13.5.sp, C.faint)
            Txt(vm.agent(who)?.name ?: "all agents", 13.5.sp, C.muted, FontWeight.Medium, maxLines = 1)
            Icon(Lucide.ChevronDown, C.faint, 14.dp)
        }
        val list = vm.found?.second
        if (list.isNullOrEmpty()) {
            Txt(
                when {
                    failed -> "Couldn't search right now. Try again in a moment."
                    words.trim().length < 2 -> "Searches every agent's chat, also the parts that were summarized."
                    list == null -> "Searching…"
                    else -> "Nothing found. Try other or fewer words."
                },
                14.sp, C.faint, lineHeight = 20.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            )
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            items(list, key = { it.messageId }) { hit ->
                Row(
                    Modifier.padding(horizontal = 8.dp).fillMaxWidth().press { keyboard?.hide(); vm.openMessage(hit.agentId, hit.messageId) }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Orb(vm.agent(hit.agentId), 34.dp, still = true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row {
                            Txt(if (hit.role == "user") "You to ${hit.agentName}" else hit.agentName, 13.5.sp, C.muted, FontWeight.Medium, Modifier.weight(1f), maxLines = 1)
                            Txt(listTime(hit.createdAt), 12.sp, C.faint, modifier = Modifier.padding(start = 8.dp))
                        }
                        BasicText(remember(hit.snippet) { marked(hit.snippet) }, style = style(14.5.sp, C.text, lineHeight = 20.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The found words («so») lit up. */
private fun marked(snippet: String): AnnotatedString = buildAnnotatedString {
    var rest = plain(snippet)
    while (true) {
        val a = rest.indexOf('«')
        val b = rest.indexOf('»', a + 1)
        if (a < 0 || b < 0) break
        append(rest.substring(0, a))
        withStyle(SpanStyle(color = C.accentHi, fontWeight = FontWeight.SemiBold)) { append(rest.substring(a + 1, b)) }
        rest = rest.substring(b + 1)
    }
    append(rest)
}
