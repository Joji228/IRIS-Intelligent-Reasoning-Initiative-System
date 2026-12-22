package dev.iris.app.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.math.roundToInt
import kotlin.math.exp
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import dev.iris.app.data.splitDetails
import dev.iris.app.data.repeatedBelow
import dev.iris.app.data.fromEngine
import dev.iris.app.data.continues
import dev.iris.app.data.Message
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.composed
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.activity.compose.BackHandler
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import dev.iris.app.data.Upload
import dev.iris.app.data.Uploads
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.Agent
import dev.iris.app.data.Conn
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.Prefixes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put

@Composable
fun ChatScreen(vm: IrisViewModel, agent: Agent) {
    val threadId = vm.thread?.id
    val running = vm.isRunning(threadId)
    var draft by rememberSaveable(agent.id) { mutableStateOf(vm.drafts[agent.id].orEmpty()) }
    // The message being changed, and what was in the box before.
    var editing by remember(agent.id) { mutableStateOf<Message?>(null) }
    var kept by remember(agent.id) { mutableStateOf("") }
    fun stopEditing() {
        editing = null
        draft = kept
    }
    // Something came after it in the meantime: too late to change it.
    LaunchedEffect(editing?.id, vm.messages.size) {
        val e = editing ?: return@LaunchedEffect
        if (vm.messages.none { it.id == e.id } || vm.messages.any { it.role == "user" && it.id > e.id }) stopEditing()
    }
    BackHandler(editing != null) { stopEditing() }
    // Half a message is still there when you come back.
    DisposableEffect(agent.id) {
        onDispose {
            val left = if (editing != null) kept else draft
            if (left.isBlank()) vm.drafts.remove(agent.id) else vm.drafts[agent.id] = left
        }
    }
    KeepVisuals()

    Column(Modifier.fillMaxSize()) {
        Header(vm, agent)
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))

        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            // Visual cards in replies can answer for the user (a tapped choice, a filled form).
            val send = remember(agent.id) { { text: String -> vm.agent(agent.id)?.let { vm.send(it, text) }; Unit } }
            CompositionLocalProvider(LocalVisualSend provides send) {
                Messages(vm, agent, fill = { draft = it }, onEdit = { m ->
                    if (editing == null) kept = draft
                    editing = m
                    draft = m.content.removePrefix(Prefixes.RESEARCH).trim()
                })
            }
        }

        // Queue: messages waiting for a busy agent.
        val queue = threadId?.let { vm.queues[it] }.orEmpty()
        AnimatedVisibility(threadId != null && queue.isNotEmpty(), enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(
                Modifier.padding(horizontal = 10.dp).padding(bottom = 6.dp).fillMaxWidth()
                    .background(C.surface, RoundedCornerShape(Radius.md))
                    .heightIn(max = 190.dp)
                    .verticalScroll(rememberScrollState()).padding(start = 14.dp, top = 8.dp, bottom = 4.dp),
            ) {
                Txt(if (running) "Sends when ${agent.name} is done" else "Sending…", 12.sp, C.faint)
                for (q in queue) Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(q.content.ifEmpty { "Files" }, 14.sp, C.text, maxLines = 1, modifier = Modifier.weight(1f))
                    Box(Modifier.heightIn(min = 48.dp).press { threadId?.let { vm.steerQueued(it, q.id) } }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                        Txt("Send now", 13.sp, C.accentHi, FontWeight.Medium)
                    }
                    IconButton(Lucide.X, { threadId?.let { vm.removeQueued(it, q.id) } }, size = 16.dp, label = "Remove from the queue")
                }
            }
        }

        // Older messages being summarized (on its own at the limit, or because you asked).
        val note = threadId?.let { vm.compacting[it] }
        AnimatedVisibility(note != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp).heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (note?.active != false) {
                    Spinner(14.dp)
                    Shimmer("Summarizing older messages…", 13.5.sp, FontWeight.Normal, Modifier.weight(1f))
                    if (running) Box(Modifier.heightIn(min = 40.dp).press { vm.stop() }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { Txt("Stop", 13.5.sp, C.text, FontWeight.Medium) }
                } else {
                    Icon(Lucide.Archive, C.faint, 14.dp)
                    Txt("${note.summarized} older ${if (note.summarized == 1) "message" else "messages"} summarized", 13.5.sp, C.faint)
                }
            }
        }

        ApprovalDock(vm, agent.id)
        Composer(vm, agent, draft, { draft = it }, running, enabled = vm.conn == Conn.Online, editing = editing, onStopEditing = ::stopEditing)
    }
}

@Composable
private fun Header(vm: IrisViewModel, agent: Agent) {
    val working = vm.isWorking(agent.id)
    val waiting = vm.isWaiting(agent.id)
    LaunchedEffect(vm.conn == Conn.Online) { if (vm.conn == Conn.Online && vm.compaction == null) vm.loadModelSettings() }
    // Who you're talking to and what they're doing; what's left at the provider; call; one menu.
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Lucide.ChevronLeft, { vm.back() }, C.muted, 24.dp)
        AgentOrb(vm, agent, 32.dp, poke = true)
        Column(Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) {
            Txt(agent.name, 16.sp, C.text, FontWeight.SemiBold, maxLines = 1)
            AnimatedContent(
                when { waiting -> 1; working -> 2; else -> 0 },
                transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
                label = "status",
            ) { s ->
                when (s) {
                    1 -> Txt("Needs your OK", 13.sp, C.warn, FontWeight.Medium, maxLines = 1)
                    2 -> Shimmer(vm.statusLine(agent.id), 13.sp, FontWeight.Normal)
                    else -> Txt(agent.description.ifEmpty { "Ready" }, 13.sp, C.faint, maxLines = 1)
                }
            }
        }
        CreditBadge(vm)
        CallButton(vm, agent)
        ChatMenuButton(vm, agent)
    }
}

/**
 * Text that comes in makes a message taller line by line, and each line would push the whole
 * chat up with a jerk. This lets the message take its new height over a few frames instead.
 */
private class Growth {
    /** Something is being unfolded: that has its own motion. */
    var held = false
}

private fun Modifier.growSmoothly(growth: Growth, on: Boolean, fresh: Boolean): Modifier = composed {
    val scope = rememberCoroutineScope()
    val frame = remember { mutableIntStateOf(0) }
    val state = remember { floatArrayOf(if (fresh) 0f else -1f, 0f) } // [height, how much of it is still to come]
    var running by remember { mutableStateOf(false) }
    val still = LocalOrbClock.current.still
    clipToBounds().layout { m, c ->
        frame.intValue
        val p = m.measure(c)
        val d = p.height - state[0]
        if (state[0] >= 0 && d > 0 && on && !still && !growth.held) {
            // (A whole card at once: most of it is there right away.)
            state[1] = (state[1] + d).coerceAtMost(420f)
            if (!running) {
                running = true
                scope.launch {
                    try {
                        var last = withFrameNanos { it }
                        while (state[1] > 0.5f) {
                            // (60 times a second is smooth; at 120 Hz every other frame rests.)
                            delay(9)
                            withFrameNanos { now ->
                                state[1] *= exp(-(now - last) / 70e6f)
                                last = now
                                frame.intValue++
                            }
                        }
                    } finally {
                        state[1] = 0f
                        frame.intValue++
                        running = false
                    }
                }
            }
        }
        state[0] = p.height.toFloat()
        layout(p.width, (p.height - state[1].roundToInt()).coerceAtLeast(0)) { p.place(0, 0) }
    }
}

@Composable
private fun BoxScope.Messages(vm: IrisViewModel, agent: Agent, fill: (String) -> Unit, onEdit: (Message) -> Unit) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val messages = vm.messages
    // Newest first in a reversed list: the view stays on the latest text while it streams in,
    // and stays put once the user scrolls up to read.
    val away by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 200 } }

    // Sending a message always brings the view back down.
    val lastUserId = messages.lastOrNull { it.role == "user" }?.id
    LaunchedEffect(lastUserId) { if (lastUserId != null && vm.jumpTo == null) list.animateScrollToItem(0) }

    // Reading the latest: what comes in under it is followed (a list holds on to what it shows).
    val newestId = messages.lastOrNull()?.id
    val seenNewest = remember { arrayOf(newestId) }
    SideEffect {
        if (seenNewest[0] != newestId) {
            seenNewest[0] = newestId
            Snapshot.withoutReadObservation { if (!away && !list.isScrollInProgress) list.requestScrollToItem(0) }
        }
    }

    // Older messages load as you get near them.
    LaunchedEffect(list, vm.thread?.id) {
        // (Not looking at whether it's loading: loading would then call itself off.)
        fun near() = vm.older > 0 && (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= vm.messages.size - 8
        snapshotFlow { near() }.collect { if (it) while (near()) { if (vm.loadOlder()) withFrameNanos { } else delay(3000) } }
    }
    // Their text is worked out ahead, off the main thread, so scrolling to them is smooth.
    LaunchedEffect(vm.thread?.id, messages.firstOrNull()?.id) {
        val texts = messages.asReversed().filter { it.status != "streaming" }.flatMap { m -> m.rounds.map { it.content }.ifEmpty { listOf(m.content) } }
        withContext(Dispatchers.Default) {
            for (t in texts) splitDetails(t).let { p -> warmMarkdown(p.spoken); p.details?.let(::warmMarkdown) }
        }
    }
    // Picked in the search: go there and light it up for a moment.
    var flash by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(vm.jumpTo) {
        val id = vm.jumpTo ?: return@LaunchedEffect
        val i = messages.indexOfFirst { it.id == id }
        if (i >= 0) {
            withTimeoutOrNull(1000) { snapshotFlow { list.layoutInfo.totalItemsCount }.first { it >= messages.size } }
            list.scrollToItem(messages.size - 1 - i, -list.layoutInfo.viewportSize.height / 3)
            flash = id
        }
        vm.jumpTo = null
    }
    LaunchedEffect(flash) { if (flash != null) { delay(1600); flash = null } }

    val growth = remember { Growth() }
    val stayPut = remember(list) {
        { px: Int ->
            growth.held = true
            list.dispatchRawDelta(px.toFloat())
            growth.held = false
        }
    }

    when {
        messages.isEmpty() && (vm.loadingThread || vm.thread == null) -> ChatSkeleton()
        messages.isEmpty() -> EmptyChat(vm, agent, fill)
        else -> {
            val summaryUntil = vm.thread?.summaryUntil ?: 0
            val firstKept = if (summaryUntil > 0 && vm.thread?.summary?.isNotEmpty() == true) messages.indexOfFirst { it.createdAt > summaryUntil } else -1
            val editable = messages.lastOrNull { it.role == "user" }?.takeIf {
                vm.canEditMessages && agent.role != "new" && !fromEngine(it.content) && !it.content.startsWith(Prefixes.VOICE) &&
                    vm.queues[it.threadId].isNullOrEmpty() && it.createdAt > summaryUntil
            }?.id
            CompositionLocalProvider(LocalStayPut provides stayPut) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = list,
                    reverseLayout = true,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                ) {
                    val n = messages.size
                    itemsIndexed(messages.asReversed(), key = { _, m -> m.id }, contentType = { _, m -> m.role }) { r, m ->
                        val i = n - 1 - r
                        val before = messages.getOrNull(i - 1)
                        val newest = r == 0
                        val fresh = remember(m.id) { System.currentTimeMillis() - m.createdAt < 5000 }
                        val newDay = remember(before?.createdAt, m.createdAt) { before == null && vm.older == 0 || before != null && startOfDay(before.createdAt) != startOfDay(m.createdAt) }
                        val lit by animateColorAsState(if (flash == m.id) C.accentSoft else Color.Transparent, tween(400), label = "found")
                        // "X finished its task" says nothing new when the reply under it opens with that.
                        if (repeatedBelow(m, messages.getOrNull(i + 1))) return@itemsIndexed
                        Column(
                            Modifier.animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = tween(150))
                                .growSmoothly(growth, on = newest || fresh, fresh = fresh && newest)
                                .padding(top = if (before == null) 0.dp else if (continues(m, before) || before.id == editable) 8.dp else 20.dp)
                                .drawBehind { if (lit != Color.Transparent) drawRoundRect(lit, cornerRadius = CornerRadius(12.dp.toPx())) },
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            if (newDay) DayDivider(m.createdAt)
                            if (i == firstKept) CompactedDivider(vm.thread?.summary.orEmpty(), firstKept + vm.older)
                            MessageItem(vm, m, agent, newest, if (m.id == editable) onEdit else null)
                        }
                    }
                    if (vm.older > 0) item("older") { Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) { Spinner(18.dp, C.faint) } }
                }
            }
            AnimatedVisibility(
                away, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                enter = fadeIn() + scaleIn(initialScale = 0.8f), exit = fadeOut() + scaleOut(targetScale = 0.8f),
            ) {
                Row(
                    Modifier.clip(CircleShape).background(C.elevated).border(1.dp, C.lineStrong, CircleShape)
                        // From far up: jump close first, then glide the rest.
                        .press { scope.launch { if (list.firstVisibleItemIndex > 12) list.scrollToItem(6); list.animateScrollToItem(0) } }
                        .heightIn(min = 44.dp).padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Lucide.ArrowDown, C.text, 16.dp)
                    Txt("Latest", 13.sp, C.text, FontWeight.Medium)
                }
            }
        }
    }
}

/** A chat that is on its way: its shape, not an empty screen with a spinner. */
@Composable
private fun BoxScope.ChatSkeleton() {
    // (A quick answer shows nothing in between.)
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(180); late = true }
    AnimatedVisibility(late, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(300))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (w in listOf(0f, 0.92f, 0.7f, 0.8f, 0f, 0.6f, 0.95f, 0.88f, 0.4f)) {
                if (w == 0f) Box(Modifier.align(Alignment.End).padding(vertical = 10.dp).fillMaxWidth(0.55f).height(40.dp).background(C.surface, RoundedCornerShape(Radius.lg)))
                else Box(Modifier.fillMaxWidth(w).height(13.dp).background(C.surface, RoundedCornerShape(50)))
            }
        }
    }
}

@Composable
private fun DayDivider(ms: Long) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Txt(
            dayLabel(ms), 11.5.sp, C.muted, FontWeight.Medium,
            Modifier.background(C.surface, RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun BoxScope.EmptyChat(vm: IrisViewModel, agent: Agent, fill: (String) -> Unit) {
    // Starters that fit the agent: Iris runs the team; a specialist does its job.
    val suggestions = when (agent.role) {
        "new" -> listOf(
            "Keep an eye on this server: disk space, updates and errors.",
            "Check every morning whether my websites are up and fast.",
            "Research topics in depth and give me sourced summaries.",
            "Help me write and polish emails.",
        )
        "main" -> listOf(
            "What can you and the team do for me?",
            "What do you remember about me?",
            "Put a small team on researching a topic for me.",
            "Which model are you running on?",
        )
        else -> listOfNotNull(
            "What can you help me with?",
            agent.description.takeIf { it.isNotEmpty() }?.let { "Go ahead and do your job: $it" },
            "What do you remember from earlier?",
        )
    }
    Column(
        Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AgentOrb(vm, agent, 76.dp)
        Spacer(Modifier.height(20.dp))
        Txt(if (agent.role == "new") "What should I do?" else "How can ${agent.name} help?", 22.sp, C.text, FontWeight.SemiBold)
        if (agent.description.isNotEmpty()) {
            BasicText(agent.description, Modifier.padding(top = 6.dp), style(14.sp, C.muted, lineHeight = 20.sp).copy(textAlign = TextAlign.Center))
        }
        Spacer(Modifier.height(24.dp))
        for (s in suggestions) {
            Txt(
                s, 14.sp, C.muted, lineHeight = 20.sp,
                modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)
                    .background(C.bubble, RoundedCornerShape(Radius.md))
                    .press { fill(s) }.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun CompactedDivider(summary: String, before: Int) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().press { open = !open }.heightIn(min = 40.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.weight(1f).height(1.dp).background(C.lineStrong))
            Icon(Lucide.Archive, C.faint, 13.dp)
            Txt("$before earlier ${if (before == 1) "message" else "messages"} summarized", 12.5.sp, C.faint)
            Chevron(open)
            Box(Modifier.weight(1f).height(1.dp).background(C.lineStrong))
        }
        Fold(open) {
            Box(Modifier.padding(top = 6.dp).fillMaxWidth().background(C.surface, RoundedCornerShape(Radius.md)).padding(14.dp)) {
                Markdown(summary, color = C.muted, size = 14f)
            }
        }
    }
}

/** The message box: one rounded pill (research, text, send). */
@Composable
private fun Composer(
    vm: IrisViewModel,
    agent: Agent,
    text: String,
    onText: (String) -> Unit,
    running: Boolean,
    enabled: Boolean,
    /** The user's message being changed, if any. */
    editing: Message?,
    onStopEditing: () -> Unit,
) {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var research by rememberSaveable(agent.id) { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    // Files waiting to go with the next message, and whether a send is uploading them.
    val files = remember(agent.id) { mutableStateListOf<Upload>() }
    var reading by remember { mutableStateOf(0) }
    var sending by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    val canSend = (text.isNotBlank() || files.isNotEmpty()) && enabled && !sending && reading == 0 &&
        (editing == null || text.trim() != editing.content.removePrefix(Prefixes.RESEARCH).trim())
    // No outline: the box just lifts a shade while you type.
    val fill by animateColorAsState(if (focused) C.elevated else C.surface, tween(200), label = "fill")

    fun add(uris: List<Uri>) {
        val room = Uploads.MAX_FILES - files.size
        if (uris.size > room) vm.showToast("Up to ${Uploads.MAX_FILES} files per message")
        for (uri in uris.take(room.coerceAtLeast(0))) {
            reading++
            scope.launch {
                try {
                    files.add(Uploads.read(context, uri))
                } catch (e: Uploads.TooBig) {
                    vm.showToast(e.message ?: "That file is too large")
                } catch (e: Exception) {
                    vm.showToast("Couldn't read that file")
                } finally {
                    reading--
                }
            }
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Uploads.MAX_FILES)) { add(it) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { add(it) }
    var shot by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        shot?.let { if (ok) add(listOf(Uri.parse(it))) }
        shot = null
    }
    fun attach() = overlays.menu(
        "Attach",
        listOf(
            MenuItem("Photos", Lucide.Image) {
                photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            MenuItem("Take a photo", Lucide.Camera) {
                val dir = java.io.File(context.cacheDir, "camera").apply { mkdirs() }
                val file = java.io.File(dir, "photo-${System.currentTimeMillis()}.jpg")
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                shot = uri.toString()
                runCatching { camera.launch(uri) }.onFailure { vm.showToast("No camera app found") }
            },
            MenuItem("Files", Lucide.FileText) { documents.launch(arrayOf("*/*")) },
        ),
    )

    // Changing a message: the keyboard comes up with its text in the box.
    val focus = remember { FocusRequester() }
    LaunchedEffect(editing?.id) { if (editing != null) runCatching { focus.requestFocus() } }

    fun submit() {
        if (!canSend) return
        val typed = text.trim()
        if (editing != null) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            sending = true
            val body = if (editing.content.startsWith(Prefixes.RESEARCH)) "${Prefixes.RESEARCH} $typed" else typed
            scope.launch {
                val ok = vm.editMessage(editing, body)
                sending = false
                if (ok) onStopEditing()
            }
            return
        }
        // Slash commands run here instead of being sent.
        if (typed.equals("/compact", ignoreCase = true) && files.isEmpty()) {
            onText("")
            vm.compactChat(agent.id)
            return
        }
        val body = if (research && typed.isNotEmpty()) "${Prefixes.RESEARCH} $typed" else typed
        val sendingFiles = files.toList()
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onText("")
        files.clear()
        research = false
        sending = true
        vm.send(agent, body, sendingFiles) { ok ->
            sending = false
            // Keep what was typed and attached if it didn't go through.
            if (!ok) {
                onText(text)
                files.addAll(0, sendingFiles)
            }
        }
    }

    // One line: [+] [research] text [send] in a single pill. Once the text needs a second
    // line, it takes the full width and the buttons move to a row under it (like other chat
    // apps), instead of sitting at the bottom left with an empty block above them. Whether it
    // fits is measured at the one-line width, so the layout never flips back and forth.
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    var rowWidth by remember { mutableIntStateOf(0) }
    var researchWidth by remember { mutableIntStateOf(0) }
    val multi = remember(text, rowWidth, researchWidth, density) {
        text.contains('\n') || (rowWidth > 0 && text.isNotEmpty() && run {
            val fixed = with(density) { (COMPOSER_BTN * 2 + FIELD_PAD * 2).roundToPx() } + researchWidth
            measurer.measure(text, COMPOSER_TEXT, constraints = Constraints(maxWidth = (rowWidth - fixed).coerceAtLeast(1))).lineCount > 1
        })
    }

    @Composable
    fun PlusButton() {
        Box(
            Modifier.size(COMPOSER_BTN).clip(CircleShape).background(Color.White.copy(alpha = 0.06f), CircleShape)
                .semantics { contentDescription = "Attach" }.press(onClick = ::attach),
            contentAlignment = Alignment.Center,
        ) { Icon(Lucide.Plus, C.muted, 20.dp) }
    }

    @Composable
    fun ResearchButton() {
        // Deep research: an icon, which grows a label while it's on.
        Row(
            Modifier.padding(start = 4.dp).height(COMPOSER_BTN).widthIn(min = COMPOSER_BTN).clip(CircleShape)
                .background(if (research) C.accentSoft else Color.Transparent, CircleShape)
                .semantics { contentDescription = "Deep research"; stateDescription = if (research) "On" else "Off" }
                .press { research = !research; haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                .onSizeChanged { researchWidth = it.width }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(Lucide.Telescope, if (research) C.accentHi else C.muted, 20.dp)
            AnimatedVisibility(research, enter = expandHorizontally() + fadeIn(), exit = shrinkHorizontally() + fadeOut()) {
                Txt("Research", 13.sp, C.accentHi, FontWeight.Medium, Modifier.padding(start = 6.dp))
            }
        }
    }

    @Composable
    fun SendButton() {
        val stop = running && text.isBlank() && files.isEmpty() && !sending && editing == null
        val bg by animateColorAsState(
            if (stop) C.text else if (canSend || sending) C.accent else Color.White.copy(alpha = 0.06f), tween(180), label = "send",
        )
        Box(
            Modifier.size(COMPOSER_BTN).clip(CircleShape).background(bg, CircleShape)
                .semantics { contentDescription = if (stop) "Stop" else "Send" }
                .press(stop || canSend) { if (stop) vm.stop() else submit() },
            contentAlignment = Alignment.Center,
        ) {
            AnimatedContent(
                if (sending) 2 else if (stop) 1 else 0,
                transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(100)) },
                label = "sendIcon",
            ) { st ->
                when (st) {
                    2 -> Spinner(18.dp, C.onAccent)
                    1 -> Icon(Lucide.Square, C.bg, 14.dp)
                    else -> Icon(Lucide.ArrowUp, if (canSend) C.onAccent else C.faint, 20.dp)
                }
            }
        }
    }

    Column(
        Modifier.padding(start = 10.dp, end = 10.dp, top = 4.dp, bottom = 10.dp).fillMaxWidth()
            // A true pill on one line (half of the 56 dp height), soft corners once it grows.
            .background(fill, RoundedCornerShape(28.dp)).padding(6.dp)
            .animateContentSize(Motion.standard()),
    ) {
        if (editing != null) Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Lucide.Pencil, C.accentHi, 14.dp)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Txt("Editing your message", 13.5.sp, C.text, FontWeight.Medium)
                val acted = remember(editing.id) { vm.messages.any { it.id > editing.id && it.rounds.any { r -> r.tools.isNotEmpty() } } }
                if (acted) Txt("What ${agent.name} already did stays done.", 12.5.sp, C.faint)
            }
            IconButton(Lucide.X, onStopEditing, C.muted, 18.dp, label = "Stop editing")
        }
        // Slash commands: "/" shows what can be typed; a tap runs it.
        val typedCommand = text.trim().lowercase()
        if (typedCommand.startsWith("/") && "/compact".startsWith(typedCommand) && files.isEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 4.dp).clip(RoundedCornerShape(Radius.lg)).press {
                    onText("")
                    vm.compactChat(agent.id)
                }.background(C.hover).padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Lucide.Archive, C.accentHi, 15.dp)
                Txt("/compact", 13.5.sp, C.text, mono = true)
                Txt("Summarize older messages now", 12.5.sp, C.faint, maxLines = 1, modifier = Modifier.weight(1f))
            }
        }
        if (files.isNotEmpty() || reading > 0) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                files.forEachIndexed { i, f -> AttachmentChip(f) { files.removeAt(i) } }
                if (reading > 0) {
                    Box(Modifier.size(64.dp).background(C.hover, RoundedCornerShape(Radius.md)), contentAlignment = Alignment.Center) { Spinner(18.dp) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().onSizeChanged { rowWidth = it.width }, verticalAlignment = Alignment.CenterVertically) {
            if (!multi && editing == null) {
                PlusButton()
                ResearchButton()
            }
            var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
            // (Text put in from outside, like the message being edited: the cursor goes to its end.)
            if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
            BasicTextField(
                value = field,
                onValueChange = { field = it; if (it.text != text) onText(it.text) },
                enabled = enabled,
                textStyle = COMPOSER_TEXT,
                cursorBrush = SolidColor(C.accentHi),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                maxLines = 8,
                modifier = Modifier.weight(1f).focusRequester(focus).onFocusChanged { focused = it.isFocused },
                decorationBox = { inner ->
                    // Centred on the buttons: the line box is centred on its glyphs, then 1 dp
                    // lower, because capitals and ascenders make an exactly centred line read high.
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = COMPOSER_BTN)
                            .padding(start = FIELD_PAD, end = FIELD_PAD, top = 11.dp, bottom = 9.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (text.isEmpty()) {
                            Txt(
                                when {
                                    !enabled -> "Not connected yet…"
                                    files.isNotEmpty() -> "Add a message…"
                                    else -> "Message ${agent.name}…"
                                },
                                16.sp, C.faint, maxLines = 1, lineHeight = 22.sp,
                            )
                        }
                        inner()
                    }
                },
            )
            if (!multi) SendButton()
        }
        if (multi) {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (editing == null) {
                    PlusButton()
                    ResearchButton()
                }
                Spacer(Modifier.weight(1f))
                SendButton()
            }
        }
    }
}

private val COMPOSER_BTN = 44.dp
private val FIELD_PAD = 10.dp
private val COMPOSER_TEXT = style(16.sp, C.text, lineHeight = 22.sp).copy(
    lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
        androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
        androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
    ),
)

/** A picked file in the message box: a thumbnail for a photo, a chip for anything else. */
@Composable
private fun AttachmentChip(file: Upload, onRemove: () -> Unit) {
    val thumb = remember(file) { file.thumb?.asImageBitmap() }
    Box {
        if (thumb != null) {
            Image(thumb, file.name, Modifier.size(64.dp).clip(RoundedCornerShape(Radius.md)), contentScale = ContentScale.Crop)
        } else {
            Row(
                Modifier.height(64.dp).widthIn(max = 200.dp).background(C.elevated, RoundedCornerShape(Radius.md))
                    .padding(start = 12.dp, end = 26.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(Lucide.FileText, C.accentHi, 20.dp)
                Column {
                    Txt(file.name, 13.sp, C.text, maxLines = 1)
                    Txt(sizeLabel(file.bytes.size), 11.5.sp, C.faint)
                }
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).offset(4.dp, (-4).dp).size(24.dp).clip(CircleShape)
                .background(C.bg.copy(alpha = 0.85f), CircleShape).border(1.dp, C.lineStrong, CircleShape)
                .semantics { contentDescription = "Remove ${file.name}" }.press(onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) { Icon(Lucide.X, C.text, 12.dp) }
    }
}

private fun sizeLabel(bytes: Int) = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1024f / 1024f)
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}
