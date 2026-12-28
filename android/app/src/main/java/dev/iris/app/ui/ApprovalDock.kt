package dev.iris.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.PendingApproval
import dev.iris.app.data.purposeOf
import dev.iris.app.data.reviewLines
import dev.iris.app.data.toReview
import kotlinx.coroutines.delay

/**
 * A step that waits for you, right above the message box, where your thumb is: what the agent
 * wants, why it asks, and the command (or what else it would do), in full. One at a time; the open chat's own steps
 * ([agentId]) come first, then those of agents you aren't looking at.
 */
@Composable
fun ApprovalDock(vm: IrisViewModel, agentId: String?, modifier: Modifier = Modifier) {
    val waiting = vm.pendingApprovals.sortedBy { if (it.agentId == agentId) 0 else 1 }
    // Which one shows: the first, unless the user looked at another.
    var picked by remember { mutableStateOf<String?>(null) }
    val index = waiting.indexOfFirst { it.id == picked }.coerceAtLeast(0)
    // The one just decided stays a moment, to show what was chosen.
    var decided by remember { mutableStateOf<Pair<PendingApproval, Boolean>?>(null) }
    LaunchedEffect(decided) { if (decided != null) { delay(650); decided = null } }
    val card = decided?.first ?: waiting.getOrNull(index)
    // It may slide in right where a finger is about to land: the buttons wake up a moment later.
    var ready by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(card?.id) {
        ready = false
        if (card != null) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        delay(350)
        ready = true
    }
    fun decide(a: PendingApproval, ok: Boolean, safe: Boolean = false) {
        if (!ready || decided != null) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        decided = a to ok
        if (safe) vm.allowSafe(a) else vm.decide(a.id, ok)
    }

    // Kept while it leaves.
    val last = remember { arrayOf<PendingApproval?>(null) }
    if (card != null) last[0] = card
    AnimatedVisibility(
        card != null, modifier,
        enter = expandVertically(spring(dampingRatio = 0.82f, stiffness = 380f), Alignment.Top) + fadeIn(tween(160)),
        exit = shrinkVertically(tween(220, easing = Motion.ease), Alignment.Top) + fadeOut(tween(160)),
    ) {
        val shown = card ?: last[0] ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(Radius.lg)
        val edge = remember(shown.id) { Animatable(1f) }
        // Its edge breathes twice, then rests.
        LaunchedEffect(shown.id) { repeat(2) { edge.animateTo(0.35f, tween(600)); edge.animateTo(1f, tween(600)) } }
        Box(
            Modifier.padding(horizontal = 10.dp).padding(bottom = 6.dp).fillMaxWidth()
                // Room for the message box and some of the chat, whatever it says and however large the text.
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.62f).clip(shape).background(C.elevated)
                .border(1.dp, if (decided == null) C.warn.copy(alpha = 0.55f * edge.value) else C.lineStrong, shape)
                .semantics { liveRegion = LiveRegionMode.Assertive },
        ) {
            AnimatedContent(
                shown, contentKey = { it.id },
                transitionSpec = { slideInHorizontally(tween(260, easing = Motion.ease)) { it / 6 } + fadeIn(tween(200)) togetherWith slideOutHorizontally(tween(200)) { -it / 6 } + fadeOut(tween(140)) },
                label = "approval",
            ) { a ->
                ApprovalBody(vm, a, elsewhere = a.agentId != agentId, position = if (waiting.size > 1 && decided == null) "${index + 1} of ${waiting.size}" else null, onNext = { picked = waiting[(index + 1) % waiting.size].id }) { ok, safe -> decide(a, ok, safe) }
            }
            // What was chosen, over the card for a moment.
            androidx.compose.animation.AnimatedVisibility(decided != null, Modifier.matchParentSize(), enter = fadeIn(tween(120)), exit = fadeOut(tween(120))) {
                val ok = decided?.second ?: true
                Row(
                    Modifier.background(C.elevated.copy(alpha = 0.9f)).press(false) {},
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.animateEnterExit(enter = scaleIn(spring(0.5f, 500f))).size(32.dp).background(if (ok) C.success.copy(alpha = 0.15f) else C.hover, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(if (ok) Lucide.Check else Lucide.X, if (ok) C.success else C.muted, 18.dp)
                    }
                    Txt(if (ok) "Approved" else "Denied", 16.sp, if (ok) C.success else C.muted, FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun ApprovalBody(vm: IrisViewModel, a: PendingApproval, elsewhere: Boolean, position: String?, onNext: () -> Unit, onDecide: (ok: Boolean, safe: Boolean) -> Unit) {
    val agent = vm.agent(a.agentId)
    val command = a.tool == "run_command"
    val purpose = remember(a.id) { purposeOf(a.arguments) }
    val review = remember(a.id) { toReview(a) }
    val lines = remember(a.id) { reviewLines(review.body) }
    val list = rememberLazyListState()
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // The buttons below always stay in view: where there's little room, this part scrolls.
        Column(Modifier.weight(1f, fill = false).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Orb(agent, 36.dp, waiting = true, modifier = Modifier.padding(top = 2.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Txt("${agent?.name ?: "An agent"} ${if (command) "wants to run a command" else "asks"}", 12.5.sp, C.faint, maxLines = 1)
                    Txt(purpose.ifEmpty { if (command) "Run a command" else a.summary }, 16.sp, C.text, FontWeight.SemiBold, lineHeight = 21.sp)
                    a.reason?.takeIf { it.isNotBlank() }?.let { Txt(it, 13.sp, C.warn, lineHeight = 18.sp) }
                }
                if (position != null) Row(
                    Modifier.press(onClick = onNext).heightIn(min = 40.dp).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt(position, 12.5.sp, C.muted)
                    Icon(Lucide.ChevronRight, C.muted, 16.dp)
                }
            }
            if (review.remark.isNotEmpty()) Txt(review.remark, 13.sp, C.muted, lineHeight = 18.sp)
            // In full: nobody should approve a cut-off command.
            if (review.body.isNotBlank()) SelectionContainer {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = if (review.isChange) 240.dp else 168.dp)
                        .background(C.code, RoundedCornerShape(Radius.sm)),
                    list, contentPadding = PaddingValues(12.dp),
                ) {
                    // (Each line keeps its full height, as in one text.)
                    items(lines) {
                        val look = style(12.5.sp, if (review.isChange) changeColor(it) else C.text, lineHeight = 18.sp, mono = true)
                        BasicText(it, style = look.copy(lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)))
                    }
                }
            }
        }
        if (scroll.canScrollForward || list.canScrollForward) Txt("There's more: scroll to see all of it", 12.sp, C.warn, modifier = Modifier.padding(start = 2.dp))
        // Deny and Approve take a line of their own where all three don't fit (small phone, large text).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            if (elsewhere) SmallAction(Lucide.ArrowUpRight, "Open chat") { vm.openAgent(a.agentId) }
            else if (command && agent != null && vm.asksEveryTime(agent)) SmallAction(Lucide.ShieldCheck, "Switch to Auto") { onDecide(true, true) }
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                Button("Deny", { onDecide(false, false) }, primary = false)
                Button("Approve", { onDecide(true, false) })
            }
        }
    }
}

@Composable
private fun SmallAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) = Row(
    Modifier.press(onClick = onClick).heightIn(min = 46.dp).padding(end = 4.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Icon(icon, C.muted, 15.dp)
    Txt(label, 13.sp, C.muted, maxLines = 1)
}

/** A change's added lines are green, removed ones red. */
private fun changeColor(line: String) = when {
    line.startsWith("+") && !line.startsWith("+++") -> C.success
    line.startsWith("-") && !line.startsWith("---") -> C.danger
    else -> C.muted
}
