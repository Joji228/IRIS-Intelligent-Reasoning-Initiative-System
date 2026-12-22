package dev.iris.app.link

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** What this phone remembers about its pairing. */
@Serializable
data class LinkCredentials(
    /** The relay's address (https://…). */
    val relay: String,
    /** The engine's public key (base64url), pinned at pairing. */
    val key: String,
    /** This device's token. */
    val token: String,
    val device: String,
)

data class LinkResponse(val status: Int, val body: String? = null, val b64: String? = null, val ct: String? = null)

enum class LinkState { Connecting, Online, ServerOffline, Offline }

sealed interface SignIn {
    /** [only]: the types of the live events this session wants; null for all of them. */
    data class Auth(val token: String, val only: List<String>? = null) : SignIn
    data class Pair(val code: String, val name: String) : SignIn
    data class Login(val user: String, val password: String, val name: String) : SignIn
}

class LinkException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { RelayUnreachable, ServerOffline, Refused }
}

private val json = Json { ignoreUnknownKeys = true }

private const val LOST = "connection lost"

/** How long a line may stay quiet, and how long to wait for a sign of life (ms; the same as the web app's link.ts). */
data class LinkTimes(
    /** Nothing heard for this long: worth a look when the user comes back. */
    val quiet: Long = 3_000,
    /** Longer than two pings: the phone was asleep. */
    val longQuiet: Long = 45_000,
    /** So long that the line is surely gone. */
    val deadQuiet: Long = 100_000,
    /** Asked "are you there?", and not a single byte came in for this long: the line is dead. */
    val probe: Long = 3_000,
    /** Bytes do come in (something big, slowly), but still no answer. */
    val probeMost: Long = 20_000,
    /** A request nobody has answered for this long: is the line still there? */
    val late: Long = 2_500,
    /** An attempt to connect younger than this is left alone. */
    val freshTry: Long = 3_000,
    /** A connection that lasted this long comes back at once when it drops. */
    val steady: Long = 30_000,
    val firstRetry: Long = 1_000,
    val longestRetry: Long = 15_000,
    val signIn: Long = 20_000,
    /** How long a request waits for the link to be back. */
    val patience: Long = 20_000,
)

/** Time that goes on while the phone sleeps, and that setting the clock doesn't change. */
private fun awake() = android.os.SystemClock.elapsedRealtime()

/** What this app has received since the phone started. */
private fun received() = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())

/** One sealed session (a fresh one after every reconnect). */
class LinkSession private constructor(
    private val ws: WebSocket,
    private val sendKey: ByteArray,
    private val recvKey: ByteArray,
    private val now: () -> Long,
) {
    private var sent = 0L
    private var received = 0L
    private val waiters = ConcurrentHashMap<Int, CompletableDeferred<LinkResponse>>()
    private val nextId = AtomicInteger()
    @Volatile private var pendingSignIn: CompletableDeferred<JsonObject>? = null
    /** When anything last came in: any message is a sign of life, not only an answer to a ping. */
    @Volatile var heard = now()
        private set
    /** Counts what came in, for whoever waits for a sign of life. */
    private val beats = MutableStateFlow(0L)
    /** Something came in since the last ping. */
    @Volatile var answered = true
        private set
    @Volatile var onEvent: (JsonObject) -> Unit = {}

    /** Completes when the socket is gone. */
    val closed = CompletableDeferred<Unit>()
    val isOpen get() = !closed.isCompleted

    /** Frames are sealed one at a time, so counters go out in order. */
    @Synchronized
    fun send(msg: JsonObject) {
        val n = ++sent
        val sealed = LinkCrypto.seal(sendKey, n, "c2s", msg.toString().toByteArray())
        ws.send(buildJsonObject { put("s", n); put("b", LinkCrypto.b64(sealed)) }.toString())
    }

    /** OkHttp delivers messages one after another, so counters are checked in arrival order. */
    private fun receive(frame: String) {
        val msg = try {
            val f = json.parseToJsonElement(frame).jsonObject
            val n = f["s"]?.jsonPrimitive?.long ?: return
            if (n <= received) return
            val plain = LinkCrypto.open(recvKey, n, "s2c", LinkCrypto.unb64(f["b"]!!.jsonPrimitive.content))
            received = n
            json.parseToJsonElement(plain.decodeToString()).jsonObject
        } catch (_: Exception) {
            close()
            return
        }
        heard = now()
        answered = true
        beats.value++
        when (msg["t"]?.jsonPrimitive?.content) {
            "res" -> {
                val id = msg["id"]?.jsonPrimitive?.int ?: return
                waiters.remove(id)?.complete(
                    LinkResponse(
                        status = msg["status"]?.jsonPrimitive?.int ?: 0,
                        body = msg["body"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
                        b64 = msg["b64"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
                        ct = msg["ct"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content,
                    ),
                )
            }
            "ev" -> msg["e"]?.jsonObject?.let { onEvent(it) }
            // This device was removed on the server: hang up now. The reconnect signs in
            // again, is refused, and sends the app back to its sign-in screen with the reason.
            "revoked" -> close()
            "signed_in", "error" -> pendingSignIn?.complete(msg).also { pendingSignIn = null }
        }
    }

    /** Asks the engine for a sign of life. */
    fun ping() {
        answered = false
        send(buildJsonObject { put("t", "ping") })
    }

    /**
     * Whether anything comes back: Android can call a line open long after it died. It waits
     * [quiet] ms, and longer (up to [most]) only while [bytes], what the app has received so
     * far, still grows: then something big is on its way and the answer comes after it.
     */
    suspend fun alive(quiet: Long, most: Long, bytes: () -> Long): Boolean {
        if (!isOpen) return false
        val before = beats.value
        val end = now() + most
        ping()
        while (true) {
            val had = bytes()
            withTimeoutOrNull(quiet) { beats.first { it != before } }
            if (!isOpen || beats.value != before) break
            if (bytes() <= had || now() >= end) return false
        }
        return isOpen
    }

    /** Signs in; returns `signed_in` (with `device` and maybe `token`) or `error`. */
    suspend fun signIn(msg: SignIn, within: Long = 20_000): JsonObject {
        val lost = buildJsonObject { put("t", "error"); put("error", LOST) }
        val waiter = CompletableDeferred<JsonObject>()
        pendingSignIn = waiter
        if (!isOpen) return lost
        send(
            buildJsonObject {
                when (msg) {
                    is SignIn.Auth -> {
                        put("t", "auth"); put("token", msg.token)
                        // (An older server sends everything anyway.)
                        msg.only?.let { put("only", JsonArray(it.map(::JsonPrimitive))) }
                    }
                    is SignIn.Pair -> { put("t", "pair"); put("code", msg.code); put("name", msg.name) }
                    is SignIn.Login -> {
                        put("t", "login"); put("user", msg.user); put("password", msg.password); put("name", msg.name)
                    }
                }
            },
        )
        return withTimeoutOrNull(within) { waiter.await() } ?: lost
    }

    suspend fun request(method: String, path: String, body: JsonElement?): LinkResponse {
        val id = nextId.incrementAndGet()
        val waiter = CompletableDeferred<LinkResponse>()
        waiters[id] = waiter
        // (It may have dropped just now, before this one was in the list.)
        if (!isOpen) return LinkResponse(0, LOST).also { waiters.remove(id) }
        send(
            buildJsonObject {
                put("t", "req"); put("id", id); put("method", method); put("path", path)
                put("body", body ?: JsonNull)
            },
        )
        try {
            return withTimeoutOrNull(150_000) { waiter.await() } ?: LinkResponse(0, "no answer")
        } finally {
            waiters.remove(id)
        }
    }

    fun close() {
        ws.close(1000, null)
        abort()
    }

    /** Drops a dead line without a goodbye: waiting for the far end to agree takes a minute. */
    fun cancel() {
        ws.cancel()
        abort()
    }

    /** Fails everything still waiting (the connection dropped). */
    private fun abort() {
        closed.complete(Unit)
        for (w in waiters.values) w.complete(LinkResponse(0, LOST))
        waiters.clear()
        pendingSignIn?.complete(buildJsonObject { put("t", "error"); put("error", LOST) })
        pendingSignIn = null
        beats.value++
    }

    companion object {
        /** Opens the socket and does the handshake with the engine `key`. */
        suspend fun open(
            http: WebSocket.Factory,
            relay: String,
            key: String,
            now: () -> Long = ::awake,
            onRelay: (String) -> Unit,
        ): LinkSession {
            val opened = CompletableDeferred<Unit>()
            val first = CompletableDeferred<String>()
            val gone = CompletableDeferred<Unit>()
            var session: LinkSession? = null
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.complete(Unit)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.startsWith("{\"relay\"")) {
                        val r = runCatching { json.parseToJsonElement(text).jsonObject["relay"]!!.jsonPrimitive.content }
                            .getOrNull() ?: return
                        onRelay(r)
                        if (r == "offline") first.completeExceptionally(LinkException(LinkException.Kind.ServerOffline, "server-offline"))
                        return
                    }
                    val s = session
                    if (s != null) s.receive(text) else first.complete(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    gone()
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = gone()

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = gone()

                private fun gone() {
                    val err = LinkException(LinkException.Kind.RelayUnreachable, "offline")
                    gone.complete(Unit)
                    opened.completeExceptionally(err)
                    first.completeExceptionally(err)
                    session?.abort()
                }
            }
            val ws = http.newWebSocket(Request.Builder().url("${relay.trimEnd('/')}/link/client").build(), listener)
            try {
                withTimeout(15_000) { opened.await() }
                val mine = LinkCrypto.newKeyPair()
                val myPub = LinkCrypto.rawPublic(mine.public)
                ws.send(buildJsonObject { put("t", "hello"); put("v", 1); put("epk", LinkCrypto.b64url(myPub)) }.toString())
                val welcome = withTimeoutOrNull(10_000) { first.await() }
                    ?: throw LinkException(LinkException.Kind.ServerOffline, "server-offline")
                val w = json.parseToJsonElement(welcome).jsonObject
                if (w["t"]?.jsonPrimitive?.content != "welcome") throw IllegalStateException("unexpected reply from the engine")
                val eph = LinkCrypto.unb64(w["epk"]!!.jsonPrimitive.content)
                val ikm = LinkCrypto.ecdh(mine.private, LinkCrypto.publicFromRaw(LinkCrypto.unb64(key))) +
                    LinkCrypto.ecdh(mine.private, LinkCrypto.publicFromRaw(eph))
                val okm = LinkCrypto.hkdf(ikm, "iris-link-v1".toByteArray(), myPub + eph, 64)
                return LinkSession(ws, okm.copyOfRange(0, 32), okm.copyOfRange(32, 64), now).also {
                    session = it
                    // It dropped during the handshake.
                    if (first.isCompleted && gone.isCompleted) throw LinkException(LinkException.Kind.RelayUnreachable, "offline")
                }
            } catch (e: Exception) {
                ws.cancel()
                throw if (e is kotlinx.coroutines.TimeoutCancellationException) {
                    LinkException(LinkException.Kind.RelayUnreachable, "offline")
                } else e
            }
        }
    }
}

val linkHttp: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
}

/** Opens a session and signs in once (pairing, password); returns what to remember. */
suspend fun signInOnce(relay: String, key: String, msg: SignIn): LinkCredentials {
    var serverAway = false
    val session = try {
        LinkSession.open(linkHttp, relay, key) { if (it == "offline") serverAway = true }
    } catch (e: LinkException) {
        throw LinkException(
            e.kind,
            if (e.kind == LinkException.Kind.ServerOffline || serverAway) {
                "Your server isn't connected right now. Check that it's on and Remote access is turned on."
            } else {
                "Can't reach the relay. Check your internet connection."
            },
        )
    }
    try {
        val res = session.signIn(msg)
        if (res["t"]?.jsonPrimitive?.content == "error") {
            throw LinkException(LinkException.Kind.Refused, res["error"]?.jsonPrimitive?.content ?: "refused")
        }
        val token = res["token"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
            ?: (msg as? SignIn.Auth)?.token.orEmpty()
        return LinkCredentials(relay, key, token, res["device"]?.jsonPrimitive?.content.orEmpty())
    } finally {
        session.close()
    }
}

/** One request on a short-lived session: the push service uses it while the app is closed. */
suspend fun requestOnce(creds: LinkCredentials, method: String, path: String, body: JsonElement? = null): LinkResponse {
    val session = LinkSession.open(linkHttp, creds.relay, creds.key) {}
    try {
        val res = session.signIn(SignIn.Auth(creds.token, only = emptyList()))
        if (res["t"]?.jsonPrimitive?.content == "error") {
            throw LinkException(LinkException.Kind.Refused, res["error"]?.jsonPrimitive?.content ?: "refused")
        }
        return session.request(method, path, body)
    } finally {
        session.close()
    }
}

/**
 * A lasting connection: reconnects by itself (new handshake, sign-in with the token),
 * and calls [onOpen] after every (re)connect so the app can refetch.
 *
 * A socket can say it's open long after its line died (the phone slept, or went from Wi-Fi to
 * mobile), so nobody here trusts it blindly: a line that was quiet has to prove itself when the
 * user is back ([nudge]) and before anything is written.
 */
class LinkConnection(
    val creds: LinkCredentials,
    private val scope: CoroutineScope,
    private val onEvent: (JsonObject) -> Unit,
    private val onOpen: () -> Unit,
    /** The token was refused (device removed): sign in again. */
    private val onSignedOut: (String) -> Unit,
    /** Keep-alive interval: 20 s on screen; the background service pings less often. */
    private val pingEvery: Long = 20_000,
    private val http: WebSocket.Factory = linkHttp,
    private val times: LinkTimes = LinkTimes(),
    private val now: () -> Long = ::awake,
    private val bytes: () -> Long = ::received,
    /** The types of the live events to be sent; null for all of them. */
    private val only: List<String>? = null,
) {
    private val _state = MutableStateFlow(LinkState.Connecting)
    val state: StateFlow<LinkState> = _state

    @Volatile private var session: LinkSession? = null
    @Volatile private var closed = false
    private var loop: Job? = null

    /** An attempt to connect is under way, since [tried]. */
    @Volatile private var connecting = false
    @Volatile private var tried = 0L

    fun start() {
        if (loop?.isActive != true) restart()
    }

    /** Starts connecting from the beginning, at once, whatever was going on. */
    @Synchronized
    private fun restart() {
        if (closed) return
        val old = loop
        tried = now()
        connecting = true
        loop = scope.launch(Dispatchers.IO) {
            old?.cancel()
            old?.join()
            run()
        }
    }

    private suspend fun run() {
        var backoff = times.firstRetry
        while (scope.isActive && !closed) {
            if (_state.value == LinkState.Online) _state.value = LinkState.Connecting
            var wait = -1L
            tried = now()
            connecting = true
            var s: LinkSession? = null
            try {
                s = LinkSession.open(http, creds.relay, creds.key, now) { r ->
                    if (r == "offline") {
                        _state.value = LinkState.ServerOffline
                    } else if (r == "online") {
                        // The server reconnected to the relay: its old sessions are gone.
                        wait = 200
                        session?.close()
                    }
                }
                val res = s.signIn(SignIn.Auth(creds.token, only), times.signIn)
                if (res["t"]?.jsonPrimitive?.content == "error") {
                    val error = res["error"]?.jsonPrimitive?.content ?: "signed out"
                    if (error != LOST) {
                        closed = true
                        onSignedOut(error)
                        return
                    }
                    throw LinkException(LinkException.Kind.RelayUnreachable, error)
                }
                s.onEvent = onEvent
                session = s
                connecting = false
                backoff = times.firstRetry
                val since = now()
                _state.value = LinkState.Online
                onOpen()
                coroutineScope {
                    val pinger = launch { keepAlive(s) }
                    s.closed.await()
                    pinger.cancel()
                }
                // One that lasted comes back right away; one that keeps dropping waits a little longer each time.
                if (wait < 0 && (hungUp === s || now() - since > times.steady)) wait = if (hungUp === s) 0 else 100
            } catch (e: LinkException) {
                _state.value = if (e.kind == LinkException.Kind.ServerOffline) LinkState.ServerOffline else LinkState.Offline
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = LinkState.Offline
            } finally {
                session = null
                connecting = false
                withContext(NonCancellable) { s?.cancel() }
            }
            if (closed) break
            if (_state.value == LinkState.Online) _state.value = LinkState.Connecting
            delay(if (wait >= 0) wait else backoff)
            backoff = minOf(backoff * 2, times.longestRetry)
        }
    }

    /**
     * Pings, and notices a line that died. It counts pings that nothing came back from, not
     * seconds: a sleeping phone sends none, which is no reason to hang up on its own.
     */
    private suspend fun keepAlive(s: LinkSession) {
        var missed = 0
        while (true) {
            delay(pingEvery)
            if (now() - s.heard > maxOf(times.longQuiet, pingEvery * 2) && missed == 0) {
                // It slept: ask, and don't wait a whole round for the answer.
                if (!check(s)) return
                continue
            }
            missed = if (s.answered) 0 else missed + 1
            if (missed >= 2) return hangUp(s)
            s.ping()
        }
    }

    /** The session given up on because its line was dead. */
    @Volatile private var hungUp: LinkSession? = null

    /** The line is dead: starts over at once. */
    private fun hangUp(s: LinkSession) {
        if (session !== s) return
        hungUp = s
        if (_state.value == LinkState.Online) _state.value = LinkState.Connecting
        s.cancel()
    }

    /** Makes sure the line really works; if it doesn't, starts over. */
    private suspend fun check(s: LinkSession): Boolean = s.alive(times.probe, times.probeMost, bytes).also { if (!it) hangUp(s) }

    /**
     * The user is back (the app is on screen again), or the phone is on another network
     * ([moved]): a line that was quiet has to prove itself, and one that is down is tried
     * right away.
     */
    fun nudge(moved: Boolean = false) {
        if (closed) return
        val s = session
        if (s != null && s.isOpen) {
            val quiet = now() - s.heard
            when {
                quiet > times.deadQuiet -> hangUp(s)
                moved || quiet > times.quiet -> scope.launch(Dispatchers.IO) { check(s) }
            }
        } else if (!connecting || moved || now() - tried > times.freshTry) {
            restart()
        }
    }

    /** A request; while the link is reconnecting it waits (up to 20 s) for it. */
    suspend fun request(method: String, path: String, body: JsonElement? = null): LinkResponse {
        var deadline = now() + times.patience
        var lost = 0
        while (true) {
            if (closed) return LinkResponse(0, "signed out")
            val s = session
            if (_state.value == LinkState.Online && s != null && s.isOpen) {
                // Something to do after a long silence: first make sure it arrives. A read is
                // simply asked again, but a message must not get lost (or be sent twice).
                if (method != "GET" && now() - s.heard > times.longQuiet && !check(s)) continue
                val res = coroutineScope {
                    val asked = now()
                    val watch = launch {
                        delay(times.late)
                        if (s.heard < asked) check(s)
                    }
                    s.request(method, path, body).also { watch.cancel() }
                }
                // This device was revoked: reconnecting runs the sign-in again, which
                // fails and sends the app back to its sign-in screen.
                if (res.status == 401) hangUp(s)
                // Lost mid-request: a read is retried once the link is back (a write may
                // already have happened, so it isn't).
                if (res.status != 0 || method != "GET" || ++lost > 2) return res
                // (Noticing that took a while; the wait for the link starts now.)
                deadline = now() + times.patience
            } else if (now() > deadline) {
                return LinkResponse(0, UNREACHABLE)
            }
            start()
            withTimeoutOrNull(maxOf(0, deadline - now())) {
                _state.first { it == LinkState.Online }
                // (Online is said a moment before or after the session changes hands.)
                delay(20)
            }
        }
    }

    fun stop() {
        closed = true
        loop?.cancel()
        session?.close()
    }

    companion object {
        /** Nothing was sent: the link never came back in time. */
        const val UNREACHABLE = "Can't reach the I.R.I.S. engine"
    }
}

/** The pairing link in the server's QR: `https://relay/#pair=CODE&k=KEY`. */
data class PairingLink(val relay: String, val code: String, val key: String)

fun parsePairingLink(text: String): PairingLink? {
    val t = text.trim()
    val hash = t.indexOf('#')
    if (!t.startsWith("http") || hash < 0) return null
    val params = t.substring(hash + 1).split('&').mapNotNull {
        val i = it.indexOf('=')
        if (i > 0) it.substring(0, i) to java.net.URLDecoder.decode(it.substring(i + 1), "UTF-8") else null
    }.toMap()
    val code = params["pair"] ?: return null
    val key = params["k"] ?: return null
    // Always over https, whatever the link says.
    val relay = "https://" + t.substring(0, hash).trimEnd('/').removePrefix("https://").removePrefix("http://")
    return PairingLink(relay, code, key)
}
