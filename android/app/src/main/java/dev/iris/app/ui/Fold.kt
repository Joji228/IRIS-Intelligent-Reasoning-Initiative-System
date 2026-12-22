package dev.iris.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * The chat is anchored at its bottom, so something that unfolds would push the line you just
 * tapped upwards. The chat provides this: it takes up the pixels a fold grows by, so what's
 * above stays where it is and the content opens downwards, under your finger.
 */
val LocalStayPut = staticCompositionLocalOf<(Int) -> Unit> { {} }

/** Content that unfolds in place, gently, and is gone from the screen (and memory) when folded. */
@Composable
fun Fold(open: Boolean, content: @Composable () -> Unit) {
    val k = remember { Animatable(if (open) 1f else 0f) }
    var full by remember { mutableIntStateOf(0) }
    var there by remember { mutableStateOf(open) }
    val stay = LocalStayPut.current
    LaunchedEffect(open) {
        if (k.targetValue == (if (open) 1f else 0f) && !k.isRunning && there == open) return@LaunchedEffect
        if (open) {
            there = true
            withTimeoutOrNull(500) { snapshotFlow { full }.first { it > 0 } }
        }
        var last = (full * k.value).roundToInt()
        k.animateTo(if (open) 1f else 0f, tween(if (open) 240 else 180, easing = Motion.ease)) {
            val now = (full * value).roundToInt()
            if (now != last) stay(now - last)
            last = now
        }
        if (!open) {
            there = false
            full = 0
        }
    }
    if (there) Box(
        Modifier.clipToBounds().layout { m, c ->
            val p = m.measure(c)
            if (p.height != full) full = p.height
            layout(p.width, (p.height * k.value).roundToInt()) { p.place(0, 0) }
        }.graphicsLayer { alpha = k.value },
    ) { content() }
}

/** A quiet line in the chat that opens something: icon, words, a chevron. */
@Composable
fun FoldLine(open: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) = Row(
    modifier.semantics { stateDescription = if (open) "Open" else "Closed" }.press(onClick = onClick)
        .heightIn(min = 40.dp).widthIn(min = 48.dp).padding(horizontal = 2.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    content()
    Chevron(open)
}
