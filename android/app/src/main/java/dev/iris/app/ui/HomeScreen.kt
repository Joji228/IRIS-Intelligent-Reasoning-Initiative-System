package dev.iris.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.R
import dev.iris.app.data.Agent
import dev.iris.app.data.IrisViewModel
import dev.iris.app.link.LinkState
import dev.iris.app.data.MAX_AGENTS
import dev.iris.app.data.plain
import dev.iris.app.data.Push
import dev.iris.app.data.Screen
import java.util.Calendar

/** Home on a phone: a greeting, anything waiting for you, and the chats with each agent. */
@Composable
fun HomeScreen(vm: IrisViewModel) {
    val agents = vm.orderedAgents
    val approvals = vm.pendingApprovals
    val main = agents.firstOrNull { it.role == "main" }
    val others = agents.filter { it.role != "main" }
    // Nothing was ever asked here.
    val fresh = vm.previewsLoaded && vm.previews.isEmpty() && vm.running.isEmpty()
    val askAboutPush by Push.undecided.collectAsState()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 4.dp, bottom = 40.dp)) {
        item("bar") {
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 4.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.iris_logo), null, Modifier.size(32.dp).clip(RoundedCornerShape(Radius.sm)))
                Txt("I.R.I.S.", 15.sp, C.text, FontWeight.SemiBold, Modifier.padding(start = 10.dp).weight(1f))
                CreditBadge(vm)
                IconButton(Lucide.Search, { vm.open(Screen.Search) }, C.muted, 21.dp, label = "Search the chats")
                IconButton(Lucide.Settings, { vm.open(Screen.Settings()) }, C.muted, 22.dp)
            }
        }
        item("head") {
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 4.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Txt(greeting() + (vm.setup.name.takeIf { it.isNotEmpty() }?.let { ", $it" } ?: ""), 28.sp, C.text, FontWeight.SemiBold, Modifier.weight(1f, fill = false))
                    BasicText(".", style = TextStyle(brush = C.rainbowBrush, fontSize = 28.sp, fontWeight = FontWeight.SemiBold))
                }
                val busy = agents.filter { vm.isWorking(it.id) && !vm.isWaiting(it.id) }.map { it.name }
                val asking = agents.count { vm.unread[it.id] == true && vm.previews[it.id]?.question == true }
                val news = agents.count { vm.unread[it.id] == true } - asking
                // What needs you comes first; the rest is one short line.
                val summary = when {
                    approvals.isNotEmpty() -> if (approvals.size == 1) "1 step waits for your OK" else "${approvals.size} steps wait for your OK"
                    asking > 0 -> if (asking == 1) "1 agent has a question for you" else "$asking agents have a question for you"
                    busy.isNotEmpty() -> if (busy.size > 2) "${busy.size} agents are working" else "${busy.joinToString(" and ")} ${if (busy.size == 1) "is" else "are"} working"
                    news > 0 -> if (news == 1) "1 agent has something new" else "$news agents have something new"
                    vm.linkState == LinkState.Offline || vm.linkState == LinkState.ServerOffline -> "As you left it"
                    fresh && vm.aiReady -> "What should we start with?"
                    else -> "Everything is quiet"
                }
                Txt(summary, 14.sp, if (approvals.isNotEmpty() || asking > 0) C.warn else C.muted, modifier = Modifier.padding(top = 4.dp))
            }
        }

        vm.phoneUpdate?.let { (release, _) ->
            item("update") {
                Row(
                    Modifier.animateItem().padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth()
                        .background(C.accentSoft, RoundedCornerShape(Radius.lg))
                        .press { vm.open(Screen.Settings("about")) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Lucide.Download, C.accentHi, 18.dp)
                    Column(Modifier.weight(1f)) {
                        Txt("Version ${release.version} is out", 14.sp, C.text, FontWeight.SemiBold)
                        Txt("Tap to update this app", 12.5.sp, C.faint, maxLines = 1)
                    }
                    Icon(Lucide.ChevronRight, C.faint, 16.dp)
                }
            }
        }

        if (vm.problems.isNotEmpty()) {
            item("problems") {
                val n = vm.problems.size
                Row(
                    Modifier.animateItem().padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth()
                        .background(C.danger.copy(alpha = 0.1f), RoundedCornerShape(Radius.lg))
                        .press { vm.open(Screen.Settings("problems")) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Lucide.CircleAlert, C.danger, 18.dp)
                    Column(Modifier.weight(1f)) {
                        Txt(if (n == 1) "Something went wrong" else "$n things went wrong", 14.sp, C.text, FontWeight.SemiBold)
                        Txt(if (n == 1) vm.problems[0].let { p -> p.title.ifEmpty { p.detail } } else vm.problems.joinToString(" · ") { it.title }, 12.5.sp, C.faint, maxLines = 1)
                    }
                    Icon(Lucide.ChevronRight, C.faint, 16.dp)
                }
            }
        }

        if (!vm.aiReady) item("no-ai") { NoAiCard(main?.name ?: "Iris", Modifier.animateItem()) }
        else if (fresh && main != null) item("starters") { Box(Modifier.animateItem()) { Starters(vm, main) } }
        else if (askAboutPush) item("push") { NotificationsOffer(vm, Modifier.animateItem()) }

        item("chats-title") { SectionTitle("Chats", C.faint) }
        if (main != null) {
            item(main.id) { Box(Modifier.animateItem()) { AgentRow(vm, main) } }
            if (others.isNotEmpty()) {
                item("sep") { Box(Modifier.padding(start = 86.dp, end = 20.dp, top = 2.dp, bottom = 2.dp).fillMaxWidth().height(1.dp).background(C.line)) }
            }
        }
        items(others, key = { it.id }) { agent -> Box(Modifier.animateItem()) { AgentRow(vm, agent) } }
        if (agents.size < MAX_AGENTS) {
            item("new") {
                Row(
                    Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(Radius.lg))
                        // A long press does nothing: only a deliberate tap summons an orb.
                        .pressLong(onLong = {}) { vm.summonAgent() }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        Modifier.size(52.dp).drawBehind {
                            drawCircle(C.lineStrong, size.minDimension / 2 - 1.dp.toPx(), style = Stroke(1.2.dp.toPx(), pathEffect = DASH))
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Lucide.Plus, C.muted, 20.dp) }
                    Column(Modifier.weight(1f)) {
                        Txt("New agent", 15.sp, C.muted, FontWeight.Medium)
                        Txt("${agents.size} of $MAX_AGENTS · learns from your first message", 12.5.sp, C.faint, maxLines = 1)
                    }
                }
            }
        }
    }
}

private val DASH = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))

@Composable
private fun SectionTitle(text: String, color: Color, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    Row(
        Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, color, 14.dp)
        Txt(text.uppercase(), 12.sp, color, FontWeight.SemiBold)
    }
}

/** One chat in the list: the live orb, the name, and the last thing said or what it's doing. */
@Composable
private fun AgentRow(vm: IrisViewModel, agent: Agent) {
    val overlays = LocalOverlays.current
    val unread = vm.unread[agent.id] == true
    val preview = vm.previews[agent.id]
    val draft = if (unread) null else vm.drafts[agent.id]
    Row(
        Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(Radius.lg))
            .pressLong(onLong = { agentMenu(vm, overlays, agent) }) { vm.openAgent(agent.id) }
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AgentOrb(vm, agent, 52.dp, chip = true)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(agent.name, 16.sp, C.text, if (unread) FontWeight.Bold else FontWeight.SemiBold, Modifier.weight(1f), maxLines = 1)
                if (preview != null) {
                    Txt(
                        listTime(preview.createdAt), 12.sp,
                        if (unread) C.accentHi else C.faint, if (unread) FontWeight.Medium else FontWeight.Normal,
                        Modifier.padding(start = 8.dp),
                    )
                }
            }
            Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    when {
                        vm.isWaiting(agent.id) -> Txt("Needs your OK", 14.sp, C.warn, FontWeight.Medium, maxLines = 1)
                        vm.isWorking(agent.id) -> Shimmer(vm.statusLine(agent.id), 14.sp)
                        draft != null -> Txt("Draft: ${draft.trim().replace('\n', ' ')}", 14.sp, C.accentHi, maxLines = 1)
                        preview != null -> BasicText(
                            buildAnnotatedString {
                                val (text, mine) = previewOf(preview.text, preview.role == "user")
                                if (mine) withStyle(SpanStyle(color = C.muted)) { append("You: ") }
                                else if (preview.question == true) withStyle(SpanStyle(color = C.warn, fontWeight = FontWeight.Medium)) { append("Asks: ") }
                                append(text)
                            },
                            style = style(14.sp, if (unread) C.text else C.faint),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        else -> Txt(agent.description.ifEmpty { "No messages yet" }, 14.sp, C.faint, maxLines = 1)
                    }
                }
                AnimatedVisibility(unread, enter = scaleIn(spring(0.5f, 600f)), exit = scaleOut()) {
                    Box(Modifier.size(10.dp).semantics { contentDescription = "New" }.background(C.accent, CircleShape))
                }
            }
        }
    }
}

private val TASK_HEADER = Regex("^\\[Task from ([^\\]—]+?)\\s*(?:—[^\\]]*)?\\]\\s*")
private val ROUTINE_HEADER = Regex("^\\[Routine:\\s*([^\\]]+)\\]\\s*")
private val NOTE_HEADER = Regex("^\\[I\\.R\\.I\\.S\\. [a-z]+\\]\\s*")

/** A chat preview's text, and whether it's the user's own: notes the engine posted as "user" messages read as who sent them. */
private fun previewOf(raw: String, user: Boolean): Pair<String, Boolean> {
    TASK_HEADER.find(raw)?.let { return "${it.groupValues[1].trim()}: ${plain(raw.substring(it.range.last + 1), 160)}" to false }
    ROUTINE_HEADER.find(raw)?.let { return "Routine “${it.groupValues[1].trim()}”" to false }
    NOTE_HEADER.find(raw)?.let { return plain(raw.substring(it.range.last + 1), 160) to false }
    // (A reply that is only a card has no words to show.)
    return plain(raw, 160).ifEmpty { if (user) "Files" else "Sent something to look at" } to user
}

/** An agent's actions (a long press in the list). */
fun agentMenu(vm: IrisViewModel, overlays: Overlays, agent: Agent) = overlays.menu(agent.name, agentActions(vm, agent, inChat = false))

fun agentActions(vm: IrisViewModel, agent: Agent, inChat: Boolean): List<MenuItem> {
    val busy = vm.isWorking(agent.id)
    return buildList {
        if (!inChat) add(MenuItem("Open chat", Lucide.MessageText) { vm.openAgent(agent.id) })
        add(MenuItem("Edit agent", Lucide.Pencil) { vm.open(Screen.AgentEdit(agent.id)) })
        add(MenuItem("Summarize older messages", Lucide.Archive, enabled = !busy) { vm.compactChat(agent.id) })
        add(MenuItem("Clear chat", Lucide.Eraser, danger = true, enabled = !busy, confirm = "Tap again to clear the chat") { vm.clearChat(agent.id) })
        if (agent.role != "main") {
            add(MenuItem("Delete agent", Lucide.Trash, danger = true, confirm = "Tap again to delete") { vm.deleteAgent(agent.id) })
        }
    }
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(6.dp).background(color, CircleShape))

fun greeting(): String {
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when {
        h < 5 -> "Working late"
        h < 12 -> "Good morning"
        h < 18 -> "Good afternoon"
        else -> "Good evening"
    }
}

fun relativeTime(ms: Long, now: Long = System.currentTimeMillis()): String {
    val diff = now - ms
    if (diff < 60_000) return "just now"
    if (diff < 3_600_000) return "${diff / 60_000}m ago"
    val today = startOfDay(now)
    return when {
        ms >= today -> "${diff / 3_600_000}h ago"
        ms >= today - DAY -> "Yesterday"
        ms >= today - 6 * DAY -> android.text.format.DateFormat.format("EEE", ms).toString()
        else -> android.text.format.DateFormat.format("d MMM", ms).toString()
    }
}

/** A chat list's time: "14:05" today, then "Yesterday", "Mon", "2 Nov". */
fun listTime(ms: Long, now: Long = System.currentTimeMillis()): String {
    val today = startOfDay(now)
    return when {
        ms >= today -> java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
        ms >= today - DAY -> "Yesterday"
        ms >= today - 6 * DAY -> android.text.format.DateFormat.format("EEE", ms).toString()
        else -> android.text.format.DateFormat.format("d MMM", ms).toString()
    }
}

/** A chat's day divider: "Today", "Yesterday", "Monday", "Mon 2 Nov", "2 Nov 2025". */
fun dayLabel(ms: Long, now: Long = System.currentTimeMillis()): String {
    val today = startOfDay(now)
    val year = { x: Long -> Calendar.getInstance().apply { timeInMillis = x }.get(Calendar.YEAR) }
    return when {
        ms >= today -> "Today"
        ms >= today - DAY -> "Yesterday"
        ms >= today - 6 * DAY -> android.text.format.DateFormat.format("EEEE", ms).toString()
        year(ms) == year(now) -> android.text.format.DateFormat.format("EEE d MMM", ms).toString()
        else -> android.text.format.DateFormat.format("d MMM yyyy", ms).toString()
    }
}

fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

private const val DAY = 86_400_000L
