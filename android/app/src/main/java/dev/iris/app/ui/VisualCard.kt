package dev.iris.app.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.staticCompositionLocalOf
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject
import java.io.ByteArrayInputStream
import kotlin.math.roundToInt

// Visual cards (Intelligent UI): a reply can carry a small interactive page, as a
// ```visual block of HTML. It runs in a WebView that can't load anything from the
// network or open links, inside the shared frame (app/public/visual.html, packed into
// the app's assets), which adds the I.R.I.S. style kit and reports the page's height.

/**
 * Sends a card's answer (a `data-send` button or form) to the chat as the user. Provided
 * by the chat screen; elsewhere (release notes, say) cards can't send.
 */
val LocalVisualSend = staticCompositionLocalOf<((String) -> Unit)?> { null }

/** A card may send only this soon after a real touch on it, and not more often than this. */
private const val SEND_AFTER_TOUCH_MS = 2500L
private const val SEND_GAP_MS = 1500L

/**
 * A card is as tall as what's in it, up to [TALLEST] dp: a card that scrolled by itself would
 * catch the finger on its way through the chat. Beyond that the chat shows its first [WINDOW]
 * dp, and the rest is one tap away, full screen.
 */
private const val TALLEST = 1400
private const val WINDOW = 560

private const val BASE = "https://visual.iris.invalid/"

private var frame: String? = null
private fun frameHtml(context: Context): String =
    frame ?: context.assets.open("visual.html").bufferedReader().use { it.readText() }.also { frame = it }

private fun Color.css() = "rgba(${(red * 255).roundToInt()},${(green * 255).roundToInt()},${(blue * 255).roundToInt()},$alpha)"

private fun theme() = JSONObject().apply {
    put("scheme", "dark")
    put("bg", C.bg.css()); put("surface", C.surface.css()); put("elevated", C.elevated.css()); put("hover", C.hover.css())
    put("line", C.line.css()); put("line-strong", C.lineStrong.css())
    put("text", C.text.css()); put("muted", C.muted.css()); put("faint", C.faint.css())
    put("accent", C.accent.css()); put("accent-hi", C.accentHi.css()); put("accent-soft", C.accentSoft.css())
    put("success", C.success.css()); put("danger", C.danger.css()); put("warn", C.warn.css())
}

/** What the frame says back: it's ready for the visual, the visual's height, an error. */
private class Bridge(private val onMessage: (JSONObject) -> Unit) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun post(json: String) {
        val msg = runCatching { JSONObject(json) }.getOrNull() ?: return
        main.post { onMessage(msg) }
    }
}

/**
 * A card's page and what it told us. It outlives the row it's drawn in for a while (see
 * [VisualPool]), so what the user typed or picked in it is still there after scrolling away.
 */
private class Live(context: Context, val key: String, html: String, fontScale: Float, height: Int) {
    var height by mutableIntStateOf(height)
    var error by mutableStateOf<String?>(null)
    /** Android took its web process away (short of memory): it has to be made anew. */
    var gone by mutableStateOf(false)
    var onSend: ((String) -> Unit)? = null
    val view = visualView(
        context, html, fontScale,
        onSize = { if (it > 0) { this.height = it; VisualPool.heights[key] = it } },
        onError = { error = it }, onSend = { onSend?.invoke(it) }, onGone = { gone = true },
    )
}

/**
 * The cards' pages. Making one takes a while and memory, so the last few that scrolled out of
 * view are kept, and no more: a chat with thirty cards never holds thirty browsers.
 */
private object VisualPool {
    private const val KEEP = 4
    private val idle = LinkedHashMap<String, Live>()
    private var chats = 0

    /** Heights already measured, so a card scrolled back into view doesn't jump. */
    val heights = HashMap<String, Int>()

    fun key(html: String, fontScale: Float) = "${html.hashCode()}/${html.length}/$fontScale"
    fun has(key: String) = key in idle

    fun take(context: Context, key: String, html: String, fontScale: Float): Live {
        idle.remove(key)?.let {
            if (!it.gone) {
                (it.view.parent as? ViewGroup)?.removeView(it.view)
                it.view.onResume()
                return it
            }
            it.view.destroy()
        }
        return Live(context, key, html, fontScale, heights[key] ?: 0)
    }

    fun give(live: Live) {
        live.onSend = null
        if (chats == 0 || live.gone || live.key in idle) return live.view.destroy()
        live.view.onPause()
        idle[live.key] = live
        while (idle.size > KEEP) idle.remove(idle.keys.first())?.view?.destroy()
    }

    fun opened() { chats++ }
    fun closed() {
        if (--chats > 0) return
        idle.values.forEach { it.view.destroy() }
        idle.clear()
    }
}

/** Keeps cards that scrolled out of view ready while the chat this is in is open. */
@Composable
fun KeepVisuals() = DisposableEffect(Unit) {
    VisualPool.opened()
    onDispose { VisualPool.closed() }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
private fun visualView(
    context: Context,
    html: String,
    fontScale: Float,
    onSize: (Int) -> Unit,
    onError: (String) -> Unit,
    onSend: (String) -> Unit,
    onGone: () -> Unit,
): WebView {
    val view = WebView(context)
    val payload = JSONObject().put("type", "render").put("html", html).put("theme", theme()).toString()
    var sent = false
    // A visual's own code can ask to send at any time; only a request right after the
    // user's finger left the card counts (touches are seen here, outside the page).
    var lastTouch = 0L
    var lastSend = 0L
    view.setOnTouchListener { _, e ->
        if (e.actionMasked == MotionEvent.ACTION_UP) lastTouch = SystemClock.uptimeMillis()
        false
    }
    view.setBackgroundColor(android.graphics.Color.TRANSPARENT)
    view.isVerticalScrollBarEnabled = false
    view.isHorizontalScrollBarEnabled = false
    view.settings.apply {
        javaScriptEnabled = true
        blockNetworkLoads = true
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        setSupportZoom(false)
        mediaPlaybackRequiresUserGesture = true
        // The same text size as the chat around it.
        textZoom = (fontScale * 100).roundToInt()
    }
    view.webViewClient = object : WebViewClient() {
        // No navigation and no requests: a visual is self-contained. Only the frame
        // page itself (loaded from the app, as data) goes through.
        override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest) = true
        override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (request.isForMainFrame && (url.startsWith("data:") || url == BASE)) return null
            return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }

        // Without this, Android ending the web process (it does when memory runs low) ends the app.
        override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
            onGone()
            return true
        }
    }
    view.addJavascriptInterface(
        Bridge { msg ->
            when (msg.optString("type")) {
                "ready" -> if (!sent) {
                    sent = true
                    view.evaluateJavascript("window.postMessage(${JSONObject.quote(payload)}, '*')", null)
                }
                "size" -> onSize(msg.optInt("height").coerceAtLeast(0))
                "error" -> onError(msg.optString("message").take(200))
                "send" -> {
                    val now = SystemClock.uptimeMillis()
                    val text = msg.optString("text").trim().take(1000)
                    if (text.isNotEmpty() && now - lastTouch < SEND_AFTER_TOUCH_MS && now - lastSend > SEND_GAP_MS) {
                        lastSend = now
                        onSend(text)
                    }
                }
            }
        },
        "IrisHost",
    )
    view.loadDataWithBaseURL(BASE, frameHtml(context), "text/html", "utf-8", null)
    return view
}

/** A visual card in a reply. While the reply is still streaming the block, a placeholder. */
@Composable
fun VisualCard(title: String, html: String, closed: Boolean) {
    var full by remember { mutableStateOf(false) }
    val send = LocalVisualSend.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.md)).background(C.surface)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Lucide.Sparkles, C.accentHi, 16.dp)
            Txt(title.ifBlank { "Visual" }, 13.sp, C.muted, FontWeight.Medium, Modifier.weight(1f).padding(start = 8.dp), maxLines = 1)
            if (closed) IconButton(Lucide.Maximize, { full = true }, size = 16.dp, label = "Open full screen")
            else Box(Modifier.height(48.dp))
        }
        if (closed) VisualBody(html, send) { full = true }
        else Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { Shimmer("Building visual…") }
    }
    if (full) VisualFullScreen(title, html, send?.let { s -> { text: String -> full = false; s(text) } }) { full = false }
}

@Composable
private fun VisualBody(html: String, send: ((String) -> Unit)?, onFull: () -> Unit) {
    val context = LocalContext.current
    val fontScale = LocalDensity.current.fontScale
    val key = remember(html, fontScale) { VisualPool.key(html, fontScale) }
    // A card only flying past doesn't start a page: one has to stay a moment first.
    var ready by remember(key) { mutableStateOf(VisualPool.has(key)) }
    LaunchedEffect(key) { if (!ready) { delay(80); ready = true } }
    var tries by remember(key) { mutableIntStateOf(0) }
    val live = if (ready) remember(key, tries) { VisualPool.take(context, key, html, fontScale) } else null
    live?.onSend = send
    if (live?.gone == true) LaunchedEffect(live) { if (tries < 3) tries++ }

    val height = live?.height ?: VisualPool.heights[key] ?: 0
    val cut = height > TALLEST
    val shown = remember(live) { Animatable(if ((live?.height ?: 0) > 0) 1f else 0f) }
    LaunchedEffect(live, height > 0) { if (live != null && height > 0) shown.animateTo(1f, tween(200)) }
    Box(Modifier.fillMaxWidth().height(if (height == 0) 120.dp else if (cut) WINDOW.dp else height.dp).clipToBounds()) {
        if (live != null) key(live) {
            AndroidView(
                factory = { live.view },
                // A tall one is laid out in full and cut off: it has nothing to scroll by itself.
                modifier = Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
                    .height(height.coerceIn(120, 4000).dp)
                    // (Never fully see-through: a page that isn't drawn doesn't lay itself out either.)
                    .graphicsLayer { alpha = shown.value.coerceAtLeast(0.02f) },
                onRelease = { VisualPool.give(live) },
            )
        }
        if (height == 0 && live?.error == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Shimmer("Building visual…") }
        if (cut) Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(96.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, C.surface))).press(onClick = onFull),
            contentAlignment = Alignment.BottomCenter,
        ) { Txt("Show all of it", 13.sp, C.accentHi, FontWeight.Medium, Modifier.padding(bottom = 14.dp)) }
    }
    live?.error?.let {
        Txt("This visual hit an error: $it", 12.sp, C.danger, modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp), maxLines = 2)
    }
}

/** A visual on its own screen, scrolling if it's tall, with its code one tap away. */
@Composable
private fun VisualFullScreen(title: String, html: String, onSend: ((String) -> Unit)?, onClose: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    var code by remember { mutableStateOf(false) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(C.bg).systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Lucide.Sparkles, C.accentHi, 20.dp)
                Txt(title.ifBlank { "Visual" }, 16.sp, C.text, FontWeight.SemiBold, Modifier.weight(1f).padding(start = 10.dp), maxLines = 1)
                IconButton(Lucide.Code, { code = !code }, tint = if (code) C.accentHi else C.muted, label = if (code) "Show the visual" else "Show its code")
                IconButton(Lucide.X, onClose, tint = C.muted, size = 24.dp, label = "Close")
            }
            if (code) SelectionContainer {
                BasicText(
                    html,
                    style = style(12.5.sp, C.muted, lineHeight = 19.sp, mono = true),
                    softWrap = false,
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
                )
            } else AndroidView(
                factory = { ctx -> visualView(ctx, html, fontScale, onSize = {}, onError = {}, onSend = { onSend?.invoke(it) }, onGone = onClose) },
                modifier = Modifier.fillMaxSize(),
                onRelease = { it.destroy() },
            )
        }
    }
}
