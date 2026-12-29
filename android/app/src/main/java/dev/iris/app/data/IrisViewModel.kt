package dev.iris.app.data

import android.app.Application
import android.os.Build
import android.provider.Settings
import dev.iris.app.BuildConfig
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.iris.app.link.LinkConnection
import dev.iris.app.link.LinkCredentials
import dev.iris.app.link.LinkState
import dev.iris.app.link.SignIn
import dev.iris.app.link.signInOnce
import dev.iris.app.link.watchNetwork
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

enum class Conn { SignIn, Starting, Online, Reconnecting }

sealed interface Screen {
    data object Home : Screen
    data class Chat(val agentId: String) : Screen
    /** Settings: the list ([page] null) or one section. */
    data class Settings(val page: String? = null) : Screen
    data class AgentEdit(val agentId: String) : Screen
    /** Looking for words in every chat. */
    data object Search : Screen
    /** A voice call with an agent (the call itself lives in [IrisViewModel.call]). */
    data class Call(val agentId: String) : Screen
}

/** Matches the engine's markers for notes it posts into chats (see MessageItem.svelte). */
object Prefixes {
    const val UPDATE = "[I.R.I.S. update]"
    const val SETUP = "[I.R.I.S. setup]"
    const val RELEASE = "[I.R.I.S. release]"
    const val RESEARCH = "[Deep research]"
    /** A turn spoken on a voice call (matches the engine's chat::VOICE_PREFIX). */
    const val VOICE = "[Voice call]"
    const val ROUTINE = "[Routine:"
    /** Another agent handing this one a task (the engine's team.rs delegation). */
    const val TASK = "[Task from "
    const val OUTSIDE_NOTE = "[Note from I.R.I.S.: the agent that wrote this task had read"
}

class IrisViewModel(app: Application) : AndroidViewModel(app) {
    private val store = CredentialStore(app)
    private val uiPrefs = app.getSharedPreferences("iris-ui", android.content.Context.MODE_PRIVATE)

    var conn by mutableStateOf(Conn.Starting)
        private set
    var linkState by mutableStateOf(LinkState.Connecting)
        private set
    var signinError by mutableStateOf("")

    /** The newest release the server knows of (it asks GitHub), and how updating this app is going. */
    var update by mutableStateOf<UpdateStatus?>(null)
    /** A check the user asked for is running / its result ("Checked: …"), for the button's feedback. */
    var updateChecking by mutableStateOf(false)
    var updateCheckResult by mutableStateOf<String?>(null)
        private set

    /** 0..100 while the update downloads, otherwise null. */
    var updateProgress by mutableStateOf<Int?>(null)
        private set

    /** What to tell the user about the update (a problem, or what to do next). */
    var updateNote by mutableStateOf<String?>(null)

    /** A newer version of this app than the one installed, if it can be installed from here. */
    val phoneUpdate: Pair<UpdateRelease, UpdateAsset>?
        get() = AppUpdate.offer(update, BuildConfig.VERSION_NAME)
    var deviceName by mutableStateOf("")
        private set

    /** Where the user is; Back pops it. */
    val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen: Screen get() = stack.last()

    val agents = mutableStateListOf<Agent>()
    /** Replies in progress, by thread. */
    val running = mutableStateMapOf<String, RunInfo>()
    /** Chats being compacted right now, by thread id. */
    val compacting = mutableStateMapOf<String, Compacting>()
    val approvals = mutableStateMapOf<String, PendingApproval>()
    val queues = mutableStateMapOf<String, List<QueuedMessage>>()
    val recent = mutableStateListOf<Thread>()
    /** Short-lived orb expressions: happy, sad, spawn, spin. */
    val moods = mutableStateMapOf<String, String>()
    /** Each agent's latest chat line (the chat list shows it). */
    val previews = mutableStateMapOf<String, ChatPreview>()
    /** The user has said how long backups are kept (asked once). */
    var backupsChosen by mutableStateOf(true)
    var setup by mutableStateOf(Setup())
        private set
    /** Agents have an AI to ask (its key is entered on the computer). */
    var aiReady by mutableStateOf(true)
        private set
    /** The last lines were loaded: without any, nothing was ever asked. */
    var previewsLoaded by mutableStateOf(false)
        private set
    /** Go up when a backup is made or something can be (un)done, so an open page reloads. */
    var backupsVersion by mutableStateOf(0)
    var routinesVersion by mutableStateOf(0)
    /** Goes up when the Google connection changed. */
    var googleVersion by mutableStateOf(0)
        private set
    var changesVersion by mutableStateOf(0)
        private set
    /** The change being undone right now. */
    var undoing by mutableStateOf<String?>(null)
        private set
    /** Open problems: failed replies and routines (the inbox). */
    val problems = mutableStateListOf<Problem>()
    /** Agents with a reply the user hasn't opened yet: their orbs nudge. */
    val unread = mutableStateMapOf<String, Boolean>()
    /** Text typed in a chat and not sent yet, by agent. */
    val drafts = mutableStateMapOf<String, String>()
    /** The search as it was left: its words, whose chats, and what it found (null: nothing asked yet). */
    var searchWords by mutableStateOf("")
    var searchIn by mutableStateOf("")
    var found by mutableStateOf<Pair<String, List<SearchHit>>?>(null)
    /** The user has been away a while: idle orbs doze until they're back. */
    var sleepy by mutableStateOf(false)
        private set

    var thread by mutableStateOf<Thread?>(null)
        private set
    val messages = mutableStateListOf<Message>()
    var loadingThread by mutableStateOf(false)
        private set
    /** The model provider answers (the engine pings it). */
    var providerOnline by mutableStateOf(true)
        private set
    /** What is left at the AI provider; null when there is nothing to show. */
    var credit by mutableStateOf<Credit?>(null)
        private set
    /** Messages of the open chat before the ones loaded, and whether some are on their way. */
    var older by mutableIntStateOf(0)
        private set
    var loadingOlder by mutableStateOf(false)
        private set
    /** A message the open chat should go to (picked in the search). */
    var jumpTo by mutableStateOf<String?>(null)
    /** The server can take back and re-answer the latest message. */
    var canEditMessages by mutableStateOf(false)
        private set
    /** Show all of the model's thinking instead of one line (kept on this phone). */
    var fullThinking by mutableStateOf(uiPrefs.getBoolean("full_thinking", false))
        private set
    fun showFullThinking(on: Boolean) {
        fullThinking = on
        uiPrefs.edit().putBoolean("full_thinking", on).apply()
    }
    var contextWindow by mutableStateOf<Long?>(null)
        private set
    var defaultModel by mutableStateOf<DefaultModel?>(null)
        private set
    /** When chats compact (Settings → Models); null until loaded. */
    var compaction by mutableStateOf<Compaction?>(null)
    /** Settings → Usage: "tokens", "money" or "both", remembered on this phone. */
    var usageMode: String
        get() = uiPrefs.getString("usage_mode", "both") ?: "both"
        set(v) { uiPrefs.edit().putString("usage_mode", v).apply() }
    /** How hard agents without their own level think ("" until loaded). */
    var reasoningDefault by mutableStateOf("")
    val providers = mutableStateListOf<Provider>()
    /** The providers that can be a chat model (Groq is for speech to text only). */
    val chatProviders: List<Provider> get() = providers.filter { !it.voiceOnly }
    var toast by mutableStateOf<String?>(null)

    private var link: LinkConnection? = null
    private var api: IrisApi? = null
    private var linkWatch: Job? = null
    private var pauseJob: Job? = null
    private val events = Channel<JsonObject>(Channel.UNLIMITED)
    private var openSeq = 0
    private var toastJob: Job? = null
    private var previewJob: Job? = null
    private var foreground = true
    private var lastTouch = System.currentTimeMillis()
    private var pausedAt = 0L
    /** A chat to open once connected (a tapped notification). */
    private var pendingOpen: String? = null

    val orderedAgents: List<Agent>
        get() = agents.sortedWith(compareBy<Agent> { if (it.role == "main") 0 else 1 }.thenBy { it.createdAt })

    val pendingApprovals: List<PendingApproval> get() = approvals.values.sortedBy { it.createdAt }

    /** The agent whose chat is loaded (it stays while its editor is open on top). */
    private val chatAgentId: String? get() = (stack.lastOrNull { it is Screen.Chat } as? Screen.Chat)?.agentId

    fun agent(id: String) = agents.firstOrNull { it.id == id }
    fun isWorking(agentId: String) = running.values.any { it.agentId == agentId }
    fun isWaiting(agentId: String) = approvals.values.any { it.agentId == agentId }
    fun isRunning(threadId: String?) = threadId != null && running.containsKey(threadId)
    fun activityOf(agentId: String) = running.values.firstOrNull { it.agentId == agentId }?.activity
    /** The step an agent is on, in words ("Searching the web for “…”"). */
    private fun detailOf(agentId: String) = running.values.firstOrNull { it.agentId == agentId }?.detail.orEmpty()

    /** What a busy agent is doing, in plain words: the exact step when there is one, "Writing…" once it answers. */
    fun statusLine(agentId: String): String {
        val activity = activityOf(agentId)
        if (activity == "writing") return "Writing…"
        if (activity != "waiting" && activity != "reviewing") detailOf(agentId).takeIf { it.isNotBlank() }?.let { return it }
        return phrases(orbState(activity, working = activity != null), activity).firstOrNull() ?: "Working…"
    }

    /** A notification was tapped: open that agent's chat (now, or once connected). */
    fun openFromNotification(agentId: String) {
        // (The list from last time is there at once: the chat opens and fills in when connected.)
        if (agents.any { it.id == agentId }) openAgent(agentId) else pendingOpen = agentId
    }

    // ---- voice calls -----------------------------------------------------------------------

    /** The voice call in progress, if any (the call screen and the chat's phone button follow it). */
    var call by mutableStateOf<CallController?>(null)
        private set

    /** Live events for the call: deltas, runs, approvals. */
    private val callEvents = MutableSharedFlow<JsonObject>(extraBufferCapacity = 512, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val callHost = object : CallHost {
        override val events: SharedFlow<JsonObject> = callEvents
        override val online: Flow<Boolean> = snapshotFlow { linkState == LinkState.Online }

        override fun threadId(agentId: String) = thread?.takeIf { it.agentId == agentId }?.id

        override suspend fun transcribe(wavBase64: String, language: String): Result<String> =
            quiet { transcribe(wavBase64, Wav.MIME, language) }.map { it.text }

        override suspend fun send(agent: Agent, text: String): Boolean {
            val done = CompletableDeferred<Boolean>()
            this@IrisViewModel.send(agent, text, onDone = { done.complete(it) })
            return done.await()
        }

        override fun stopReply() {
            stop()
        }

        override fun pendingQuestion(agentId: String): String? {
            if (thread?.agentId != agentId) return null
            val last = messages.lastOrNull() ?: return null
            if (last.role != "assistant") return null
            val step = last.rounds.lastOrNull()?.tools?.lastOrNull { it.name == "ask_user" && it.status == "done" } ?: return null
            return runCatching {
                irisJson.parseToJsonElement(step.arguments.ifEmpty { "{}" }).jsonObject["question"]?.jsonPrimitive?.content
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }

        override fun onCallEnded(call: CallController) {
            if (this@IrisViewModel.call === call) this@IrisViewModel.call = null
            stack.removeAll { it is Screen.Call }
            if (stack.isEmpty()) stack.add(Screen.Home)
            // The background rule (the link closes a minute after the app leaves the screen) applies again.
            if (!foreground) pause()
        }
    }

    /**
     * Starts a voice call with [agent] and opens the call screen. The microphone permission must
     * already be granted (the screen asks for it); false if it isn't, or the server isn't reachable.
     */
    fun startCall(agent: Agent): Boolean {
        call?.let {
            open(Screen.Call(it.agent.id))
            return true
        }
        if (conn != Conn.Online) {
            showToast("Not connected to the server")
            return false
        }
        val c = CallController(getApplication(), callHost, agent, viewModelScope)
        if (!c.start()) return false
        // The foreground service lets the call go on with the screen off; start it while the app is on screen.
        if (!CallService.start(getApplication())) showToast("Android wouldn't keep the call alive in the background")
        call = c
        // The chat has to be loaded for the call's messages and replies.
        if (thread?.agentId != agent.id) viewModelScope.launch { loadChat(agent.id) }
        open(Screen.Call(agent.id))
        return true
    }

    fun endCall() {
        call?.hangUp()
    }

    private fun loadProblems() {
        viewModelScope.launch {
            // An older engine without the inbox: nothing to show.
            val list = runCatching { api?.problems() }.getOrNull() ?: return@launch
            replaceAll(problems, list)
        }
    }

    fun retryProblem(p: Problem) = launchCatching {
        api?.retryProblem(p.id)
        problems.removeAll { it.id == p.id }
        if (p.kind == "reply" && agents.any { it.id == p.agentId }) openAgent(p.agentId)
        showToast(when (p.kind) { "reply" -> "Trying again…"; "backup" -> "The backup worked"; else -> "Running the routine again…" })
    }

    /** Undoes what an agent changed, or puts it back ([redo]). [changed]: it was changed again since, ask first. */
    fun undo(id: String, redo: Boolean, force: Boolean = false, changed: (String) -> Unit) {
        val api = api ?: return
        if (undoing != null) return
        undoing = id
        viewModelScope.launch {
            try {
                val c = api.undo(id, redo, force)
                showToast("${if (c.undone) "Undone" else "Back again"}: ${c.title}")
            } catch (e: ApiException) {
                if (e.status == 409) changed(e.message.orEmpty()) else error(e)
            } catch (e: Exception) {
                error(e)
            } finally {
                undoing = null
            }
        }
    }

    /** The answer to the one-time question. */
    fun keepBackups(keep: String) = launchCatching {
        api?.putBackupSettings(keep = keep)
        backupsChosen = true
        showToast("Daily backups: kept for a $keep")
    }

    fun dismissProblem(id: String? = null) = launchCatching {
        if (id != null) api?.dismissProblem(id) else api?.dismissAllProblems()
        if (id != null) problems.removeAll { it.id == id } else problems.clear()
    }

    /** Any touch: wakes dozing orbs. */
    fun touched() {
        lastTouch = System.currentTimeMillis()
        if (sleepy) {
            sleepy = false
            refreshBalance()
        }
    }

    // ---- sign-in ------------------------------------------------------------------

    val lastRelay get() = store.lastRelay

    /** A friendly name for this phone in the server's device list. */
    val defaultDeviceName: String
        get() {
            val name = runCatching {
                Settings.Global.getString(getApplication<Application>().contentResolver, Settings.Global.DEVICE_NAME)
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
            return "$name (I.R.I.S. app)"
        }

    /** Pairs or signs in; throws with a message to show. */
    suspend fun signIn(relay: String, key: String, msg: SignIn) {
        val creds = signInOnce(relay, key, msg)
        store.save(creds)
        store.lastRelay = relay
        signinError = ""
        connect(creds)
    }

    fun signOut() {
        call?.hangUp()
        disconnect()
        api = null
        forgetAll()
        signinError = ""
        conn = Conn.SignIn
        goHome()
    }

    /** Nothing of this server stays on the phone. */
    private fun forgetAll() {
        store.forget()
        store.putSecret(LAST_HOME, null)
        drafts.clear()
        uiPrefs.edit().remove(SEEN).apply()
        seen.clear()
        previews.clear()
        unread.clear()
        messages.clear()
        thread = null
        credit = null
    }

    /** The chat list as it last was (sealed on the phone), so the app opens on it instead of on a spinner. */
    private fun showLastSeen() {
        val last = store.secret(LAST_HOME)?.let { runCatching { irisJson.decodeFromString(LastHome.serializer(), it) }.getOrNull() } ?: return
        replaceAll(agents, last.agents)
        last.previews.forEach { previews[it.agentId] = it }
    }

    private fun keepLastSeen() {
        val now = LastHome(agents.toList(), previews.values.toList())
        viewModelScope.launch(Dispatchers.IO) {
            // (Not after signing out in the meantime.)
            if (store.load() != null) runCatching { store.putSecret(LAST_HOME, irisJson.encodeToString(LastHome.serializer(), now)) }
        }
    }

    /** Stops listening for the phone changing networks. */
    private var stopWatching = {}

    private fun disconnect() {
        stopWatching()
        stopWatching = {}
        linkWatch?.cancel()
        link?.stop()
        link = null
    }

    private fun connect(creds: LinkCredentials) {
        disconnect()
        deviceName = creds.device
        if (conn != Conn.Online) conn = Conn.Starting
        val l = LinkConnection(
            creds,
            viewModelScope,
            onEvent = { events.trySend(it) },
            onOpen = { viewModelScope.launch { refreshAll() } },
            onSignedOut = { reason ->
                viewModelScope.launch {
                    disconnect()
                    forgetAll()
                    signinError = reason
                    conn = Conn.SignIn
                    goHome()
                }
            },
        )
        link = l
        api = IrisApi(l)
        stopWatching = watchNetwork(getApplication()) { l.nudge(moved = true) }
        linkWatch = viewModelScope.launch {
            l.state.collect { s ->
                linkState = s
                if (s != LinkState.Online && conn == Conn.Online) conn = Conn.Reconnecting
            }
        }
        l.start()
    }

    /** The app came back to the front: reconnect now instead of waiting out the backoff. */
    fun resume() {
        pauseJob?.cancel()
        foreground = true
        if (pausedAt > 0 && System.currentTimeMillis() - pausedAt > SLEEP_AFTER) sleepy = true
        if (conn == Conn.SignIn) return
        val l = link
        if (l == null) store.load()?.let { connect(it) } else l.nudge()
    }

    /** Reconnects now (the connection bar's tap). */
    fun nudge() = link?.nudge()

    /**
     * The app went to the background. Until notifications arrive (R5) nothing needs the link
     * there, so it closes after a minute instead of pinging the relay all day.
     */
    fun pause() {
        pauseJob?.cancel()
        foreground = false
        pausedAt = System.currentTimeMillis()
        if (link == null) return
        pauseJob = viewModelScope.launch {
            delay(60_000)
            // A voice call needs the link, with the screen off too; when it ends, pause() runs again.
            if (call == null) disconnect()
        }
    }

    /** Full refetch: on first connect and after every reconnect. */
    private suspend fun refreshAll() {
        val api = api ?: return
        try {
            val a = viewModelScope.async { api.agents() }
            val s = viewModelScope.async { api.status() }
            val r = viewModelScope.async { api.recentThreads(30) }
            val p = viewModelScope.async { api.approvals() }
            val m = viewModelScope.async { runCatching { api.defaultModel() }.getOrNull() }
            // (The open chat doesn't wait for the rest.)
            chatAgentId?.let { id -> viewModelScope.launch { loadChat(id) } }
            replaceAll(agents, a.await())
            val status = s.await()
            running.clear()
            status.running.forEach { running[it.threadId] = it }
            queues.clear()
            queues.putAll(status.queues)
            providerOnline = status.online
            backupsChosen = status.backupsChosen
            setup = status.setup
            aiReady = status.aiReady
            backupsVersion++
            changesVersion++
            replaceAll(recent, r.await())
            approvals.clear()
            p.await().forEach { approvals[it.id] = it }
            m.await()?.let { defaultModel = it; contextWindow = it.contextWindow }
            conn = Conn.Online
            refreshBalance()
            refreshPreviews()
            loadProblems()
            // Opening the app looks on GitHub right away (the server allows one fresh look a minute).
            checkUpdate(refresh = true)
            pendingOpen?.let { id -> pendingOpen = null; if (agents.any { it.id == id }) openAgent(id) }
            chatAgentId?.let { id -> if (agents.none { it.id == id }) goHome() }
        } catch (e: Exception) {
            error(e)
        }
    }

    /** Asks the server for the newest release (quietly: an older server has no such answer). */
    fun checkUpdate(refresh: Boolean = false) {
        val api = api ?: return
        viewModelScope.launch { runCatching { api.update(refresh) }.onSuccess { update = it } }
    }

    /** "Check now": the same look, with a spinner while it runs and a line saying what it found. */
    fun checkUpdateNow() {
        val api = api ?: run { updateCheckResult = "The server isn't connected, so it can't look right now."; return }
        if (updateChecking) return
        updateChecking = true
        updateCheckResult = null
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val result = runCatching { api.update(true) }
            // Long enough to see that something happened, even when the answer is instant.
            (600 - (System.currentTimeMillis() - started)).takeIf { it > 0 }?.let { kotlinx.coroutines.delay(it) }
            result.onSuccess { update = it }
            updateCheckResult = result.fold(
                { s ->
                    when {
                        s.error != null -> "Couldn't reach GitHub: ${s.error}"
                        phoneUpdate != null -> null
                        else -> "Checked just now: you're up to date."
                    }
                },
                { "The check didn't work: ${it.message ?: "no answer from the server"}" },
            )
            updateChecking = false
        }
    }

    /** Downloads the new APK, checks it, and opens Android's installer. */
    fun installUpdate() {
        val (release, asset) = phoneUpdate ?: return
        if (updateProgress != null) return
        val context = getApplication<Application>()
        updateNote = null
        if (!AppUpdate.canInstall(context)) {
            updateNote = "Android first has to allow I.R.I.S. to install apps. Switch it on in the screen that just opened, come back, and press Update again."
            runCatching { context.startActivity(AppUpdate.allowInstallsIntent(context)) }
            return
        }
        viewModelScope.launch {
            updateProgress = 0
            try {
                val apk = AppUpdate.download(context, release, asset) { updateProgress = it }
                if (!AppUpdate.signedLikeThisApp(context, apk)) {
                    apk.delete()
                    updateNote = "This update is signed with a different key than the app on your phone, so Android won't install it over this one. Uninstall I.R.I.S., install the new version from the release page, and pair the phone again."
                } else {
                    context.startActivity(AppUpdate.installIntent(context, apk))
                }
            } catch (e: Exception) {
                updateNote = e.message ?: "The update didn't work."
            } finally {
                updateProgress = null
            }
        }
    }

    private var balanceAt = 0L

    /** Checks what is left at the AI provider; a check that fails keeps the last amount. */
    fun refreshBalance() {
        val api = api ?: return
        val now = System.currentTimeMillis()
        if (now - balanceAt < 10_000) return
        balanceAt = now
        viewModelScope.launch {
            val provider = defaultModel?.provider?.takeIf { it.isNotEmpty() } ?: return@launch
            try {
                val b = api.balance(provider)
                // Same format as the desktop's CreditBadge.
                val symbol = mapOf("USD" to "$", "CNY" to "¥", "EUR" to "€")[b.currency]
                val value = b.total.toDoubleOrNull()?.let { "%.2f".format(it) } ?: b.total
                credit = if (b.total.isEmpty()) null else Credit(
                    if (symbol != null) "$symbol$value" else "$value ${b.currency}",
                    low = !b.available || (b.total.toDoubleOrNull() ?: 1.0) < 0.5,
                )
            } catch (e: ApiException) {
                // 412: no key yet. 501: this provider has nothing to show.
                if (e.status == 412) credit = Credit("Add an API key", low = true, noKey = true)
                else if (e.status == 501) credit = null
            }
        }
    }

    // ---- navigation ------------------------------------------------------------------

    /** Back to Home. The chat's messages stay until another chat opens, so it can animate out. */
    fun goHome() {
        openSeq++
        stack.clear()
        stack.add(Screen.Home)
    }

    /** Where the Settings list was scrolled, so coming back from a page keeps your place. */
    var settingsScroll = LazyListState()
        private set

    fun open(s: Screen) {
        if (s == Screen.Settings() && stack.none { it is Screen.Settings }) settingsScroll = LazyListState()
        if (s == Screen.Search && s !in stack) { searchWords = ""; found = null }
        if (screen != s) stack.add(s)
    }

    /** Back one screen; false when already Home. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.size - 1)
        if (stack.none { it is Screen.Chat }) openSeq++
        return true
    }

    /** Opens an agent's one chat: the switch is immediate, the messages follow. */
    fun openAgent(agentId: String) {
        val seq = ++openSeq
        val same = thread?.agentId == agentId
        // From a chat, another chat replaces it; from anywhere else it goes on top.
        val target = Screen.Chat(agentId)
        if (screen is Screen.Chat) stack[stack.size - 1] = target else if (screen != target) stack.add(target)
        if (!same) {
            thread = null
            messages.clear()
            older = 0
        }
        markRead(agentId)
        viewModelScope.launch { loadChat(agentId, seq) }
    }

    private suspend fun loadChat(agentId: String, seq: Int = openSeq) {
        val api = api ?: return
        loadingThread = true
        try {
            // Back in a chat (the link was away for a while): as much of it as was on screen.
            val shown = if (thread?.agentId == agentId) messages.size else 0
            val detail = api.chat(agentId, shown.coerceIn(PAGE, 300))
            if (seq != openSeq || chatAgentId != agentId) return
            thread = detail.thread
            // (It has everything that came in until now.)
            incoming.clear()
            // What didn't change stays the same object, so it isn't drawn again.
            val had = messages.associateBy { it.id }
            val list = detail.messages.map { m -> had[m.id]?.takeIf { it == m } ?: m }
            if (list != messages.toList()) replaceAll(messages, list)
            older = detail.older
            if (viewing(agentId)) markRead(agentId)
        } catch (e: ApiException) {
            if (e.status == 404) {
                if (seq == openSeq) goHome()
            } else error(e)
        } finally {
            if (seq == openSeq) loadingThread = false
        }
    }

    /** Puts the messages before the ones shown on top. */
    suspend fun loadOlder(count: Int = PAGE): Boolean {
        val api = api ?: return false
        val agentId = chatAgentId ?: return false
        val first = messages.firstOrNull() ?: return false
        if (older == 0 || loadingOlder) return false
        loadingOlder = true
        return try {
            val detail = api.chat(agentId, count, first.id)
            // Reloaded or left in the meantime: these no longer belong on top.
            if (messages.firstOrNull()?.id != first.id) return false
            messages.addAll(0, detail.messages)
            older = detail.older
            true
        } catch (e: ApiException) {
            // (Scrolling asks again; only say so when the user is waiting for a message.)
            false
        } finally {
            loadingOlder = false
        }
    }

    /** Opens an agent's chat at one message (from the search). */
    fun openMessage(agentId: String, messageId: String) {
        openAgent(agentId)
        viewModelScope.launch {
            val seq = openSeq
            withTimeoutOrNull(20_000) { snapshotFlow { thread?.agentId == agentId && !loadingThread }.first { it } }
            // Further back than what's loaded (ids sort by time): fetch up to there.
            while (seq == openSeq && older > 0 && (messages.firstOrNull()?.id ?: "") > messageId) {
                if (loadingOlder) delay(50) else if (!loadOlder(200)) break
            }
            if (seq != openSeq) return@launch
            if (messages.any { it.id == messageId }) jumpTo = messageId else showToast("That message is no longer in the chat")
        }
    }

    /** Loads a message with its steps' outputs in full (long ones come shortened). */
    fun loadWhole(messageId: String) = launchCatching { api?.message(messageId)?.let(::upsertMessage) }

    // ---- what is new -----------------------------------------------------------------

    /** When the newest reply the user has seen was written, per agent (kept on this phone). */
    private val seen: MutableMap<String, Long> = uiPrefs.getString(SEEN, null)
        ?.let { runCatching { irisJson.decodeFromString<Map<String, Long>>(it) }.getOrNull() }.orEmpty().toMutableMap()

    private fun viewing(agentId: String) = foreground && (screen as? Screen.Chat)?.agentId == agentId

    private fun markSeen(agentId: String, at: Long) {
        if (at <= (seen[agentId] ?: 0)) return
        seen[agentId] = at
        uiPrefs.edit().putString(SEEN, irisJson.encodeToString(seen.toMap())).apply()
    }

    /** The user is looking at this agent's chat: nothing in it is new anymore. */
    private fun markRead(agentId: String) {
        unread.remove(agentId)
        val shown = if (thread?.agentId == agentId) messages.lastOrNull()?.createdAt ?: 0 else 0
        markSeen(agentId, maxOf(previews[agentId]?.createdAt ?: 0, shown))
    }

    /** A chat's latest line, against what the user saw last: a reply from while the app was closed is new. */
    private fun catchUp(p: ChatPreview) {
        val id = p.agentId
        if (isWorking(id)) return
        when {
            // The user wrote last, here or on another device: they know what came before.
            viewing(id) || (p.role == "user" && !fromEngine(p.text)) -> markRead(id)
            p.role != "assistant" || allClear(p.text) || unread[id] == true -> {}
            // The first time on this phone there is nothing to compare with.
            seen[id] == null -> markSeen(id, p.createdAt)
            p.createdAt > (seen[id] ?: 0) -> unread[id] = true
        }
    }

    // ---- actions ---------------------------------------------------------------------

    fun send(agent: Agent, text: String, files: List<Upload> = emptyList(), onDone: (Boolean) -> Unit = {}) {
        val api = api ?: return onDone(false)
        if (text.isBlank() && files.isEmpty()) return onDone(false)
        viewModelScope.launch {
            try {
                var tid = thread?.takeIf { it.agentId == agent.id }?.id
                if (tid == null) {
                    loadChat(agent.id)
                    tid = thread?.id ?: return@launch onDone(false)
                }
                // Files go up one by one first, then the message that carries them.
                val attachments = files.map { api.uploadAttachment(tid, it) }
                val posted = api.postMessage(tid, text, attachments)
                val line = text.trim().ifEmpty {
                    when {
                        files.size > 1 -> "Sent ${files.size} files"
                        files.first().isImage -> "Sent a photo"
                        else -> "Sent ${files.first().name}"
                    }
                }
                previews[agent.id] = ChatPreview(agent.id, "user", line.take(160), System.currentTimeMillis())
                posted.userMessage?.let(::upsertMessage)
                posted.assistantMessage?.let(::upsertMessage)
                posted.queued?.let { q ->
                    val list = queues[tid].orEmpty()
                    if (list.none { it.id == q.id }) queues[tid] = list + q
                }
                onDone(true)
            } catch (e: Exception) {
                error(e)
                onDone(false)
            }
        }
    }

    /** Changes the user's latest message; the agent answers it again. False: nothing changed. */
    suspend fun editMessage(message: Message, text: String): Boolean {
        val api = api ?: return false
        if (text.isBlank()) return false
        val tid = message.threadId
        return try {
            // Still answering the old wording: that stops first.
            if (isRunning(tid)) {
                api.stop(tid)
                withTimeoutOrNull(10_000) { snapshotFlow { isRunning(tid) }.first { !it } }
            }
            val posted = api.editMessage(tid, message.id, text)
            if (thread?.id == tid) {
                messages.removeAll { it.id > message.id && it.id != posted.assistantMessage?.id }
                posted.userMessage?.let(::upsertMessage)
                posted.assistantMessage?.let(::upsertMessage)
            }
            true
        } catch (e: ApiException) {
            error(e)
            false
        }
    }

    /**
     * Whether every command of this agent asks: neither it nor the agent that created it, whose
     * setting counts for it too, runs any by itself.
     */
    fun asksEveryTime(agent: Agent) =
        !agent.autoApprove && agent.createdBy.takeIf { it.isNotEmpty() }?.let(::agent)?.autoApprove != true

    /** Approves this step and switches the agent to Auto: from now on it asks only when it matters. */
    fun allowSafe(a: PendingApproval) {
        decide(a.id, true)
        val agent = agent(a.agentId) ?: return
        // An agent that another one created follows its creator's setting.
        val target = agent.createdBy.takeIf { it.isNotEmpty() }?.let(::agent) ?: agent
        setAuto(target.id, "careful")
    }

    /** Which commands an agent runs without asking: "off", "careful" (shown as Auto) or "full". */
    fun setAuto(agentId: String, mode: String) = patchAgent(
        agentId, buildJsonObject { put("auto_approve", mode != "off"); put("auto_full", mode == "full") },
    )

    fun useReasoning(level: String) {
        val before = reasoningDefault
        reasoningDefault = level
        viewModelScope.launch { reasoningDefault = attempt { putReasoning(level) }?.effort ?: before }
    }

    fun stop() = thread?.id?.let { tid -> launchCatching { api?.stop(tid) } }

    fun regenerate() = thread?.id?.let { tid ->
        launchCatching { api?.regenerate(tid)?.assistantMessage?.let(::upsertMessage) }
    }

    fun decide(approvalId: String, approve: Boolean) {
        val api = api ?: return
        // Optimistic: the reply resumes right away; events confirm it.
        approvals.remove(approvalId)
        viewModelScope.launch {
            try {
                api.decide(approvalId, approve)
            } catch (e: Exception) {
                error(e)
                refreshAll()
            }
        }
    }

    fun removeQueued(threadId: String, id: String) = launchCatching { api?.removeQueued(threadId, id) }
    fun steerQueued(threadId: String, id: String) = launchCatching { api?.steerQueued(threadId, id) }

    fun summonAgent() = launchCatching {
        val agent = api?.summonAgent() ?: return@launchCatching
        upsertAgent(agent)
        openAgent(agent.id)
    }

    fun clearChat(agentId: String) = launchCatching {
        val detail = api?.clearChat(agentId) ?: return@launchCatching
        if (thread?.agentId == agentId) {
            thread = detail.thread
            messages.clear()
            older = 0
        }
        previews.remove(agentId)
        showToast(agent(agentId)?.let { "${it.name}'s chat cleared" } ?: "Chat cleared")
    }

    // The engine announces the start and the result (the "compacting" event).
    // An older engine doesn't announce it, so then the result is confirmed here.
    private var compactAnnounced = 0
    private var compactAsked = ""
    fun compactChat(agentId: String) = launchCatching {
        val announced = compactAnnounced
        compactAsked = agentId
        val detail = api?.compactChat(agentId) ?: return@launchCatching
        // (The messages themselves stay as they are.)
        if (thread?.agentId == agentId) thread = detail.thread
        if (compactAnnounced == announced) showToast("Older messages are summarized")
    }

    fun deleteAgent(agentId: String) = launchCatching {
        api?.deleteAgent(agentId)
        removeAgent(agentId)
    }

    suspend fun attachment(threadId: String, id: String): ByteArray? = api?.attachment(threadId, id)

    // ---- settings ------------------------------------------------------------------------

    /** Runs a settings call; shows its error and returns null when it fails. */
    suspend fun <T> attempt(block: suspend IrisApi.() -> T): T? {
        val api = api ?: return null
        return try {
            api.block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error(e)
            null
        }
    }

    /** Like [attempt], but hands back the failure instead of showing a toast (the caller words it). */
    suspend fun <T> quiet(block: suspend IrisApi.() -> T): Result<T> {
        val api = api ?: return Result.failure(ApiException(0, "Not connected to the server"))
        return try {
            Result.success(api.block())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** An agent changed in its editor (the event confirms it too). */
    fun agentSaved(a: Agent) = upsertAgent(a)

    /** Changes a few of an agent's settings (the chat header's model and auto pickers). */
    fun patchAgent(agentId: String, patch: JsonObject, done: String? = null) = launchCatching {
        api?.patchAgent(agentId, patch)?.let {
            upsertAgent(it)
            done?.let(::showToast)
        }
    }

    suspend fun loadModelSettings() = coroutineScope {
        launch { attempt { defaultModel() }?.let { defaultModel = it; contextWindow = it.contextWindow } }
        launch { attempt { reasoning() }?.let { reasoningDefault = it.effort } }
        // (An older engine without it: the menu falls back to the old fixed point.)
        launch { quiet { compaction() }.getOrNull()?.let { compaction = it } }
        attempt { providers() }?.let { replaceAll(providers, it) }
    }

    fun useModel(provider: String, model: String) { viewModelScope.launch { setDefaultModel(provider, model) } }

    suspend fun setDefaultModel(provider: String, model: String) {
        attempt { putDefaultModel(provider, model) }?.let {
            defaultModel = it
            showToast("Every agent now uses ${modelName(it.model)}")
        }
    }

    // ---- live events -----------------------------------------------------------------

    private fun onEvent(e: JsonObject) {
        if (call != null) callEvents.tryEmit(e)
        when (e.type) {
            "agent_updated" -> e.field<Agent>("agent")?.let { a ->
                val isNew = agents.none { it.id == a.id }
                upsertAgent(a)
                if (isNew) setMood(a.id, "spawn", 1600)
            }
            "agent_deleted" -> e.str("agent_id")?.let(::removeAgent)
            "thread_updated" -> e.field<Thread>("thread")?.let(::upsertThread)
            "thread_deleted" -> e.str("thread_id")?.let { tid ->
                recent.removeAll { it.id == tid }
                running.remove(tid)
                if (thread?.id == tid) chatAgentId?.let { openAgent(it) }
            }
            "message_created" -> e.field<Message>("message")?.let {
                if (it.role == "user") if (it.content.startsWith(Prefixes.TASK)) handedOut += it.threadId else handedOut -= it.threadId
                upsertMessage(it)
            }
            "message_completed" -> e.field<Message>("message")?.let {
                dropIncoming(it.id)
                upsertMessage(it)
                if (allClear(it.content)) nothingNew += it.id
            }
            "message_deleted" -> e.str("message_id")?.let { id -> messages.removeAll { it.id == id } }
            "message_delta" -> {
                val tid = e.str("thread_id") ?: return
                val content = e.str("content").orEmpty()
                // Its answer has begun (the engine only says "thinking").
                if (content.isNotBlank()) running[tid]?.let { if (it.activity == "thinking") running[tid] = it.copy(activity = "writing") }
                if (thread?.id != tid) return
                val round = e["round"]?.jsonPrimitive?.int ?: 0
                val waiting = incoming.getOrPut("${e.str("message_id")}/$round") { Incoming(e.str("message_id").orEmpty(), round) }
                waiting.content += content
                waiting.reasoning += e.str("reasoning").orEmpty()
                if (flowing?.isActive != true) flowing = viewModelScope.launch {
                    while (incoming.isNotEmpty()) {
                        showIncoming()
                        delay(FLOW_MS)
                    }
                }
            }
            "message_progress" -> {
                if (thread?.id != e.str("thread_id")) return
                dropIncoming(e.str("message_id").orEmpty())
                val i = messages.indexOfFirst { it.id == e.str("message_id") }
                val rounds = e.field<List<Round>>("rounds")
                if (i >= 0 && rounds != null) messages[i] = messages[i].copy(rounds = rounds)
            }
            "approval_requested" -> e.field<PendingApproval>("approval")?.let { approvals[it.id] = it }
            "approval_resolved" -> e.str("approval_id")?.let { approvals.remove(it) }
            "run_started" -> {
                val tid = e.str("thread_id") ?: return
                running[tid] = RunInfo(e.str("agent_id").orEmpty(), tid, e.str("message_id").orEmpty(), "thinking")
            }
            "run_activity" -> {
                val tid = e.str("thread_id") ?: return
                val activity = e.str("activity")
                running[tid]?.let { running[tid] = it.copy(activity = activity, detail = e.str("detail").orEmpty()) }
                if (activity == "delegate_task" || activity == "create_agent") setMood(e.str("agent_id").orEmpty(), "spin", 1100)
            }
            "compacting" -> {
                compactAnnounced++
                val tid = e.str("thread_id") ?: return
                val n = e.str("summarized")?.toIntOrNull() ?: 0
                if (e.str("active") == "true") compacting[tid] = Compacting(true)
                else if (n > 0 && thread?.id == tid) {
                    // The open chat says so itself, for a few seconds.
                    compacting[tid] = Compacting(false, n)
                    viewModelScope.launch {
                        delay(5000)
                        if (compacting[tid]?.active == false) compacting.remove(tid)
                    }
                } else {
                    compacting.remove(tid)
                    // (Only when it was asked for from the list: by itself it's no news.)
                    if (n > 0 && compactAsked == e.str("agent_id")) {
                        showToast("${agent(compactAsked)?.name ?: "The agent"}: $n older ${if (n == 1) "message" else "messages"} summarized")
                    }
                }
                if (compacting[tid]?.active != true) compactAsked = ""
            }
            "run_finished" -> {
                e.str("thread_id")?.let { running.remove(it) }
                val agentId = e.str("agent_id").orEmpty()
                when (e.str("status")) {
                    "complete" -> {
                        setMood(agentId, "happy", 2600)
                        // A reply in a chat that isn't on screen: the orb nudges until it's read.
                        // (Not for work Iris handed out, which she reports herself, or a check that found nothing.)
                        val quiet = nothingNew.remove(e.str("message_id")) or (e.str("thread_id") in handedOut)
                        if (!viewing(agentId) && !quiet) unread[agentId] = true
                        else if (unread[agentId] != true) markSeen(agentId, System.currentTimeMillis())
                    }
                    "error" -> setMood(agentId, "sad", 4500)
                }
                refreshPreviews(600)
                viewModelScope.launch {
                    delay(2500)
                    refreshBalance()
                }
            }
            "providers_changed" -> viewModelScope.launch {
                loadModelSettings()
                quiet { status() }.getOrNull()?.let { aiReady = it.aiReady }
            }
            "setup_changed" -> {
                setup = e.field<Setup>("setup") ?: return
                // (It asks about the backups too.)
                viewModelScope.launch { quiet { status() }.getOrNull()?.let { backupsChosen = it.backupsChosen } }
            }
            "connectivity" -> providerOnline = e["online"]?.jsonPrimitive?.content == "true"
            "queue_changed" -> {
                val tid = e.str("thread_id") ?: return
                val q = e.field<List<QueuedMessage>>("queue").orEmpty()
                if (q.isEmpty()) queues.remove(tid) else queues[tid] = q
            }
            "problems_changed" -> loadProblems()
            "backups_changed" -> backupsVersion++
            "routines_changed" -> routinesVersion++
            "google_changed" -> googleVersion++
            "changes_changed" -> changesVersion++
            "lagged" -> viewModelScope.launch { refreshAll() }
        }
    }

    /** Reply text that arrived but isn't on screen yet. */
    private class Incoming(val message: String, val round: Int, var content: String = "", var reasoning: String = "")
    private val incoming = LinkedHashMap<String, Incoming>()
    private var flowing: Job? = null

    /** Replies of scheduled checks that found nothing: no dot for those. */
    private val nothingNew = HashSet<String?>()

    /** Chats whose latest request came from another agent. */
    private val handedOut = HashSet<String?>()

    /**
     * Puts what arrived on screen, a little at a time, so words flow in instead of coming in
     * bursts (and the reply isn't drawn anew for every word).
     */
    private fun showIncoming() {
        val all = incoming.entries.iterator()
        while (all.hasNext()) {
            val d = all.next().value
            val i = messages.indexOfFirst { it.id == d.message }
            if (i < 0) {
                all.remove()
                continue
            }
            val (now, later) = nextWords(d.content, all = !foreground)
            val m = messages[i]
            val rounds = m.rounds.toMutableList()
            while (rounds.size <= d.round) rounds.add(Round())
            val r = rounds[d.round]
            rounds[d.round] = r.copy(content = r.content + now, reasoning = r.reasoning + d.reasoning)
            messages[i] = m.copy(rounds = rounds, content = m.content + now, reasoning = m.reasoning + d.reasoning)
            d.content = later
            d.reasoning = ""
            if (later.isEmpty()) all.remove()
        }
    }

    /** The engine sent the reply as it stands: what was still waiting is in it. */
    private fun dropIncoming(message: String) = incoming.values.removeAll { it.message == message }

    private fun upsertAgent(a: Agent) {
        val i = agents.indexOfFirst { it.id == a.id }
        if (i >= 0) agents[i] = a else agents.add(a)
    }

    private fun removeAgent(id: String) {
        if (call?.agent?.id == id) call?.hangUp()
        agents.removeAll { it.id == id }
        recent.removeAll { it.agentId == id }
        if (stack.any { (it as? Screen.Chat)?.agentId == id || (it as? Screen.AgentEdit)?.agentId == id }) goHome()
    }

    private fun upsertThread(t: Thread) {
        val i = recent.indexOfFirst { it.id == t.id }
        if (i >= 0) recent[i] = t else recent.add(0, t)
        recent.sortByDescending { it.updatedAt }
        if (thread?.id == t.id) thread = t
    }

    private fun upsertMessage(m: Message) {
        if (thread?.id != m.threadId) return
        val i = messages.indexOfFirst { it.id == m.id }
        if (i >= 0) messages[i] = m else messages.add(m)
    }

    /** Reloads the chat list's last lines (soon, after a burst of replies). */
    private fun refreshPreviews(delayMs: Long = 0) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            delay(delayMs)
            // An older engine without previews: the list shows descriptions.
            val list = runCatching { api?.previews() }.getOrNull() ?: return@launch
            previews.keys.retainAll(list.map { it.agentId }.toSet())
            list.forEach { previews[it.agentId] = it }
            previewsLoaded = true
            canEditMessages = list.any { it.question != null }
            list.forEach(::catchUp)
            keepLastSeen()
        }
    }

    private fun setMood(agentId: String, mood: String, ms: Long) {
        if (agentId.isEmpty()) return
        moods[agentId] = mood
        viewModelScope.launch {
            delay(ms)
            if (moods[agentId] == mood) moods.remove(agentId)
        }
    }

    // ---- helpers -----------------------------------------------------------------------

    private fun launchCatching(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                error(e)
            }
        }
    }

    private fun error(e: Exception) {
        // (Left the page in the meantime: nothing went wrong.)
        if (e is CancellationException) return
        showToast(e.message.takeIf { e !is SerializationException } ?: "Something went wrong")
    }

    fun showToast(text: String) {
        toast = text
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(3200)
            toast = null
        }
    }

    override fun onCleared() {
        call?.hangUp()
        link?.stop()
    }

    private fun <T> replaceAll(list: MutableList<T>, items: List<T>) {
        list.clear()
        list.addAll(items)
    }

    // (Last, so everything above is there when the first connection starts.)
    init {
        // Only while the app is on screen: in the background nothing here runs.
        viewModelScope.launch {
            Push.foreground.collectLatest { front ->
                while (front) {
                    delay(30_000)
                    // Ten minutes without a touch and idle orbs fall asleep; the credit is no longer checked.
                    if (System.currentTimeMillis() - lastTouch <= SLEEP_AFTER || running.isNotEmpty()) refreshBalance() else sleepy = true
                }
            }
        }
        viewModelScope.launch {
            for (e in events) onEvent(e)
        }
        val saved = store.load()
        if (saved != null) {
            showLastSeen()
            connect(saved)
        } else conn = Conn.SignIn
    }

    /** What Home showed last (see [showLastSeen]). */
    @Serializable
    private data class LastHome(val agents: List<Agent>, val previews: List<ChatPreview>)

    private companion object {
        /** How many messages a chat opens with; older ones load when scrolling up. */
        const val PAGE = 30
        /** How often waiting reply text moves onto the screen. */
        const val FLOW_MS = 40L
        const val SEEN = "seen"
        const val LAST_HOME = "home"
    }
}
