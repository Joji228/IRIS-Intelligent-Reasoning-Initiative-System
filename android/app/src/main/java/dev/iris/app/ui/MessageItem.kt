package dev.iris.app.ui

import android.content.ClipData
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import dev.iris.app.data.copyText
import dev.iris.app.data.fromEngine
import dev.iris.app.data.memories
import dev.iris.app.data.planOf
import dev.iris.app.data.saidEarlier
import kotlinx.coroutines.delay
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.Agent
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.Message
import dev.iris.app.data.Prefixes
import dev.iris.app.data.Round
import dev.iris.app.data.splitDetails
import dev.iris.app.data.ToolStep
import dev.iris.app.data.modelName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.text.DateFormat
import java.util.Date

@Composable
fun MessageItem(
    vm: IrisViewModel, message: Message, agent: Agent?, isLast: Boolean,
    /** Set when this message (the user's latest) can still be changed. */
    onEdit: ((Message) -> Unit)? = null,
) {
    val c = message.content
    when {
        message.role == "user" && c.startsWith(Prefixes.ROUTINE) -> Note(Lucide.Clock, C.accentHi) {
            "Routine “${c.substring(Prefixes.ROUTINE.length, c.indexOf(']').coerceAtLeast(Prefixes.ROUTINE.length)).trim()}”"
        }
        message.role == "user" && c.startsWith(Prefixes.SETUP) -> Note(Lucide.Sparkles, C.accentHi) {
            c.removePrefix(Prefixes.SETUP).replace(" Now do the user's request above.", "").trim()
        }
        message.role == "user" && c.startsWith(Prefixes.RELEASE) -> Note(
            Lucide.Rocket, if (Regex("FAILED|never reported").containsMatchIn(c)) C.danger else C.success,
        ) { c.removePrefix(Prefixes.RELEASE).lineSequence().first().split(". ").first().trim() + "." }
        message.role == "user" && c.startsWith(Prefixes.UPDATE) -> Note(Lucide.CircleCheck, C.success) {
            "${c.removePrefix(Prefixes.UPDATE).substringBefore(" has finished").trim()} finished its task"
        }
        message.role == "user" && c.startsWith(Prefixes.TASK) && c.contains(']') -> TaskMessage(vm, message, agent)
        message.role == "user" -> UserMessage(vm, message, onEdit)
        message.role == "assistant" -> AssistantMessage(vm, message, agent, isLast)
    }
}

/**
 * A task another agent (usually Iris) handed this one: shown as a card from that agent, without
 * the engine's header, outside-content note and closing instruction.
 */
@Composable
private fun TaskMessage(vm: IrisViewModel, message: Message, agent: Agent?) {
    val c = message.content
    val end = c.indexOf(']')
    val from = c.substring(Prefixes.TASK.length, end).substringBefore(" — ").trim()
    var body = c.substring(end + 1)
    val at = body.indexOf(Prefixes.OUTSIDE_NOTE)
    val outside = at >= 0
    if (outside) {
        val close = body.indexOf(']', at)
        body = body.substring(0, at) + (if (close >= 0) body.substring(close + 1) else "")
    }
    body = body.trim().removeSuffix("When you are done, reply with a clear summary of the result.").trim()
    val sender = vm.agents.firstOrNull { it.name == from }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sender != null) Orb(sender, 26.dp, still = true) else Icon(Lucide.ClipboardList, C.accentHi, 16.dp)
            Txt("Task from $from", 13.5.sp, C.text, FontWeight.SemiBold)
            Txt(clock(message.createdAt), 11.sp, C.faint)
        }
        Column(
            Modifier.padding(top = 8.dp).fillMaxWidth().background(C.surface, RoundedCornerShape(Radius.md))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Markdown(body, size = 14.5f)
            if (outside) Txt("Written after reading web pages or connected services, so ${agent?.name ?: "the agent"} treats it with care.", 12.sp, C.faint)
        }
    }
}

/** A small centered status line the engine posted (routine, update, setup). */
@Composable
private fun Note(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: androidx.compose.ui.graphics.Color, text: () -> String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 520.dp).background(C.surface, RoundedCornerShape(Radius.md)).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, tint, 12.dp, Modifier.padding(top = 2.dp))
            Txt(text(), 12.sp, C.faint, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun UserMessage(vm: IrisViewModel, message: Message, onEdit: ((Message) -> Unit)?) {
    val overlays = LocalOverlays.current
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (a in message.attachments) {
            if (a.kind == "image") {
                val image by produceState<ImageBitmap?>(null, a.id) {
                    value = withContext(Dispatchers.IO) {
                        vm.attachment(message.threadId, a.id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                    }
                }
                image?.let {
                    Image(
                        it, a.name, contentScale = ContentScale.Crop,
                        modifier = Modifier.heightIn(max = 200.dp).widthIn(max = 240.dp).clip(RoundedCornerShape(Radius.md)),
                    )
                } ?: FileChip(a.name)
            } else FileChip(a.name)
        }
        if (message.content.isNotEmpty()) {
            val deep = message.content.startsWith(Prefixes.RESEARCH)
            val call = message.content.startsWith(Prefixes.VOICE)
            val time = remember(message.createdAt) { clock(message.createdAt) }
            val text = when {
                deep -> message.content.removePrefix(Prefixes.RESEARCH).trim()
                call -> message.content.removePrefix(Prefixes.VOICE).trim()
                else -> message.content
            }
            // A long press shows what you can do with it (like other chat apps).
            fun actions() = overlays.menu(null, buildList {
                add(MenuItem("Copy", Lucide.Copy) { copyToClipboard(context, text); vm.showToast("Copied") })
                if (onEdit != null) add(MenuItem("Edit and send again", Lucide.Pencil) { onEdit(message) })
            })
            Column(
                Modifier.widthIn(max = 310.dp)
                    .clip(ME_SHAPE).background(C.bubbleMe)
                    .pressLong(onLong = ::actions, longLabel = "Copy or edit") {}
                    .padding(start = 15.dp, end = 12.dp, top = 9.dp, bottom = 7.dp),
            ) {
                if (deep) {
                    Pill(Modifier.padding(bottom = 4.dp), Color.White.copy(alpha = 0.15f)) {
                        Icon(Lucide.Telescope, Color.White, 11.dp)
                        Txt("Deep research", 11.sp, Color.White, FontWeight.Medium)
                    }
                }
                if (call) {
                    Pill(Modifier.padding(bottom = 4.dp), Color.White.copy(alpha = 0.15f)) {
                        Icon(Lucide.Phone, Color.White, 11.dp)
                        Txt("Voice call", 11.sp, Color.White, FontWeight.Medium)
                    }
                }
                Box {
                    // Room for the time at the end of the last line (it sits on top).
                    BasicText(
                        remember(text, time) {
                            buildAnnotatedString {
                                append(text)
                                withStyle(SpanStyle(color = Color.Transparent, fontSize = 11.sp)) { append("\u2002\u2002$time") }
                            }
                        },
                        style = style(15.sp, Color.White, lineHeight = 22.sp),
                    )
                    Txt(time, 11.sp, Color.White.copy(alpha = 0.8f), modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 1.dp))
                }
            }
            // The one you may want to fix: one tap, no long press to discover.
            if (onEdit != null) Row(
                Modifier.offset(y = (-6).dp).press { onEdit(message) }.heightIn(min = 40.dp).padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Lucide.Pencil, C.faint, 12.dp)
                Txt("Edit", 12.5.sp, C.faint)
            }
        }
    }
}

@Composable
private fun FileChip(name: String) {
    Row(
        Modifier.background(C.elevated, RoundedCornerShape(Radius.sm))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Lucide.FileText, C.accentHi, 15.dp)
        Txt(name, 12.5.sp, C.text, maxLines = 1, modifier = Modifier.widthIn(max = 200.dp))
    }
}

@Composable
private fun AssistantMessage(vm: IrisViewModel, message: Message, agent: Agent?, isLast: Boolean) {
    val streaming = message.status == "streaming"
    // Replies from before tools existed have no rounds: show them as one.
    val rounds = message.rounds.ifEmpty { listOf(Round(message.reasoning, message.content)) }
    val lastRound = rounds.last()
    val idle = streaming && lastRound.content.isEmpty() && lastRound.reasoning.isEmpty() && lastRound.tools.isEmpty()
    // The steps fold into one line; only the plan, answers and a question for you stay out.
    // (A step that waits for your OK is asked about above the message box.)
    val asks = lastRound.tools.isNotEmpty() && lastRound.tools.all { it.name == "ask_user" }
    val finalIdx = if (lastRound.tools.isEmpty() || asks) rounds.size - 1 else rounds.size
    val before = rounds.subList(0, finalIdx)
    val plan = remember(message.rounds) { planOf(rounds) }
    // Text it already gave as an answer, before it had to finish its plan.
    val said = saidEarlier(before)
    val work = remember(message.rounds) {
        before.filter { it !in said }.map { r -> if (r.tools.any { it.name == "update_plan" }) r.copy(tools = r.tools.filter { it.name != "update_plan" }) else r }
    }
    // What the user answered: their next message after this reply.
    val answer = if (!asks) null else remember(message.id) {
        derivedStateOf {
            vm.messages.asSequence().dropWhile { it.id != message.id }.drop(1)
                .firstOrNull { it.role == "user" && !fromEngine(it.content) }?.content
        }
    }.value
    val spokenTo = remember(message.id) {
        vm.messages.lastOrNull { it.role == "user" && it.id < message.id }?.content?.startsWith(Prefixes.VOICE) == true
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (plan != null) PlanCard(plan, streaming)
        if (work.any { it.tools.isNotEmpty() }) WorkCard(vm, message.id, work, streaming)
        for (r in said) Reply(r.content, spokenTo = spokenTo)
        if (finalIdx < rounds.size) {
            if (lastRound.reasoning.isNotEmpty()) Thinking(vm, lastRound.reasoning, streaming && lastRound.content.isEmpty())
            if (lastRound.content.isNotEmpty()) Reply(lastRound.content, streaming, spokenTo)
            if (asks) for (step in lastRound.tools) QuestionCard(vm, agent, step, answer, live = !streaming)
        }
        for (step in memories(rounds)) LearnedCard(vm, step, agent?.name ?: "Iris", streaming)
        if (idle) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.heightIn(min = 40.dp)) {
            Orb(agent, 26.dp, working = true)
            Shimmer(agent?.let { vm.statusLine(it.id) } ?: "Thinking…", 14.sp)
        }
        when (message.status) {
            "error" -> Row(
                Modifier.fillMaxWidth().background(C.dangerSoft, RoundedCornerShape(Radius.md)).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Lucide.CircleAlert, C.danger, 16.dp)
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Txt("The reply failed", 14.sp, C.danger, FontWeight.Medium)
                    SelectionContainer { Txt(message.error.orEmpty(), 13.sp, C.muted, lineHeight = 18.sp) }
                }
                if (isLast) Box(Modifier.heightIn(min = 48.dp).press { vm.regenerate() }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    Txt("Retry", 14.sp, C.text, FontWeight.Medium)
                }
            }
            "cancelled" -> Txt("Stopped", 12.5.sp, C.faint)
        }
        if (!streaming && message.content.isNotEmpty()) ReplyFooter(vm, message, isLast)
        // The room its buttons will take, so nothing moves when it's done.
        else if (streaming && lastRound.content.isNotEmpty() && lastRound.tools.isEmpty()) Box(Modifier.height(44.dp))
    }
}

/** When it was said; under the latest reply, what you can do with it. */
@Composable
private fun ReplyFooter(vm: IrisViewModel, message: Message, isLast: Boolean) {
    val time = remember(message.createdAt) { clock(message.createdAt) }
    if (!isLast) return Txt(time, 11.sp, C.faint)
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    // Pulled left, so the icon lines up with the text.
    Row(Modifier.height(44.dp).offset(x = (-14).dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(if (copied) Lucide.Check else Lucide.Copy, {
            copyToClipboard(context, copyText(message.content))
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            copied = true
        }, tint = if (copied) C.success else C.faint, size = 17.dp)
        IconButton(Lucide.RotateCcw, { vm.regenerate() }, size = 17.dp)
        Txt(time + (message.model?.let { " · ${modelName(it)}" } ?: ""), 11.sp, C.faint, maxLines = 1, modifier = Modifier.padding(start = 4.dp))
    }
}

fun copyToClipboard(context: Context, text: String) =
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("I.R.I.S.", text))

/** A chevron that turns to point down when its section is open. */
@Composable
fun Chevron(open: Boolean, tint: androidx.compose.ui.graphics.Color = C.faint) {
    val angle by animateFloatAsState(if (open) 90f else 0f, spring(dampingRatio = 0.8f, stiffness = 500f), label = "chevron")
    Icon(Lucide.ChevronRight, tint, 14.dp, Modifier.rotate(angle))
}

/**
 * An agent's question with answers to tap (its ask_user tool). Picking one, or typing your own,
 * sends it as your next message; once answered the card shows what you chose.
 */
@Composable
fun QuestionCard(vm: IrisViewModel, agent: Agent?, step: ToolStep, answer: String?, live: Boolean) {
    val a = remember(step.arguments) { args(step.arguments) }
    val question = (a?.get("question") as? JsonPrimitive)?.content.orEmpty()
    if (question.isEmpty() || agent == null) return
    val options = remember(a) {
        (a?.get("options") as? kotlinx.serialization.json.JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
    }
    val allowOther = (a?.get("allow_other") as? JsonPrimitive)?.content != "false"
    val open = answer == null && live && step.status == "done"
    var sending by remember { mutableStateOf(false) }
    var other by remember { mutableStateOf("") }
    val haptics = LocalHapticFeedback.current
    fun pick(text: String) {
        val value = text.trim()
        if (value.isEmpty() || sending || !open) return
        sending = true
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        vm.send(agent, value) { ok -> sending = false; if (ok) other = "" }
    }
    val shape = RoundedCornerShape(Radius.lg)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(C.surface, shape)
            .border(1.dp, if (open) C.accent.copy(alpha = 0.45f) else Color.Transparent, shape),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Lucide.MessageQuestion, C.accentHi, 18.dp, Modifier.padding(top = 1.dp))
            Txt(question, 14.5.sp, C.text, FontWeight.SemiBold, lineHeight = 20.sp)
        }
        options.forEachIndexed { i, o ->
            val chosen = answer != null && answer.trim() == o
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))
            Row(
                Modifier.fillMaxWidth()
                    .background(if (chosen) C.accentSoft else androidx.compose.ui.graphics.Color.Transparent)
                    .press(open && !sending) { pick(o) }
                    .heightIn(min = 54.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(30.dp)
                        .background(if (chosen) C.accent else androidx.compose.ui.graphics.Color.Transparent, RoundedCornerShape(Radius.sm))
                        .border(1.dp, if (chosen) C.accent else C.lineStrong, RoundedCornerShape(Radius.sm)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (chosen) Icon(Lucide.Check, C.onAccent, 14.dp)
                    else Txt(('A' + i).toString(), 12.sp, C.muted, FontWeight.SemiBold)
                }
                Txt(o, 14.sp, if (open || chosen) C.text else C.faint, lineHeight = 19.sp, modifier = Modifier.weight(1f))
            }
        }
        if (open && allowOther) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))
            Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.foundation.text.BasicTextField(
                    value = other,
                    onValueChange = { other = it },
                    enabled = !sending,
                    singleLine = true,
                    textStyle = style(14.sp, C.text),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(C.accentHi),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Send,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { pick(other) }),
                    modifier = Modifier.weight(1f).padding(vertical = 10.dp),
                    decorationBox = { inner ->
                        Box {
                            if (other.isEmpty()) Txt("Type your own answer", 14.sp, C.faint)
                            inner()
                        }
                    },
                )
                if (sending) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Spinner(15.dp) }
                else IconButton(Lucide.CornerDownLeft, { pick(other) }, if (other.isBlank()) C.faint else C.accentHi, 16.dp)
            }
        } else if (answer != null && options.none { it == answer.trim() }) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.line))
            Row(
                Modifier.fillMaxWidth().background(C.accentSoft).padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Lucide.Check, C.accentHi, 15.dp)
                Txt(answer, 14.sp, C.text, maxLines = 3)
            }
        }
    }
}

private val ME_SHAPE = RoundedCornerShape(Radius.lg, Radius.lg, Radius.sm, Radius.lg)

/**
 * What the agent said, straight on the background with no bubble: the full width of the phone
 * for reading. A report has its details folded under it.
 */
@Composable
private fun Reply(text: String, live: Boolean = false, spokenTo: Boolean = false) {
    val parts = remember(text) { splitDetails(text) }
    val details = parts.details
    if (parts.spoken.isNotEmpty()) SelectionContainer(Modifier.fillMaxWidth()) { Markdown(parts.spoken, live = live && details == null) }
    if (details == null || details.isEmpty() && !live) return
    // Nothing but details: then they are the answer.
    if (parts.spoken.isEmpty()) return SelectionContainer(Modifier.fillMaxWidth()) { Markdown(details, live = live) }
    // (On a call the first part was said aloud; the rest is meant for the screen, so it starts open.)
    var open by rememberSaveable { mutableStateOf(spokenTo) }
    Column {
        FoldLine(open, { open = !open }) {
            if (live) Shimmer("Writing the details…", 13.5.sp) else Txt("Details", 13.5.sp, C.muted, FontWeight.Medium)
        }
        Fold(open) { Indented { SelectionContainer { Markdown(details, live = live) } } }
    }
}

/** What unfolds under a line, set in from it by a thin rule. */
@Composable
fun Indented(content: @Composable () -> Unit) = Box(
    Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp).drawBehind {
        drawRect(C.lineStrong, Offset(7.dp.toPx(), 0f), androidx.compose.ui.geometry.Size(1.dp.toPx(), size.height))
    }.padding(start = 20.dp),
) { content() }

private val CLOCK: DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT)
private fun clock(ms: Long): String = CLOCK.format(Date(ms))
