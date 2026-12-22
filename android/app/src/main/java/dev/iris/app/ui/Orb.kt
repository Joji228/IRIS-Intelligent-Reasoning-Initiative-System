package dev.iris.app.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.iris.app.data.ACTS
import dev.iris.app.data.Act
import dev.iris.app.data.Agent
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.NUDGES
import dev.iris.app.data.OrbState
import dev.iris.app.data.POKES
import dev.iris.app.data.orbState
import dev.iris.app.data.pickAct
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * An agent's face, drawn like AgentAvatar.svelte: a small planet in the agent's color with eyes
 * and a ring a star runs around. Its state (thinking, searching, working, waiting, done,
 * failed, asleep…) sets the faces it morphs between and how it moves. With nothing to do it
 * rests, and now and then does something small (ACTS): a resting orb isn't drawn again at all.
 *
 * Looking somewhere is one pose: the eyes go first, the head follows. Movements sit on their
 * own layers (the body, the face on the sphere, the ring) and start and end at rest; one that
 * is cut short glides back. All of it is worked out from one shared clock while drawing, so
 * moving never recomposes.
 */
@Composable
fun Orb(
    agent: Agent?,
    size: Dp,
    modifier: Modifier = Modifier,
    working: Boolean = false,
    waiting: Boolean = false,
    mood: String? = null,
    activity: String? = null,
    unread: Boolean = false,
    sleepy: Boolean = false,
    /** A small chip on the orb's corner with an icon for the step it's on. */
    chip: Boolean = false,
    /** Just the face, not moving (in lists of past messages). */
    still: Boolean = false,
    /** A tap makes it react. */
    poke: Boolean = false,
) {
    val clocks = LocalOrbClock.current
    if (!clocks.begun) return Spacer(modifier.size(size))
    val state = orbState(activity, mood, working, waiting, unread, sleepy)
    val color = agent?.color.orEmpty()
    val tint = remember(color) { Shades(parseColor(color)) }
    val moves = !still && !clocks.still
    val motion = remember { OrbMotion() }

    // Moving only for as long as the state has something to show; then it rests.
    var active by remember { mutableStateOf(state.busy) }
    var waking by remember { mutableStateOf(false) }
    var act by remember { mutableStateOf<Act?>(null) }
    LaunchedEffect(state, moves) {
        val was = motion.state
        motion.enter(state, clocks.now())
        if (!moves) { active = false; act = null; return@LaunchedEffect }
        if (was == null && state == OrbState.Idle) return@LaunchedEffect
        active = true
        waking = was == OrbState.Sleeping
        try {
            if (waking) delay(1300)
            waking = false
            RESTS_AFTER[state]?.let { delay(it); active = false }
        } finally { waking = false }
    }
    // Its small acts.
    suspend fun play(a: Act, morph: FaceMorph) = coroutineScope {
        motion.begin(a, clocks.now())
        act = a
        try {
            launch {
                var at = 0
                for ((t, name) in a.faces) { delay((t - at).toLong()); at = t; launch { morph.go(FACES.getValue(name)) } }
            }
            delay(a.ms.toLong())
        } finally {
            motion.end(clocks.now())
            act = null
        }
    }
    var poked by remember { mutableIntStateOf(0) }
    // The face: cycles through the state's pool, morphing from one to the next.
    val morph = remember { FaceMorph(FACES.getValue(POOLS.getValue(state)[0])) }
    LaunchedEffect(state, waking, moves, poked) {
        val pool = POOLS.getValue(state)
        if (!moves) return@LaunchedEffect morph.set(FACES.getValue(pool[0]))
        if (poked > 0 && motion.poked != poked) { motion.poked = poked; play(pickAct(POKES, Random.nextFloat()), morph) }
        morph.go(FACES.getValue(if (waking) "wide" else pool[0]))
        if (waking || state == OrbState.Sleeping) return@LaunchedEffect
        val quiet = state == OrbState.Idle || state == OrbState.Unread
        launch {
            while (true) {
                // The more orbs there are to see, the rarer each one's turn.
                val crowd = if (quiet) (clocks.shown.intValue / 2f).coerceIn(1f, 4f) else 1f
                delay(((if (state == OrbState.Idle) 5000 + Random.nextInt(9000) else if (quiet) 3500 + Random.nextInt(5000) else 1600 + Random.nextInt(3800)) * crowd).toLong())
                snapshotFlow { clocks.awake }.first { it }
                // Busy orbs have their own movement: they only blink.
                play(if (state == OrbState.Idle) pickAct(ACTS, Random.nextFloat()) else if (quiet) pickAct(NUDGES, Random.nextFloat()) else ACTS[0], morph)
                if (quiet) launch { morph.go(FACES.getValue(pool[0])) }
            }
        }
        if (pool.size < 2 || quiet) return@LaunchedEffect
        var i = 0
        while (true) {
            delay(((HOLD[state] ?: 2200) * (0.75f + Random.nextFloat() * 0.6f)).toLong())
            snapshotFlow { clocks.awake }.first { it }
            // Reading sweeps left-right in order; everything else picks freely.
            i = if (state == OrbState.Reading || state == OrbState.Celebrate) (i + 1) % pool.size
            else Random.nextInt(pool.size).let { if (it == i) (it + 1) % pool.size else it }
            launch { morph.go(FACES.getValue(pool[i])) }
            // Once it's done or gave up, it settles on its first face.
            if (!active) { morph.go(FACES.getValue(pool[if (state == OrbState.Failed) 1 else 0])); break }
        }
    }

    DisposableEffect(clocks) { clocks.shown.intValue++; onDispose { clocks.shown.intValue-- } }
    val moving = moves && (active || act != null || waking)
    // One-off movements get every frame; steady work is just as smooth at half of them.
    val quick = act != null || waking || state in QUICK
    DisposableEffect(moving, quick) {
        val users = if (quick) clocks.fastUsers else clocks.slowUsers
        if (moving) users.intValue++
        onDispose { if (moving) users.intValue-- }
    }

    val detailed = size >= 26.dp
    Box(
        modifier.size(size).then(
            if (poke) Modifier.pointerInput(Unit) { detectTapGestures { if (motion.state == OrbState.Idle || motion.state == OrbState.Unread) poked++ } } else Modifier,
        ),
    ) {
        Canvas(Modifier.matchParentSize()) {
            if (moving) (if (quick) clocks.fast else clocks.slow).floatValue
            val now = clocks.now()
            motion.update(now, moving, if (waking) WAKE else null)
            val u = now - motion.since
            val s = this.size.minDimension / 64f
            val ringR = this.size.minDimension / 2 + 2.dp.toPx()
            if (state == OrbState.Waiting) {
                val a = if (moving) 0.2f + 0.8f * wave(u / 1.4f + 0.5f) else 1f
                drawCircle(C.warn.copy(alpha = a), radius = ringR, style = Stroke(2.dp.toPx()))
            } else if (state.busy) {
                rotate(360f * ((u / 1.6f) % 1f)) { drawCircle(RAINBOW_SWEEP, radius = ringR, style = Stroke(2.dp.toPx())) }
            }
            scale(s, s, pivot = Offset.Zero) {
                planet(state, motion, morph, tint, detailed, u)
                if (detailed) effect(state, act?.name, u, now - motion.actSince, moving, tint.ring)
            }
        }
        if (chip && state.busy && size >= 34.dp) OrbChip(state, activity, clocks.slow)
    }
}

/** An agent's orb with everything the app knows about it (run, mood, unread, away). */
@Composable
fun AgentOrb(vm: IrisViewModel, agent: Agent, size: Dp, modifier: Modifier = Modifier, chip: Boolean = false, poke: Boolean = false) = Orb(
    agent, size, modifier,
    working = vm.isWorking(agent.id),
    waiting = vm.isWaiting(agent.id),
    mood = vm.moods[agent.id],
    activity = vm.activityOf(agent.id),
    unread = vm.unread[agent.id] == true,
    sleepy = vm.sleepy,
    chip = chip,
    poke = poke,
)

/** The shades of an orb, all from the agent's one color. */
private class Shades(val ring: Color) {
    val shell = mix(ring, 0.82f, Color(0xFF14141F))
    val band = mix(ring, 0.62f, INK)
    val face = mix(ring, 0.24f, INK)
    val back = mix(ring, 0.48f, Color(0xFF101018))
}

// ---- faces -------------------------------------------------------------------------------

/*
 * A face as numbers, so two can be blended: each eye's [scaleX, scaleY, rotate°, dx, dy]
 * (0–4 left, 5–9 right), the brows' left and right rotation and lift (10–12) and opacity (13),
 * how much of each eye style shows (14–18: open pills, smiling arcs, closed lines, stars,
 * crosses), and where the head turns to (19–21: x, y, tilt°).
 */
private const val N = 22
private const val HEAD = 19
private val STYLES = listOf("open", "happy", "closed", "star", "cross")

private fun face(
    eyes: String = "open",
    l: FloatArray = eye(),
    r: FloatArray = eye(),
    brows: FloatArray? = null,
    /** Left out, the head follows the eyes, a bit less far. */
    head: FloatArray? = null,
) = FloatArray(N).also {
    l.copyInto(it, 0)
    r.copyInto(it, 5)
    it[10] = brows?.get(0) ?: 0f
    it[11] = brows?.get(1) ?: 0f
    it[12] = brows?.get(2) ?: 1.5f
    it[13] = if (brows != null) 1f else 0f
    it[14 + STYLES.indexOf(eyes)] = 1f
    (head ?: floatArrayOf((l[3] + r[3]) / 2 * 1.1f, (l[4] + r[4]) / 2 * 0.7f, 0f)).copyInto(it, HEAD)
}

private fun eye(sx: Float = 1f, sy: Float = 1f, rot: Float = 0f, dx: Float = 0f, dy: Float = 0f) = floatArrayOf(sx, sy, rot, dx, dy)
private fun of(a: Float, b: Float, c: Float) = floatArrayOf(a, b, c)
private fun both(sx: Float = 1f, sy: Float = 1f, dx: Float = 0f, dy: Float = 0f, brows: FloatArray? = null, eyes: String = "open", head: FloatArray? = null) =
    face(eyes, eye(sx, sy, 0f, dx, dy), eye(sx, sy, 0f, dx, dy), brows, head)

private val FACES = mapOf(
    "neutral" to face(),
    "soft" to both(1f, 0.86f, 0f, 0.4f),
    "glanceLeft" to face(l = eye(dx = -2f), r = eye(0.94f, dx = -2f)),
    "glanceRight" to face(l = eye(0.94f, dx = 2f), r = eye(dx = 2f)),
    "curious" to face(l = eye(1.08f, 1.1f, 0f, 0.6f, -0.4f), r = eye(0.96f, 0.78f, 0f, 0.6f, 0.4f), brows = of(-6f, 10f, -1.4f), head = of(1f, -0.6f, 5f)),
    "wide" to both(1.12f, 1.12f, brows = of(-8f, 8f, -2.2f)),
    "pondering" to both(0.95f, 0.9f, 1.8f, -2.4f, of(-10f, 0f, -1.6f)),
    "ponderLeft" to both(0.95f, 0.9f, -1.8f, -2.2f, of(0f, 10f, -1.6f)),
    "focused" to both(1f, 0.8f, 0f, 0.4f, of(14f, -14f, 0.6f)),
    "determined" to face(l = eye(1.04f, 0.66f, -6f, 0f, 0.8f), r = eye(1.04f, 0.66f, 6f, 0f, 0.8f), brows = of(20f, -20f, 1.2f)),
    "readingL" to both(1f, 0.72f, -1.6f, 1.2f, of(6f, -6f, 0.6f)),
    "readingR" to both(1f, 0.72f, 1.6f, 1.2f, of(6f, -6f, 0.6f)),
    "suspicious" to face(l = eye(1.04f, 0.42f, 0f, 0.8f, 0.6f), r = eye(1.04f, 0.5f, 0f, 0.8f, 0.6f), brows = of(4f, -12f, 0.8f)),
    "lookUp" to both(1f, 1f, 0.6f, -2.2f, of(-6f, 6f, -1.6f)),
    "worried" to both(0.92f, 0.9f, 0f, -0.6f, of(-16f, 16f, -1.2f)),
    "happy" to both(eyes = "happy"),
    "proud" to face("happy", eye(1.06f, 1f, -6f, 0f, -0.6f), eye(1.06f, 1f, 6f, 0f, -0.6f), of(-8f, 8f, -1.6f)),
    "wink" to face(l = eye(1.06f, 1.06f), r = eye(1f, 0.14f, 0f, 0f, 0.8f), brows = of(-6f, 6f, -1.2f)),
    "sad" to face(l = eye(1f, 0.6f, 14f, 0f, 1.4f), r = eye(1f, 0.6f, -14f, 0f, 1.4f), brows = of(-18f, 18f, -0.6f)),
    "starry" to both(eyes = "star", brows = of(-8f, 8f, -2f)),
    "dizzy" to both(eyes = "cross", brows = of(-14f, 14f, -0.8f)),
    "squeezed" to face("closed", eye(1f, 1f, 12f), eye(1f, 1f, -12f), of(18f, -18f, 1f), of(0f, 0.8f, 0f)),
    "drowsy" to both(1f, 0.36f, 0f, 1.4f),
    "asleep" to both(eyes = "closed", head = of(-0.6f, 1.8f, 0f)),
    "bliss" to face("closed", eye(1f, 1f, -8f), eye(1f, 1f, 8f), of(-8f, 8f, -1.8f)),
    "upLeft" to both(1f, 1f, -2f, -2f, of(-6f, 6f, -1.8f)),
    "upRight" to both(1f, 1f, 2f, -2f, of(-6f, 6f, -1.8f)),
    "lookDown" to both(1f, 0.9f, 0f, 2f),
    "dazed" to both(0.9f, 0.9f, brows = of(-10f, 10f, -1.6f), eyes = "cross", head = of(0f, 0.6f, -5f)),
)

/** Faces each state cycles through (the first is shown first). */
private val POOLS = mapOf(
    OrbState.Idle to listOf("neutral"),
    OrbState.Sleeping to listOf("asleep"),
    OrbState.Thinking to listOf("pondering", "ponderLeft", "soft", "pondering"),
    OrbState.Searching to listOf("curious", "glanceLeft", "wide", "glanceRight", "focused"),
    OrbState.Reading to listOf("readingL", "readingR"),
    OrbState.Working to listOf("focused", "determined", "focused", "readingR", "readingL"),
    OrbState.Team to listOf("neutral", "happy", "glanceLeft"),
    OrbState.Reviewing to listOf("suspicious", "focused", "suspicious", "readingR"),
    OrbState.Compacting to listOf("squeezed", "determined", "squeezed", "focused"),
    OrbState.Waiting to listOf("lookUp", "worried", "lookUp", "soft"),
    OrbState.Designing to listOf("curious", "wide", "happy", "pondering"),
    OrbState.Celebrate to listOf("happy", "starry", "proud", "wink"),
    OrbState.Failed to listOf("dizzy", "sad", "worried", "sad"),
    OrbState.Unread to listOf("wide"),
    OrbState.Spawn to listOf("starry", "happy"),
    OrbState.Spin to listOf("happy"),
)

/** How long each face holds in a state (ms, before a little random jitter). */
private val HOLD = mapOf(
    OrbState.Reading to 900, OrbState.Searching to 1300, OrbState.Working to 1900, OrbState.Thinking to 2400,
    OrbState.Celebrate to 900, OrbState.Waiting to 2600, OrbState.Compacting to 1100,
)

/** After how long (ms) a state has shown what it has to show, and the orb rests. */
private val RESTS_AFTER = mapOf(
    OrbState.Idle to 500L, OrbState.Sleeping to 10_800L, OrbState.Celebrate to 1700L, OrbState.Failed to 5700L,
    OrbState.Unread to 4800L, OrbState.Spawn to 1500L,
)

private val QUICK = setOf(OrbState.Celebrate, OrbState.Spawn, OrbState.Spin, OrbState.Failed)

/** Glides from one face to the next: the eyes lead, the head follows a little later. */
private class FaceMorph(start: FloatArray) {
    private var from = start
    private var to = start
    private val eyes = Animatable(1f)
    private val head = Animatable(1f)
    private val now = FloatArray(N)

    fun current(): FloatArray {
        val e = eyes.value
        val h = head.value
        for (i in 0 until N) now[i] = from[i] + (to[i] - from[i]) * (if (i >= HEAD) h else e)
        return now
    }

    suspend fun set(target: FloatArray) {
        from = target
        to = target
        eyes.snapTo(1f)
        head.snapTo(1f)
    }

    suspend fun go(target: FloatArray) {
        if (target === to) return
        val at = current().copyOf()
        coroutineScope {
            eyes.snapTo(0f)
            head.snapTo(0f)
            from = at
            to = target
            launch { eyes.animateTo(1f, tween(260, easing = LEAD)) }
            head.animateTo(1f, tween(550, 30, FOLLOW))
        }
    }
}

private val LEAD = CubicBezierEasing(0.3f, 1.2f, 0.5f, 1f)
private val FOLLOW = CubicBezierEasing(0.3f, 1.15f, 0.45f, 1f)

// ---- motion ------------------------------------------------------------------------------

/**
 * A movement in key poses: when (0–1), dx, dy, scaleX, scaleY, rotation°, and how it gets to
 * the next one (0 gently in and out, 1 slowing down, 2 speeding up, 3 at once).
 */
private class Track(val seconds: Float, vararg val keys: FloatArray) {
    fun at(time: Float, out: FloatArray, times: Int = 1) {
        val whole = time / seconds
        val p = if (times > 0 && whole >= times) 1f else whole % 1f
        var i = 0
        while (i < keys.size - 2 && p > keys[i + 1][0]) i++
        val a = keys[i]
        val b = keys[i + 1]
        val x = ((p - a[0]) / (b[0] - a[0])).coerceIn(0f, 1f)
        val k = when (a.getOrElse(6) { 0f }) { 1f -> 1 - (1 - x) * (1 - x); 2f -> x * x; 3f -> if (x < 1f) 0f else 1f; else -> x * x * (3 - 2 * x) }
        for (n in 0 until 5) out[n] = a[n + 1] + (b[n + 1] - a[n + 1]) * k
    }
}

private fun k(p: Float, dx: Float = 0f, dy: Float = 0f, sx: Float = 1f, sy: Float = 1f, rot: Float = 0f, ease: Float = 0f) = floatArrayOf(p, dx, dy, sx, sy, rot, ease)

// The body (it stands on its underside).
private fun hop(s: Float) = Track(s, k(0f), k(0.16f, sx = 1.09f, sy = 0.88f, ease = 1f), k(0.42f, dy = -8f, sx = 0.97f, sy = 1.04f, ease = 2f), k(0.64f, sx = 0.98f, sy = 1.03f, ease = 1f), k(0.73f, sx = 1.08f, sy = 0.9f), k(0.87f, sx = 0.985f, sy = 1.02f), k(1f))
private val TILT = Track(1.8f, k(0f), k(0.28f, rot = 10f), k(0.66f, rot = 10f), k(1f))
private val HULA = Track(2.4f, k(0f), k(0.14f, -1.6f, rot = -4f), k(0.32f, 1.6f, rot = 4f), k(0.5f, -1.6f, rot = -4f), k(0.68f, 1.6f, rot = 4f), k(0.84f, -0.6f, rot = -1.5f), k(1f))
private val YAWN = Track(2.5f, k(0f), k(0.18f, sx = 1.04f, sy = 0.95f), k(0.42f, sx = 0.95f, sy = 1.09f, rot = -3f), k(0.62f, sx = 0.95f, sy = 1.09f, rot = -3f), k(0.8f, sx = 1.03f, sy = 0.97f), k(1f))
private val STARTLE = Track(2.9f, k(0f), k(0.66f, ease = 1f), k(0.72f, dy = -5f, sx = 0.94f, sy = 1.08f, ease = 2f), k(0.82f, sx = 1.07f, sy = 0.92f), k(0.92f, sx = 0.99f, sy = 1.01f), k(1f))
private val WAKE = Track(1f, k(0f, ease = 1f), k(0.28f, dy = -5f, sx = 0.93f, sy = 1.1f, ease = 2f), k(0.56f, sx = 1.07f, sy = 0.92f), k(0.8f, sx = 0.99f, sy = 1.02f), k(1f))
private val HUM = Track(2.6f, k(0f), k(0.12f, rot = -6f), k(0.3f, rot = 6f), k(0.48f, rot = -6f), k(0.66f, rot = 6f), k(0.84f, rot = -6f), k(1f))
private val SNEEZE = Track(1.3f, k(0f), k(0.22f, sx = 0.97f, sy = 1.05f), k(0.3f, sx = 0.98f, sy = 1.03f), k(0.5f, sx = 0.93f, sy = 1.11f, rot = -4f, ease = 2f), k(0.58f, sx = 1.15f, sy = 0.8f, rot = 7f, ease = 1f), k(0.76f, sx = 0.97f, sy = 1.04f), k(1f))
private val SQUISH = Track(0.75f, k(0f, ease = 1f), k(0.22f, sx = 1.14f, sy = 0.8f), k(0.48f, dy = -2.5f, sx = 0.94f, sy = 1.08f), k(0.72f, sx = 1.04f, sy = 0.96f), k(1f))
private val NUDGE = Track(1.1f, k(0f), k(0.14f, sx = 1.07f, sy = 0.91f, ease = 1f), k(0.34f, dy = -5f, rot = -8f), k(0.54f, dy = -3f, rot = 8f, ease = 2f), k(0.7f, sx = 1.06f, sy = 0.93f, rot = -2f), k(1f))
private val MUSE = Track(5f, k(0f), k(0.25f, rot = -4f), k(0.5f), k(0.75f, rot = 4f), k(1f))
private val TYPE = Track(1.2f, k(0f), k(0.22f, sx = 1.02f, sy = 0.965f), k(0.5f), k(0.72f, sx = 1.012f, sy = 0.98f), k(1f))
private val SQUEEZE = Track(1.5f, k(0f), k(0.14f, sx = 0.97f, sy = 1.05f, ease = 2f), k(0.38f, sx = 1.12f, sy = 0.8f), k(0.52f, sx = 1.12f, sy = 0.8f, ease = 1f), k(0.7f, sx = 0.97f, sy = 1.04f), k(1f))
private val WAIT = Track(2.4f, k(0f), k(0.08f, sx = 1.05f, sy = 0.94f, ease = 1f), k(0.22f, dy = -4.5f, ease = 2f), k(0.34f, sx = 1.05f, sy = 0.94f), k(0.46f), k(1f))
private val SPAWN = Track(1.1f, k(0f, dy = -12f, sx = 0f, sy = 0f, ease = 1f), k(0.38f, dy = -9f, sx = 1.02f, sy = 1.06f, ease = 2f), k(0.56f, sx = 1.12f, sy = 0.86f, ease = 1f), k(0.76f, dy = -1.5f, sx = 0.97f, sy = 1.04f), k(1f))
private val HOP = hop(0.9f)
private val HOP_SLOW = hop(1.8f)
private val HOP_TWICE = hop(0.8f)

// The ring: loose, it comes along a moment later.
private fun ringHop(s: Float) = Track(s, k(0f), k(0.16f, ease = 1f), k(0.32f, dy = 3f, rot = -3f), k(0.56f, dy = -2.6f, rot = 5f, ease = 2f), k(0.76f, dy = 2.2f, rot = -4f), k(0.9f, dy = -0.6f, rot = 1.5f), k(1f))
private val RING_HOP = ringHop(0.9f)
private val RING_HOP_SLOW = ringHop(1.8f)
private val RING_HOP_TWICE = ringHop(0.8f)
private val RING_SQUEEZE = ringHop(1.5f)
private val RING_TILT = Track(1.8f, k(0f), k(0.2f, rot = -8f), k(0.42f, rot = 3f), k(0.66f, rot = 3f), k(0.82f, rot = 6f), k(1f))
private val RING_HULA = Track(2.4f, k(0f), k(0.14f, rot = 20f), k(0.32f, rot = -9f), k(0.5f, rot = 20f), k(0.68f, rot = -9f), k(0.84f, rot = 8f), k(1f))
private val RING_SPIN = Track(1.3f, k(0f), k(0.3f, rot = 9f), k(0.66f, rot = -7f), k(0.86f, rot = 2f), k(1f))
private val RING_SNEEZE = Track(1.3f, k(0f), k(0.52f, ease = 1f), k(0.64f, dy = -3f, rot = 16f), k(0.78f, rot = -8f), k(0.9f, rot = 3f), k(1f))
private val RING_WAIT = Track(2.4f, k(0f), k(0.08f, ease = 1f), k(0.17f, dy = 1.8f), k(0.3f, dy = -1.6f, rot = 3f), k(0.42f, dy = 1f, rot = -2f), k(0.54f), k(1f))
private val RING_DROOP = Track(0.8f, k(0f, ease = 2f), k(0.55f, dy = 5f, rot = 15f), k(0.75f, dy = 3.4f, rot = 10f), k(1f, dy = 4f, rot = 12f))
private val RING_SPAWN = Track(1.1f, k(0f, sx = 0f, sy = 0f, rot = -50f), k(0.4f, sx = 0f, sy = 0f, rot = -50f, ease = 1f), k(0.72f, sx = 1.08f, sy = 1.08f, rot = 8f), k(0.88f, sx = 0.98f, sy = 0.98f, rot = -3f), k(1f))

// The face on the sphere.
private val DUCK = Track(2.1f, k(0f), k(0.22f, dy = 10f), k(0.68f, dy = 10f, ease = 1f), k(0.88f), k(1f))
private val NOD = Track(2.9f, k(0f), k(0.24f, dy = 2.5f), k(0.34f, dy = 1.2f), k(0.66f, dy = 6f, rot = 6f, ease = 1f), k(0.76f), k(1f))
private fun turn(s: Float) = Track(s, k(0f), k(0.06f, ease = 2f), k(0.34f, 30f, sx = 0.4f, ease = 3f), k(0.4f, -33f, sx = 0.4f, ease = 1f), k(0.82f, 1.4f), k(0.94f), k(1f))
private val TURN = turn(1.3f)
private val TURN_SLOW = turn(3.6f)
private val SHAKE = Track(0.9f, k(0f), k(0.18f, -3.5f, sx = 0.95f), k(0.38f, 3.5f, sx = 0.95f), k(0.58f, -3.5f, sx = 0.95f), k(0.78f, 3.5f, sx = 0.95f), k(1f))

private val REST = floatArrayOf(0f, 0f, 1f, 1f, 0f)

/** How an orb is held right now, and what's left of a movement that was cut short. */
private class OrbMotion {
    var state: OrbState? = null
    var since = 0f
    var act: String? = null
    var actSince = 0f
    var poked = 0

    val body = REST.copyOf()
    val ring = REST.copyOf()
    val turn = REST.copyOf()
    private val left = Array(3) { FloatArray(5) }
    private var cutAt = -1f

    private fun cut(now: Float) {
        for ((i, layer) in listOf(body, ring, turn).withIndex()) for (n in 0 until 5) left[i][n] = layer[n] - REST[n]
        cutAt = now
    }

    fun enter(next: OrbState, now: Float) {
        if (state == next) return
        if (state != null) cut(now)
        state = next
        since = now
    }

    fun begin(a: Act, now: Float) { if (state?.busy != true) cut(now); act = a.name; actSince = now }
    fun end(now: Float) { if (state?.busy != true) cut(now); act = null }

    fun update(now: Float, moving: Boolean, wake: Track?) {
        REST.copyInto(body); REST.copyInto(ring); REST.copyInto(turn)
        val u = now - since
        val a = now - actSince
        if (wake != null) { wake.at(u, body); RING_HOP.at(u, ring) }
        else if (moving) when (act) {
            null, "blink", "blink2", "look", "wonder", "twinkle", "orbit", "comet" -> busy(u)
            "drift" -> body[1] = -2f * wave(a / 4.2f)
            "tilt" -> { TILT.at(a, body); RING_TILT.at(a, ring) }
            "hop" -> { HOP.at(a, body); RING_HOP.at(a, ring) }
            "hula" -> { HULA.at(a, body); RING_HULA.at(a, ring) }
            "peek" -> DUCK.at(a, turn)
            "yawn" -> YAWN.at(a, body)
            "doze" -> { NOD.at(a, turn); STARTLE.at(a, body) }
            "spin" -> { TURN.at(a, turn); RING_SPIN.at(a, ring) }
            "hum" -> HUM.at(a, body)
            "sneeze" -> { SNEEZE.at(a, body); RING_SNEEZE.at(a, ring) }
            "squish" -> { SQUISH.at(a, body); RING_HOP.at(a, ring) }
            "nudge" -> { NUDGE.at(a, body); RING_HOP.at(a, ring) }
        }
        // How a state holds itself, moving or not.
        when (state) {
            OrbState.Reviewing -> { body[4] += 6f; body[2] *= 1.03f; body[3] *= 1.03f }
            OrbState.Failed -> {
                body[1] += 1.5f; body[2] *= 1.04f; body[3] *= 0.94f
                if (!moving) RING_DROOP.at(9f, ring)
            }
            OrbState.Sleeping -> { body[1] += 1.5f; body[4] -= 5f }
            else -> {}
        }
        val x = (now - cutAt) / 0.35f
        if (moving && cutAt >= 0 && x < 1f) {
            val r = (1 - x) * (1 - x)
            for (n in 0 until 5) { body[n] += left[0][n] * r; ring[n] += left[1][n] * r; turn[n] += left[2][n] * r }
        }
    }

    private fun busy(u: Float) {
        when (state) {
            OrbState.Thinking -> MUSE.at(u, body, 0)
            OrbState.Working -> TYPE.at(u, body, 0)
            OrbState.Team -> TURN_SLOW.at((u - 0.5f).coerceAtLeast(0f), turn, 0)
            OrbState.Spin -> { TURN.at(u, turn, 2); RING_SPIN.at(u, ring, 2) }
            OrbState.Compacting -> { SQUEEZE.at(u, body, 0); RING_SQUEEZE.at(u, ring, 0) }
            OrbState.Waiting -> { WAIT.at(u, body, 0); RING_WAIT.at(u, ring, 0) }
            OrbState.Designing -> { HOP_SLOW.at(u, body, 0); RING_HOP_SLOW.at(u, ring, 0) }
            OrbState.Celebrate -> { HOP_TWICE.at(u, body, 2); RING_HOP_TWICE.at(u, ring, 2) }
            OrbState.Failed -> { SHAKE.at((u - 0.1f).coerceAtLeast(0f), turn); RING_DROOP.at(u, ring) }
            OrbState.Spawn -> { SPAWN.at(u, body); RING_SPAWN.at(u, ring) }
            OrbState.Sleeping -> wave(u / 5f).let { body[2] = 1f + 0.025f * it; body[3] = 1f + 0.045f * it }
            else -> {}
        }
        // Busy orbs hover.
        if (state?.busy == true) body[1] -= 2f * wave(u / 4.2f)
    }
}

/** Up and down again, starting and ending at 0. */
private fun wave(x: Float) = 0.5f - 0.5f * cos(2 * PI.toFloat() * x)

// ---- drawing -----------------------------------------------------------------------------

private inline fun DrawScope.held(m: FloatArray, pivot: Offset, crossinline draw: DrawScope.() -> Unit) = withTransform({
    translate(m[0], m[1])
    rotate(m[4], pivot)
    scale(m[2], m[3], pivot)
}) { draw() }

private val GROUND = Offset(32f, 52.5f)
private val HOOP = Offset(32f, 37f)
private val MIDDLE = Offset(30.5f, 32f)

private fun DrawScope.planet(state: OrbState, m: OrbMotion, morph: FaceMorph, c: Shades, ring: Boolean, u: Float) = held(m.body, GROUND) {
    val dim = state == OrbState.Sleeping
    // Where the star is on the ring: running round it while there's work, else at its place.
    val a = m.act
    val lap = when {
        a == "orbit" -> (drawnAt(m) / 1.9f).coerceAtMost(1f)
        state == OrbState.Celebrate -> if (u < 1.6f) (u / 0.8f) % 1f else 0f
        state == OrbState.Spawn -> (u / 1.1f).coerceAtMost(1f)
        !state.busy || state == OrbState.Waiting || state == OrbState.Compacting || state == OrbState.Spin -> 0f
        else -> (u / (if (state == OrbState.Thinking || state == OrbState.Reviewing) 3.6f else if (state == OrbState.Working) 1.6f else 2.2f)) % 1f
    }
    val behind = lap in 0.615f..0.955f
    if (ring) held(m.ring, HOOP) { hoop(c.back, back = true, dim); if (behind) star(m, lap, dim) }
    drawCircle(c.shell, radius = 21.5f, center = Offset(32f, 31f))
    drawPath(SHADE, SHADOW)
    rotate(-28f, pivot = Offset(34f, 34f)) { drawOval(c.band, topLeft = Offset(14f, 19f), size = Size(40f, 30f)) }
    drawPath(SHINE, Color.White.copy(alpha = 0.42f), style = Stroke(2.6f, cap = StrokeCap.Round))
    // The face moves across the sphere, never past its edge.
    val f = morph.current()
    if (abs(m.turn[0] + f[HEAD]) + abs(m.turn[1] + f[HEAD + 1]) > 3f) clipPath(SPHERE) { face(m, f, c.face) } else face(m, f, c.face)
    if (ring) held(m.ring, HOOP) { hoop(c.ring, back = false, dim); if (!behind) star(m, lap, dim) }
}

/** Seconds into the running act (kept by [OrbMotion.update]'s clock). */
private fun drawnAt(m: OrbMotion) = clockNow() - m.actSince

private fun DrawScope.face(m: OrbMotion, f: FloatArray, dark: Color) = held(m.turn, MIDDLE) {
    withTransform({
        translate(f[HEAD], f[HEAD + 1])
        rotate(f[HEAD + 2], MIDDLE)
        // Turned to the side, a face on a sphere looks narrower.
        scale(1f - abs(f[HEAD]) * 0.025f, 1f, MIDDLE)
    }) {
        drawCircle(dark, radius = 14.5f, center = Offset(30.5f, 33f))
        val t = drawnAt(m)
        val blink = when (m.act) {
            "blink", "blink2" -> {
                val p = (t / 0.26f).let { if (m.act == "blink2" && it < 2f) it % 1f else it }
                if (p >= 1f) 1f else if (p < 0.35f) 1f - 0.92f * (p / 0.35f) else if (p < 0.48f) 0.08f else 0.08f + 0.92f * ((p - 0.48f) / 0.52f)
            }
            else -> 1f
        }
        for (side in 0..1) {
            val o = side * 5
            val cx = if (side == 0) 26.2f else 36f
            val pivot = Offset(cx, 31.3f)
            withTransform({
                translate(f[o + 3], f[o + 4])
                rotate(f[o + 2], pivot = pivot)
                scale(f[o], f[o + 1], pivot = pivot)
            }) {
                for (style in 0..4) {
                    val shown = f[14 + style].coerceIn(0f, 1f)
                    if (shown <= 0.01f) continue
                    val white = Color.White.copy(alpha = shown)
                    when (style) {
                        0 -> scale(1f, blink, pivot = pivot) {
                            drawRoundRect(Color.White.copy(alpha = 0.2f * shown), Offset(cx - 3.9f, 25.5f), Size(7.8f, 11.6f), CornerRadius(3.9f))
                            drawRoundRect(white, Offset(cx - 2.8f, 26.6f), Size(5.6f, 9.4f), CornerRadius(2.8f))
                        }
                        1 -> drawPath(HAPPY[side], white, style = Stroke(2.6f, cap = StrokeCap.Round))
                        2 -> drawPath(CLOSED[side], white, style = Stroke(2.2f, cap = StrokeCap.Round))
                        3 -> withTransform({ rotate(-45f * (1 - shown), pivot); scale(shown, shown, pivot) }) { drawPath(EYE_STAR[side], white) }
                        4 -> {
                            drawLine(white, Offset(cx - 2.6f, 28.7f), Offset(cx + 2.6f, 33.9f), 2.3f, StrokeCap.Round)
                            drawLine(white, Offset(cx + 2.6f, 28.7f), Offset(cx - 2.6f, 33.9f), 2.3f, StrokeCap.Round)
                        }
                    }
                }
            }
        }
        if (m.act == "yawn") {
            val p = t / 2.5f
            val open = if (p < 0.16f || p > 0.78f) 0f else if (p < 0.42f) (p - 0.16f) / 0.26f else if (p < 0.62f) 1f else (0.78f - p) / 0.16f
            if (open > 0) drawOval(Color.White, Offset(31f - 2.7f * open, 41f - 3.3f * open), Size(5.4f * open, 6.6f * open))
        }
        val brows = f[13].coerceIn(0f, 1f)
        if (brows > 0.01f) {
            val white = Color.White.copy(alpha = brows)
            withTransform({ translate(0f, f[12]); rotate(f[10], pivot = Offset(25.9f, 23.8f)) }) {
                drawLine(white, Offset(23.2f, 23.8f), Offset(28.6f, 23.8f), 1.8f, StrokeCap.Round)
            }
            withTransform({ translate(0f, f[12]); rotate(f[11], pivot = Offset(36.3f, 23.8f)) }) {
                drawLine(white, Offset(33.6f, 23.8f), Offset(39f, 23.8f), 1.8f, StrokeCap.Round)
            }
        }
    }
}

private fun DrawScope.hoop(color: Color, back: Boolean, dim: Boolean) = rotate(-14f, pivot = HOOP) {
    drawArc(
        color = if (dim) color.copy(alpha = 0.3f) else color,
        startAngle = if (back) 180f else 0f, sweepAngle = 180f, useCenter = false,
        topLeft = Offset(4f, 28.5f), size = Size(56f, 17f),
        style = Stroke(2.4f, cap = if (back) StrokeCap.Butt else StrokeCap.Round),
    )
}

/** The ring's star, [lap] (0–1) of the way round. */
private fun DrawScope.star(m: OrbMotion, lap: Float, dim: Boolean) = rotate(-14f, pivot = HOOP) {
    val angle = (lap * 360f - 27.2f) * PI.toFloat() / 180f
    val size = 1.07f + 0.15f * sin(angle)
    var grow = 1f
    var spin = 0f
    if (m.act == "twinkle") {
        val p = (drawnAt(m) / 1.1f).coerceIn(0f, 1f)
        grow = if (p < 0.3f) 1f - 0.65f * (p / 0.3f) else if (p < 0.62f) 0.35f + 1.2f * ((p - 0.3f) / 0.32f) else 1.55f - 0.55f * ((p - 0.62f) / 0.38f)
        spin = 90f * p
    }
    withTransform({
        translate(32f + 28f * cos(angle), 37f + 8.5f * sin(angle))
        rotate(spin, Offset.Zero)
        scale(size * grow, size * grow, Offset.Zero)
    }) { drawPath(STAR, Color.White.copy(alpha = if (dim) 0.35f else 1f)) }
}

/** The little extras: thought dots, z's, a sweat drop, sparks, a reply's dot, notes, a comet. */
private fun DrawScope.effect(state: OrbState, act: String?, u: Float, a: Float, moving: Boolean, tint: Color) {
    if (act == "comet") {
        val p = (a / 1.5f).coerceIn(0f, 1f)
        val e = p * p * (3 - 2 * p)
        translate(-10f + 84f * e, 12f - 12f * sin(PI.toFloat() * e)) {
            rotate(-22f + 44f * e, Offset.Zero) {
                val shown = (minOf(p, 1 - p) / 0.14f).coerceIn(0f, 1f)
                drawPath(TAIL, tint.copy(alpha = 0.55f * shown))
                drawCircle(Color.White.copy(alpha = shown), 2f, Offset.Zero)
            }
        }
    } else if (act == "hum") for (i in 0..1) {
        val p = (a - i * 0.9f) / 1.6f
        if (p <= 0f || p >= 1f) continue
        translate((if (i == 1) 5f else 11f) * p, 4f - 16f * p) {
            val white = Color.White.copy(alpha = if (p < 0.2f) p / 0.2f else if (p < 0.6f) 1f else (1 - p) / 0.4f)
            rotate(-18f, Offset(49f, 17f)) { drawOval(white, Offset(46.7f, 15.2f), Size(4.6f, 3.6f)) }
            drawPath(NOTE, white, style = Stroke(1.3f, cap = StrokeCap.Round))
        }
    }
    when (state) {
        OrbState.Thinking -> for (i in 0..2) {
            val p = ((u - i * 0.25f) / 1.8f).let { if (it < 0) 0f else it % 1f }
            val shown = if (p < 0.35f) p / 0.35f else if (p < 0.7f) 1f else (1 - p) / 0.3f
            val d = THINK[i]
            drawCircle(Color.White.copy(alpha = 0.95f * shown), d[2] * (0.6f + 0.4f * shown), Offset(d[0], d[1] + 2f - 4f * p))
        }
        OrbState.Sleeping -> for (i in 0..2) {
            // Three breaths of z's, then they stay where they are.
            val p = if (moving) ((u - i * 1.2f) / 3.6f).let { if (it < 0) 0f else it % 1f } else (i + 0.5f) / 3.4f
            val shown = if (p < 0.25f) p / 0.25f else (1 - p) / 0.75f
            withTransform({ translate(9f * p, -14f * p); scale(0.6f + 0.65f * p, 0.6f + 0.65f * p, pivot = Offset(48f, 13f)) }) {
                drawPath(ZED, Color.White.copy(alpha = 0.9f * shown), style = Stroke(1.5f, cap = StrokeCap.Round))
            }
        }
        OrbState.Compacting -> for (i in 0..2) {
            // Old messages dropping in, one after the other.
            val p = ((u - i * 0.45f) / 1.5f).let { if (it < 0) 1f else it % 1f }
            if (p > 0.4f) continue
            val w = (if (i == 1) 12f else 17f) * (if (p < 0.34f) 1f - 0.2f * p / 0.34f else 0.8f - 0.4f * (p - 0.34f) / 0.06f)
            val shown = if (p < 0.12f) p / 0.12f else if (p < 0.34f) 1f else (0.4f - p) / 0.06f
            drawRoundRect(Color.White.copy(alpha = 0.95f * shown), Offset(31f - w / 2, -9f + 18f * (p / 0.34f) * (p / 0.34f)), Size(w, 3f), CornerRadius(1.5f))
        }
        OrbState.Failed -> if (moving) {
            val p = (u / 1.9f) % 1f
            val shown = if (p < 0.2f) p / 0.2f else if (p < 0.7f) 1f else (1 - p) / 0.3f
            translate(0f, -2f + 7f * p * p) { drawPath(DROP, SWEAT.copy(alpha = 0.95f * shown)) }
        }
        OrbState.Celebrate, OrbState.Spawn -> for ((i, d) in BURST.withIndex()) {
            val p = ((u - 0.12f - i * 0.035f) / 0.95f)
            if (p <= 0f || p >= 1f) continue
            val e = 1 - (1 - p) * (1 - p) * (1 - p)
            withTransform({
                translate(32f + d.x * 25f * e, 31f + d.y * 22f * e)
                rotate(90f * e, pivot = Offset.Zero)
                scale(0.3f + 0.7f * e, 0.3f + 0.7f * e, pivot = Offset.Zero)
            }) { drawPath(STAR, (if (i % 2 == 1) tint else Color.White).copy(alpha = if (p < 0.7f) 1f else (1 - p) / 0.3f)) }
        }
        OrbState.Unread -> {
            drawCircle(tint, 4.2f, Offset(53f, 11f))
            if (moving && u < 4.8f) {
                val p = (u / 1.6f) % 1f
                drawCircle(tint.copy(alpha = 0.9f * (1 - p)), 4.2f * (1 + 1.2f * p), Offset(53f, 11f), style = Stroke(1.6f))
            }
        }
        else -> {}
    }
}

/** The step's icon on the orb's corner (thinking shows bouncing dots). */
@Composable
private fun BoxScope.OrbChip(state: OrbState, activity: String?, clock: MutableFloatState) {
    val warn = state == OrbState.Waiting
    val icon = when {
        state == OrbState.Thinking -> null
        warn -> Lucide.Hourglass
        state == OrbState.Team -> Lucide.Users
        state == OrbState.Designing -> Lucide.Sparkles
        activity == "run_command" -> Lucide.Terminal
        activity?.contains("file") == true || state == OrbState.Reading -> Lucide.FileText
        activity == "web_fetch" || activity?.startsWith("browser_") == true -> Lucide.Globe
        else -> Lucide.Search
    }
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        shown, Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp),
        enter = scaleIn(spring(dampingRatio = 0.5f, stiffness = 600f)), exit = scaleOut(),
    ) {
        Box(
            Modifier.size(17.dp).border(2.dp, C.bg, CircleShape).padding(2.dp)
                .background(if (warn) Color(0xFF4A3A12) else Color(0xFF2D2D3D), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) Icon(icon, if (warn) C.warn else Color(0xFFD4D4E0), 9.dp)
            else Canvas(Modifier.size(11.dp, 5.dp)) {
                val t = clock.floatValue
                for (i in 0..2) {
                    val p = ((t - i * 0.15f) / 1.1f).mod(1f)
                    val k = (if (p < 0.4f) p / 0.4f else (1 - p) / 0.6f)
                    drawCircle(
                        Color(0xFFD4D4E0).copy(alpha = 0.35f + 0.65f * k), 1.3.dp.toPx(),
                        Offset(this.size.width / 2 + (i - 1) * 3.6.dp.toPx(), this.size.height / 2 - 1.5.dp.toPx() * k),
                    )
                }
            }
        }
    }
}

// ---- shapes ------------------------------------------------------------------------------

private val INK = Color(0xFF0B0B14)
private val SHADOW = Color(0xFF06060F).copy(alpha = 0.16f)
private val SWEAT = Color(0xFF9FD8FF)

private val RAINBOW_SWEEP = Brush.sweepGradient(
    0f to Color.Transparent, 0.19f to Color.Transparent, 0.39f to C.rainbow[0],
    0.56f to C.rainbow[1], 0.72f to C.rainbow[2], 0.86f to C.rainbow[3], 1f to C.rainbow[4],
)

private fun path(d: String): Path = PathParser().parsePathString(d).toPath()

private val SPHERE = Path().apply { addOval(androidx.compose.ui.geometry.Rect(10.5f, 9.5f, 53.5f, 52.5f)) }
private val SHADE = path("M50.5 20 A21.5 21.5 0 1 1 13.6 42.2 A25 25 0 0 0 50.5 20 Z")
private val SHINE = path("M16.6 24.5 A17.5 17.5 0 0 1 27.5 14.4")
private val STAR = path("M0 -5.5 L1.4 -1.4 L5.5 0 L1.4 1.4 L0 5.5 L-1.4 1.4 L-5.5 0 L-1.4 -1.4 Z")
private val HAPPY = listOf(26.2f, 36f).map { path("M${it - 3} 32.6 Q$it 27.4 ${it + 3} 32.6") }
private val CLOSED = listOf(26.2f, 36f).map { path("M${it - 2.9f} 32 Q$it 34.6 ${it + 2.9f} 32") }
private val EYE_STAR = listOf(26.2f, 36f).map {
    path("M$it 26.2 L${it + 1.4f} 29.9 L${it + 5} 31.3 L${it + 1.4f} 32.7 L$it 36.4 L${it - 1.4f} 32.7 L${it - 5} 31.3 L${it - 1.4f} 29.9 Z")
}
private val DROP = path("M47 14 Q44 19.5 47 21 Q50 19.5 47 14 Z")
private val ZED = path("M46 10.5 L50.5 10.5 L46 16 L50.5 16")
private val TAIL = path("M0 -1.5 L-15 2.6 L0 1.5 Z")
private val NOTE = path("M50.9 16.6 L50.9 8.6 Q51.4 11 54.4 11.6")
private val THINK = listOf(floatArrayOf(47f, 15f, 1.5f), floatArrayOf(51.5f, 10f, 2f), floatArrayOf(57f, 4.5f, 2.6f))
private val BURST = listOf(Offset(-1f, -1f), Offset(1f, -1.2f), Offset(1.3f, 0.4f), Offset(-1.3f, 0.3f), Offset(0f, -1.5f), Offset(0.6f, 1.2f))

// ---- the shared clock ---------------------------------------------------------------------

private val START = SystemClock.uptimeMillis()
private fun clockNow() = (SystemClock.uptimeMillis() - START) / 1000f

/**
 * The shared clocks in seconds: for orbs, [fast] ticks every frame and [slow] about 30 times a
 * second; [steady] is as calm as [slow], for the small things around them (see [rememberSteady]).
 */
class OrbClock(val fast: MutableFloatState, val slow: MutableFloatState, val still: Boolean = false) {
    val steady = mutableFloatStateOf(0f)
    val steadyUsers = mutableIntStateOf(0)
    /** Orbs moving right now; with none, nothing ticks. */
    val fastUsers = mutableIntStateOf(0)
    val slowUsers = mutableIntStateOf(0)
    /** Orbs to be seen. */
    val shown = mutableIntStateOf(0)
    /** Somebody has touched the screen in the last two minutes: with nobody looking they stand still. */
    var awake by mutableStateOf(true)
    val touches = kotlinx.coroutines.flow.MutableStateFlow(0L)
    /** False for the app's very first frame: orbs cost the most to draw, so the text goes first. */
    var begun by mutableStateOf(true)

    fun now() = clockNow()
}

val LocalOrbClock = staticCompositionLocalOf { OrbClock(mutableFloatStateOf(0f), mutableFloatStateOf(0f)) }

private const val STILL_AFTER = 2 * 60_000L
private const val CALM_MS = 26L

/**
 * Seconds that go on about 30 times a second, for things that move for as long as they're there
 * (a spinner, the light over "Working…", the call screen). An animation of its own would have the
 * whole screen drawn anew at every refresh, up to 120 times a second, for minutes on end. Read it
 * while drawing, not while composing. With "Remove animations" on it stands still.
 */
@Composable
fun rememberSteady(): FloatState {
    val clock = LocalOrbClock.current
    if (!clock.still) DisposableEffect(clock) { clock.steadyUsers.intValue++; onDispose { clock.steadyUsers.intValue-- } }
    return clock.steady
}

/** Back and forth between 0 and 1, softly, taking [seconds] each way. */
fun swing(t: Float, seconds: Float): Float {
    val x = (t / seconds) % 2f
    return FastOutSlowInEasing.transform(if (x > 1f) 2f - x else x)
}

/** A [swing] whose pace may change: it goes on from where it is. */
class Pulse {
    private var at = 0f
    private var last = 0f
    fun at(t: Float, seconds: Float): Float {
        at = (at + (t - last) / seconds) % 2f
        last = t
        return swing(at, 1f)
    }
}

/**
 * One frame loop for every orb on screen (instead of an animation each), running only while
 * one of them moves. It stands still when the phone's "Remove animations" setting is on.
 */
@Composable
fun ProvideOrbClock(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val still = remember {
        android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val clock = remember { OrbClock(mutableFloatStateOf(0f), mutableFloatStateOf(0f), still).apply { begun = false } }
    LaunchedEffect(Unit) { withFrameNanos { }; clock.begun = true }
    if (!still) {
        LaunchedEffect(Unit) {
            clock.touches.collectLatest {
                clock.awake = true
                delay(STILL_AFTER)
                clock.awake = false
            }
        }
        LaunchedEffect(Unit) {
            snapshotFlow {
                val orbs = if (!clock.awake) 0 else if (clock.fastUsers.intValue > 0) 2 else if (clock.slowUsers.intValue > 0) 1 else 0
                orbs to (clock.steadyUsers.intValue > 0)
            }.collectLatest { (orbs, steady) ->
                while (orbs > 0 || steady) {
                    // (Sleeping in between: a frame that is asked for is a frame that is drawn. Every
                    // second one on a 60 Hz screen, every fourth at 120 Hz.)
                    if (orbs < 2) delay(CALM_MS)
                    withFrameNanos {
                        val t = clock.now()
                        if (orbs == 2) clock.fast.floatValue = t
                        if (orbs > 0) clock.slow.floatValue = t
                        if (steady && t - clock.steady.floatValue > CALM_MS / 1000f) clock.steady.floatValue = t
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalOrbClock provides clock, content = content)
}
