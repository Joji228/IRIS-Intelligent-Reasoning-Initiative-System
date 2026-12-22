package dev.iris.app.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The phone's relay connection against a made-up relay and engine, like the web app's
 * link.test.mjs: no network, no real keys. All waits are 50 times shorter than in the app.
 */
class LinkConnectionTest {
    private val identity = LinkCrypto.newKeyPair()
    private val sockets = CopyOnWriteArrayList<FakeSocket>()
    /** What reached the engine after the sign-in. */
    private val asked = CopyOnWriteArrayList<JsonObject>()
    private val signIns = CopyOnWriteArrayList<JsonObject>()
    /** What the engine does with a sign-in: answer it, drop the line, or say nothing. */
    @Volatile private var engine = "answer"
    @Volatile private var serverOnline = true
    /** The engine takes its time with requests. */
    @Volatile private var slow = false
    /** ...and with "are you there?" */
    @Volatile private var pongs = true
    /** How far the clock jumped (the phone slept). */
    @Volatile private var slept = 0L
    /** Bytes the phone has received. */
    @Volatile private var bytes = { 0L }

    private val times = LinkTimes().let {
        LinkTimes(
            it.quiet / F, it.longQuiet / F, it.deadQuiet / F, it.probe / F, it.probeMost / F, it.late / F, it.freshTry / F, it.steady / F, it.firstRetry / F, it.longestRetry / F, it.signIn / F, it.patience / F,
        )
    }

    private inner class FakeSocket(private val listener: WebSocketListener, private val request: Request) : WebSocket {
        private val thread = Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
        @Volatile var open = true
        /** The line died without a word: the phone still calls it open. */
        @Volatile var dead = false
        private var recvKey = ByteArray(0)
        private var sendKey = ByteArray(0)
        private var sent = 0L

        init {
            thread.execute {
                listener.onOpen(this, Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(101).message("").build())
            }
        }

        fun say(text: String) = thread.execute { if (open && !dead) listener.onMessage(this, text) }

        private fun seal(msg: JsonObject) {
            val n = ++sent
            val b = LinkCrypto.b64(LinkCrypto.seal(sendKey, n, "s2c", msg.toString().toByteArray()))
            if (open && !dead) listener.onMessage(this, buildJsonObject { put("s", n); put("b", b) }.toString())
        }

        fun answer(id: Long) = thread.execute { seal(buildJsonObject { put("t", "res"); put("id", id); put("status", 200); put("body", "\"ok\"") }) }

        override fun send(text: String): Boolean {
            thread.execute { if (open && !dead) receive(text) }
            return open
        }

        private fun receive(text: String) {
            if (!serverOnline) return listener.onMessage(this, """{"relay":"offline"}""")
            val m = Json.parseToJsonElement(text).jsonObject
            if (m["t"]?.jsonPrimitive?.content == "hello") {
                val eph = LinkCrypto.newKeyPair()
                val mine = LinkCrypto.rawPublic(eph.public)
                val theirs = LinkCrypto.unb64(m["epk"]!!.jsonPrimitive.content)
                val pub = LinkCrypto.publicFromRaw(theirs)
                val okm = LinkCrypto.hkdf(
                    LinkCrypto.ecdh(identity.private, pub) + LinkCrypto.ecdh(eph.private, pub), "iris-link-v1".toByteArray(), theirs + mine, 64,
                )
                recvKey = okm.copyOfRange(0, 32)
                sendKey = okm.copyOfRange(32, 64)
                return listener.onMessage(this, buildJsonObject { put("t", "welcome"); put("v", 1); put("epk", LinkCrypto.b64url(mine)) }.toString())
            }
            if (engine == "drop") return drop()
            if (engine == "silent") return
            val plain = LinkCrypto.open(recvKey, m["s"]!!.jsonPrimitive.long, "c2s", LinkCrypto.unb64(m["b"]!!.jsonPrimitive.content))
            val msg = Json.parseToJsonElement(plain.decodeToString()).jsonObject
            if (sent == 0L) {
                signIns += msg
                return seal(buildJsonObject { put("t", "signed_in"); put("device", "d") })
            }
            asked += msg
            when (msg["t"]?.jsonPrimitive?.content) {
                "ping" -> if (pongs) seal(buildJsonObject { put("t", "pong") })
                "req" -> if (!slow) answer(msg["id"]!!.jsonPrimitive.long)
            }
        }

        fun drop() {
            open = false
            thread.execute { listener.onClosed(this, 1006, "") }
        }

        override fun close(code: Int, reason: String?): Boolean = true.also { if (!dead) open = false }
        override fun cancel() { open = false }
        override fun queueSize() = 0L
        override fun request() = request
        override fun send(bytes: ByteString) = false
    }

    private fun connection(only: List<String>? = null, run: suspend (LinkConnection, opens: () -> Int) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val opens = AtomicInteger()
        val c = LinkConnection(
            LinkCredentials("https://relay.example", LinkCrypto.b64url(LinkCrypto.rawPublic(identity.public)), "t", "d"),
            scope, onEvent = {}, onOpen = { opens.incrementAndGet() }, onSignedOut = { fail("signed out: $it") },
            pingEvery = 20_000 / F,
            http = { request, listener -> FakeSocket(listener, request).also { sockets += it } },
            times = times,
            now = { System.nanoTime() / 1_000_000 + slept },
            bytes = { bytes() },
            only = only,
        )
        try {
            run(c, opens::get)
        } finally {
            c.stop()
        }
        until("every socket closed") { sockets.none { it.open } }
        scope.cancel()
    }

    private suspend fun until(what: String, ms: Long = 3000, ok: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) if (ok()) return else delay(3)
        fail("never happened: $what")
    }

    private suspend fun online(c: LinkConnection) {
        c.start()
        until("online") { c.state.value == LinkState.Online }
    }

    private fun requests() = asked.filter { it["t"]?.jsonPrimitive?.content == "req" }

    @Test fun signsInAndComesBackAfterADrop() = connection { c, opens ->
        online(c)
        sockets[0].drop()
        until("online again") { opens() == 2 && c.state.value == LinkState.Online }
        assertEquals(1, sockets.count { it.open })
    }

    @Test fun saysWhichEventsItWantsEveryTimeItSignsIn() = connection(only = listOf("problems_changed")) { c, opens ->
        online(c)
        sockets[0].drop()
        until("online again") { opens() == 2 && c.state.value == LinkState.Online }
        assertEquals(listOf("[\"problems_changed\"]", "[\"problems_changed\"]"), signIns.map { it["only"].toString() })
    }

    @Test fun getsEveryEventUnlessItSaysOtherwise() = connection { c, _ ->
        online(c)
        assertEquals(false, "only" in signIns.single())
    }

    @Test fun aSignInThatDropsOrIsNotAnsweredIsTriedAgain() = connection { c, _ ->
        for (trouble in listOf("drop", "silent")) {
            engine = trouble
            val before = sockets.size
            c.start()
            if (trouble == "silent") sockets.last().drop()
            until("another try after $trouble") { sockets.size >= before + 2 }
            engine = "answer"
            until("online after $trouble") { c.state.value == LinkState.Online }
        }
    }

    @Test fun whileTheServerIsAwayItKeepsTrying() = connection { c, _ ->
        serverOnline = false
        c.start()
        until("server offline") { c.state.value == LinkState.ServerOffline && sockets.size >= 3 }
        assertTrue(sockets.count { it.open } <= 1)
        serverOnline = true
        c.nudge()
        until("online", 300) { c.state.value == LinkState.Online }
    }

    @Test fun wakingInTheMiddleOfConnectingLeavesOneConnection() = connection { c, opens ->
        c.start()
        c.nudge()
        c.nudge()
        until("online") { c.state.value == LinkState.Online }
        delay(100)
        assertEquals(1, opens())
        assertEquals(1, sockets.count { it.open })
    }

    @Test fun afterALongSleepWithADeadLineItReconnectsAtOnce() = connection { c, opens ->
        online(c)
        sockets[0].dead = true
        slept = 3_600_000
        c.nudge()
        until("online again", 400) { opens() == 2 && c.state.value == LinkState.Online }
    }

    @Test fun afterAShortWhileWithADeadLineItAsksFirst() = connection { c, opens ->
        online(c)
        sockets[0].dead = true
        slept = 60_000 / F
        c.nudge()
        until("online again", 400) { opens() == 2 && c.state.value == LinkState.Online }
    }

    @Test fun aLineThatStillWorksStays() = connection { c, opens ->
        online(c)
        slept = 60_000 / F
        c.nudge()
        delay(200)
        assertEquals(1, opens())
        assertEquals(1, sockets.size)
    }

    @Test fun onAnotherNetworkEvenAFreshLineIsChecked() = connection { c, opens ->
        online(c)
        sockets[0].dead = true
        c.nudge(moved = true)
        until("online again", 300) { opens() == 2 && c.state.value == LinkState.Online }
    }

    @Test fun aMessageSentIntoADeadLineArrivesOnce() = connection { c, _ ->
        online(c)
        sockets[0].dead = true
        slept = 3_600_000
        assertEquals(200, c.request("POST", "/v1/x").status)
        assertEquals(1, requests().size)
    }

    @Test fun aLineThatDiesWhileTheUserIsThereIsNoticed() = connection { c, opens ->
        online(c)
        sockets[0].dead = true
        val start = System.nanoTime()
        assertEquals(200, c.request("GET", "/v1/x").status)
        assertEquals(2, opens())
        val took = (System.nanoTime() - start) / 1_000_000 * F
        assertTrue("took $took ms", took < 15_000)
    }

    @Test fun somethingBigComingInSlowlyIsNotADeadLine() = connection { c, opens ->
        online(c)
        slow = true
        pongs = false
        bytes = { System.nanoTime() / 1_000_000 }
        val answer = CoroutineScope(Dispatchers.IO).async { c.request("GET", "/v1/x") }
        delay(300) // 15 s
        assertEquals(1, opens())
        sockets[0].answer(1)
        assertEquals(200, answer.await().status)
        assertEquals(1, opens())
    }

    @Test fun aSlowAnswerIsWaitedFor() = connection { c, opens ->
        online(c)
        slow = true
        val answer = CoroutineScope(Dispatchers.IO).async { c.request("POST", "/v1/x") }
        delay(1500) // 75 s
        assertEquals(1, opens())
        sockets[0].answer(1)
        assertEquals(200, answer.await().status)
    }

    @Test fun aWriteOnALineThatDropsIsNotRepeated() = connection { c, _ ->
        online(c)
        slow = true
        val answer = CoroutineScope(Dispatchers.IO).async { c.request("POST", "/v1/x") }
        until("the request") { requests().size == 1 }
        sockets[0].drop()
        assertEquals(0, answer.await().status)
        delay(100)
        assertEquals(1, requests().size)
    }

    private companion object {
        const val F = 50L
    }
}
