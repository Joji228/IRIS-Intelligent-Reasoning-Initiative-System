package dev.iris.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.Agent
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.Limits
import dev.iris.app.data.Screen
import dev.iris.app.data.compactAtFor
import dev.iris.app.data.formatTokens
import dev.iris.app.data.knownContextWindow
import dev.iris.app.data.modelName
import dev.iris.app.data.reasoningLabel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How much of the chat the model still has word for word, and where older messages get summarized. */
@Composable
private fun chatLength(vm: IrisViewModel, agent: Agent): Pair<Long, Long> {
    val used by remember(agent.id) {
        derivedStateOf { if (vm.thread?.agentId != agent.id) 0L else vm.messages.lastOrNull { it.contextTokens != null }?.contextTokens ?: 0L }
    }
    val own = agent.provider.isNotEmpty() && agent.model.isNotEmpty()
    return used to compactAtFor(agent, vm.compaction, if (own) knownContextWindow(agent.model) else vm.contextWindow)
}

/** The chat's one menu button. A ring grows around it once the chat gets long. */
@Composable
fun ChatMenuButton(vm: IrisViewModel, agent: Agent) {
    val overlays = LocalOverlays.current
    val (used, at) = chatLength(vm, agent)
    val pct = (used.toFloat() / at).coerceIn(0f, 1f)
    val shown by animateFloatAsState(if (pct >= 0.5f) pct else 0f, Motion.standard(), label = "ring")
    Box(contentAlignment = Alignment.Center) {
        if (shown > 0f) Canvas(Modifier.size(34.dp)) {
            val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
            val inset = stroke.width / 2
            val box = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(C.lineStrong, 0f, 360f, false, Offset(inset, inset), box, style = stroke)
            val color = if (pct >= 0.9f) C.danger else if (pct >= 0.7f) C.warn else C.muted
            drawArc(color, -90f, 360f * shown, false, Offset(inset, inset), box, style = stroke)
        }
        IconButton(Lucide.Ellipsis, { chatSheet(vm, overlays, agent) }, C.muted, 22.dp, label = "Chat menu")
    }
}

/**
 * Everything about this chat in one sheet: how hard the agent thinks, what it may run by itself,
 * how full the chat is, then what you can do with it. Thinking and model change what all agents
 * use (as in Settings → Models), unless this agent has its own: then only that one.
 */
private fun chatSheet(vm: IrisViewModel, overlays: Overlays, agent: Agent) = overlays.show { dismiss ->
    val a = vm.agent(agent.id) ?: return@show
    val scope = rememberCoroutineScope()
    var limits by remember { mutableStateOf<Limits?>(null) }
    LaunchedEffect(Unit) {
        launch { vm.loadModelSettings() }
        limits = vm.quiet { limits() }.getOrNull()
    }
    val tall = LocalConfiguration.current.screenHeightDp.dp * 0.82f
    Column(Modifier.heightIn(max = tall).verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            val ownThinking = a.reasoningEffort.isNotEmpty()
            Column {
                Heading("Thinking", if (ownThinking) "${a.name} only" else "all agents")
                EffortSlider(
                    if (ownThinking) a.reasoningEffort else vm.reasoningDefault,
                    { level ->
                        if (ownThinking) vm.patchAgent(a.id, buildJsonObject { put("reasoning_effort", level) }) else vm.useReasoning(level)
                    },
                    autoLabel = if (ownThinking) "Default" else "Auto",
                    autoLevel = vm.reasoningDefault,
                    autoHint = if (ownThinking) "Like all agents (${reasoningLabel(vm.reasoningDefault)})" else "The model decides",
                )
                ModelRow(vm, overlays, a) { scope.launch(block = it) }
            }
            Column {
                Heading("Running commands", if (a.role == "main") "${a.name} and its team" else a.name)
                val own = autoMode(a)
                Segmented(MODES.map { it.first to it.second.first }, own, fill = true) { if (it != own) vm.setAuto(a.id, it) }
                val creator = a.createdBy.takeIf { it.isNotEmpty() }?.let(vm::agent)
                val rank = { m: String -> MODES.indexOfFirst { it.first == m } }
                // An agent follows its creator's setting where that one is stronger.
                val stronger = creator?.takeIf { rank(autoMode(it)) > rank(own) }
                val (label, hint) = MODES[rank(autoMode(stronger ?: a))].second
                Txt(
                    if (stronger == null) hint else "${stronger.name} created this agent, so its setting counts here: $label. $hint",
                    13.sp, C.faint, lineHeight = 18.sp, modifier = Modifier.padding(top = 10.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                val (used, at) = chatLength(vm, a)
                UsageBar("Chat length", used, at, "At ${formatTokens(at)} older messages become a summary.")
                limits?.let { l ->
                    l.dailyTokens.takeIf { it > 0 }?.let { UsageBar("Daily limit", l.usedToday, it, "Resets at midnight") }
                    l.weeklyTokens.takeIf { it > 0 }?.let { UsageBar("Weekly limit", l.usedThisWeek, it, "Resets on Monday") }
                }
            }
        }
        Box(Modifier.padding(vertical = 4.dp)) { Divider() }
        MenuRows(agentActions(vm, a, inChat = true), dismiss)
    }
}

@Composable
private fun Heading(text: String, whose: String) = Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
    Txt(text, 14.5.sp, C.text, FontWeight.SemiBold, maxLines = 1)
    Txt(whose, 13.sp, C.faint, modifier = Modifier.weight(1f).padding(start = 16.dp), align = TextAlign.End, maxLines = 1)
}

/** The model, with what it's called; a tap lists the others. */
@Composable
private fun ModelRow(vm: IrisViewModel, overlays: Overlays, a: Agent, run: (suspend kotlinx.coroutines.CoroutineScope.() -> Unit) -> Unit) {
    val own = a.provider.isNotEmpty() && a.model.isNotEmpty()
    val provider = if (own) a.provider else vm.defaultModel?.provider.orEmpty()
    val model = if (own) a.model else vm.defaultModel?.model.orEmpty()
    if (model.isEmpty()) return
    var loading by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().press(!loading) {
            run {
                loading = true
                // Every provider's models as "provider model".
                val list = vm.chatProviders.flatMap { p -> vm.quiet { models(p.id) }.getOrNull().orEmpty().map { "${p.id}\n$it" to modelName(it) } }
                loading = false
                val options = (if (own) listOf("" to "Use the default (${modelName(vm.defaultModel?.model.orEmpty())})") else emptyList()) + list
                if (list.isEmpty()) vm.showToast("The provider didn't list any models")
                else overlays.picker(if (own) "Model for ${a.name}" else "Model for all agents", options, "$provider\n$model") { pick ->
                    val (p, m) = if (pick.isEmpty()) listOf("", "") else pick.split('\n', limit = 2)
                    if (own) vm.patchAgent(a.id, buildJsonObject { put("provider", p); put("model", m) }) else vm.useModel(p, m)
                }
            }
        }.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Txt("Model", 14.sp, C.muted, modifier = Modifier.weight(1f))
        Txt(modelName(model), 14.sp, C.text, maxLines = 1)
        if (loading) Spinner(14.dp) else Icon(Lucide.ChevronRight, C.faint, 16.dp)
    }
}

private val MODES = listOf(
    "off" to ("Ask" to "Every command waits for your approval."),
    "careful" to ("Auto" to "Ordinary work runs by itself. It asks only for what can't be undone, your secrets, security, money, or anything off-task."),
    "full" to ("Full auto" to "Runs without interruptions. Only dangerous things ask you: wiping data, shutting down, security, secrets, money."),
)

fun autoMode(a: Agent) = if (!a.autoApprove) "off" else if (a.autoFull) "full" else "careful"

/** What is left at the AI provider, always in the top right; a tap shows where it goes. */
@Composable
fun CreditBadge(vm: IrisViewModel) {
    val c = vm.credit ?: return
    Box(
        Modifier.press { vm.open(Screen.Settings(if (c.noKey) "providers" else "limits")) }.heightIn(min = 48.dp).padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(c.text, 13.sp, if (c.low) C.warn else C.muted, FontWeight.Medium, maxLines = 1) }
}
