package dev.iris.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.BuildConfig
import dev.iris.app.data.Fallback
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.Limits
import dev.iris.app.data.UsageDaily
import dev.iris.app.data.MemoryText
import dev.iris.app.data.ResponseStyle
import dev.iris.app.data.Screen
import dev.iris.app.data.SearchStatus
import dev.iris.app.data.formatTokens
import dev.iris.app.data.modelName
import kotlinx.coroutines.launch

/** The sections in the desktop's three groups (Settings.svelte), each saying what's behind it. */
private data class Section(val id: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val hint: String)

private val GROUPS = listOf(
    "General" to listOf(
        Section("responses", "Personality & memory", Lucide.MessageText, "How they talk, what they know of you"),
        Section("voice", "Voice & calls", Lucide.Mic, "Speech, voices, language"),
        Section("notifications", "Notifications", Lucide.Bell, "What this phone tells you about"),
    ),
    "Agents" to listOf(
        Section("models", "Models & providers", Lucide.Cpu, "Model, thinking, long chats"),
        Section("approvals", "Approvals & activity", Lucide.ShieldCheck, "What runs without asking you"),
        Section("search", "Web & services", Lucide.Plug, "Search, connections, logins"),
        Section("routines", "Routines", Lucide.Calendar, "What agents do on a schedule"),
        Section("skills", "Skills", Lucide.BookOpen, "How-tos the team saved"),
    ),
    "Server" to listOf(
        Section("limits", "Usage & limits", Lucide.Gauge, "Tokens, cost, caps"),
        Section("devices", "Devices & remote access", Lucide.Smartphone, "Paired devices, adding one"),
        Section("about", "About & updates", Lucide.Info, "Version, updates, unpairing"),
    ),
)

/** Ways on from a page to the ones that belong to it. */
@Composable
fun Links(vm: IrisViewModel, vararg links: Triple<String, String, androidx.compose.ui.graphics.vector.ImageVector>) = Card(padding = false) {
    Column {
        links.forEachIndexed { i, (id, title, icon) ->
            if (i > 0) Divider(inset = true)
            NavRow(icon, title) { vm.open(Screen.Settings(id)) }
        }
    }
}

@Composable
fun SettingsScreen(vm: IrisViewModel, page: String?) {
    val back = { vm.back(); Unit }
    when (page) {
        null -> Page("Settings", back, state = vm.settingsScroll) {
            GROUPS.forEachIndexed { gi, (title, sections) ->
                item(key = title) {
                    Column(Modifier.appearIn(gi), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        GroupTitle(title)
                        Card(padding = false) {
                            Column {
                                sections.forEachIndexed { i, s ->
                                    if (i > 0) Divider(inset = true)
                                    NavRow(s.icon, s.title, s.hint) { vm.open(Screen.Settings(s.id)) }
                                }
                                if (gi == 0) {
                                    Divider(inset = true)
                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                                        RowIcon(Lucide.Brain)
                                        SwitchRow("Show full thinking", "In chats, not just one line", vm.fullThinking, vm::showFullThinking)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        "approvals" -> ApprovalsPage(vm, back)
        "models" -> ModelsPage(vm, back)
        "responses" -> ResponsesPage(vm, back)
        "limits" -> LimitsPage(vm, back)
        "search" -> SearchPage(vm, back)
        "about" -> AboutPage(vm, back)
        "notifications" -> NotificationsPage(vm, back)
        "voice" -> VoicePage(vm, back)
        "problems" -> ProblemsPage(vm, back)
        else -> SettingsPage(vm, page, back)
    }
}

// ---- Models ----------------------------------------------------------------------------

@Composable
private fun ModelsPage(vm: IrisViewModel, back: () -> Unit) {
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    var reasoning by remember { mutableStateOf<String?>(null) }
    var fallback by remember { mutableStateOf<Fallback?>(null) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.loadModelSettings()
        reasoning = vm.attempt { reasoning() }?.effort
        fallback = vm.attempt { fallback() }
    }
    val dm = vm.defaultModel
    val providerName = { id: String -> vm.providers.firstOrNull { it.id == id }?.name ?: id }

    /** Picks a provider (when there are several), then one of its live models. */
    fun pickModel(title: String, provider: String, current: String?, onPick: (String, String) -> Unit) {
        fun chooseModel(p: String) = scope.launch {
            val list = vm.attempt { models(p) }.orEmpty()
            if (list.isEmpty()) vm.showToast("${providerName(p)} didn't list any models")
            else overlays.picker(title, list.map { it to modelName(it).let { n -> if (n != it) "$n · $it" else it } }, current) { onPick(p, it) }
        }
        if (vm.chatProviders.size > 1) {
            overlays.picker("Provider", vm.chatProviders.map { it.id to it.name }, provider) { chooseModel(it) }
        } else chooseModel(provider)
    }

    Page("Models & providers", back) {
        item {
            Card(accent = true) {
                CardTitle("Default model", "For every agent that has no model of its own.")
                SelectField(null, dm?.let { "${modelName(it.model)} · ${it.providerName}" } ?: "Loading…", onClick = {
                    if (dm != null) pickModel("Model for every agent", dm.provider, dm.model) { p, m ->
                        scope.launch { vm.setDefaultModel(p, m) }
                    }
                })
                Divider()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Label("Thinking effort")
                    EffortSlider(reasoning ?: vm.reasoningDefault, { level ->
                        reasoning = level
                        scope.launch { vm.attempt { putReasoning(level) }?.let { reasoning = it.effort; vm.reasoningDefault = it.effort } }
                    })
                    Hint("More thinking gives more careful answers, but is slower and costs more.")
                }
            }
        }
        item {
            // When chats compact: Iris and the other agents each have their own point.
            LaunchedEffect(Unit) { vm.attempt { compaction() }?.let { vm.compaction = it } }
            Card {
                CardTitle(
                    "Summarize long chats",
                    "Past this many tokens, older messages become a summary. Nothing is deleted. Longer chats are slower and cost more.",
                )
                val c = vm.compaction
                if (c == null) Hint("Loading… (needs the server's newest version)")
                else {
                    val short = { n: Long -> if (n >= 1_000_000) "${n / 1_000_000}M" else "${n / 1000}k" }
                    for ((key, who) in listOf("main" to "Iris", "other" to "Other agents")) {
                        Label(who)
                        Segmented(c.steps.map { it.toString() to short(it) }, (if (key == "main") c.main else c.other).toString(), fill = true) { v ->
                            val n = v.toLong()
                            scope.launch {
                                vm.attempt { if (key == "main") putCompaction(c.other, n) else putCompaction(n, c.main) }?.let {
                                    vm.compaction = it
                                    vm.showToast("Saved")
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            val f = fallback
            Card {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        CardTitle("Backup model", "Answers when the main one can't (down, out of credit, too busy).")
                    }
                    Switch(f?.enabled == true, { on ->
                        val next = (f ?: Fallback()).copy(enabled = on)
                        fallback = next
                        if (!on || next.model.isNotEmpty()) scope.launch { vm.attempt { putFallback(next) }?.let { fallback = it } }
                    })
                }
                AnimatedVisibility(f?.enabled == true) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val provider = f?.provider?.ifEmpty { null } ?: dm?.provider.orEmpty()
                        SelectField("Model", f?.model?.takeIf { it.isNotEmpty() }?.let { "${modelName(it)} · ${providerName(provider)}" } ?: "Choose a model", onClick = {
                            pickModel("Backup model", provider, f?.model) { p, m ->
                                val next = Fallback(true, p, m)
                                fallback = next
                                saving = true
                                scope.launch {
                                    vm.attempt { putFallback(next) }?.let { fallback = it; vm.showToast("Backup: ${modelName(it.model)}") }
                                    saving = false
                                }
                            }
                        })
                        if (f != null && f.provider == dm?.provider) {
                            Hint("Same provider as your main model, so it only helps if that one model fails.", C.warn)
                        }
                    }
                }
            }
        }
        item { Links(vm, Triple("providers", "AI providers", Lucide.Server)) }
    }
}

val AUTO_MODES = listOf(
    Triple("off", "Ask", "Every command waits for your approval."),
    Triple("careful", "Auto", "Ordinary work runs by itself. It asks only for what can't be undone, your secrets, security, money, or anything off-task."),
    Triple("full", "Full auto", "Runs without interruptions. Only dangerous things ask you."),
)

// ---- Approvals -------------------------------------------------------------------------

@Composable
private fun ApprovalsPage(vm: IrisViewModel, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var auto by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { auto = vm.attempt { autoDefault() }?.mode }
    Page("Approvals & activity", back) {
        item {
            Card {
                CardTitle("New agents start with", "Dangerous things (shutting down, wiping disks, passwords, payments) always ask, whatever you pick.")
                ChoiceCards(AUTO_MODES, auto ?: "") { mode ->
                    auto = mode
                    scope.launch { vm.attempt { putAutoDefault(mode) }?.let { auto = it.mode } }
                }
            }
        }
        item {
            Card {
                CardTitle("Your agents")
                vm.orderedAgents.forEachIndexed { i, a ->
                    if (i > 0) Divider()
                    val own = autoMode(a)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Orb(a, 30.dp, still = true)
                        Txt(a.name, 15.sp, C.text, FontWeight.Medium, Modifier.weight(1f), maxLines = 2)
                        Segmented(listOf("off" to "Ask", "careful" to "Auto", "full" to "Full"), own) { mode ->
                            if (mode != own) vm.setAuto(a.id, mode)
                        }
                    }
                }
            }
        }
        item { Links(vm, Triple("activity", "Activity log", Lucide.Activity)) }
    }
}

// ---- Personality & memory --------------------------------------------------------------

private val STYLES = listOf(
    Triple("balanced", "Balanced", "Clear and friendly, with detail when it helps."),
    Triple("concise", "Straight to the point", "The answer first. No fluff, no recap."),
    Triple("analyst", "Deep analyst", "Breaks it down, weighs options, risks and unknowns."),
    Triple("witty", "Witty", "Banter and dry humor, still useful and correct."),
    Triple("teacher", "Teacher", "Step by step in plain words, with examples."),
    Triple("professional", "Professional", "Polished and structured, ready to forward."),
)

@Composable
private fun ResponsesPage(vm: IrisViewModel, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<ResponseStyle?>(null) }
    var preset by remember { mutableStateOf("balanced") }
    var custom by remember { mutableStateOf("") }
    var memory by remember { mutableStateOf<MemoryText?>(null) }
    var memoryText by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var savingMemory by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.attempt { style() }?.let { saved = it; preset = it.preset; custom = it.custom }
        vm.attempt { userMemory() }?.let { memory = it; memoryText = it.text }
    }
    Page("Personality & memory", back) {
        item {
            Card {
                CardTitle("How agents talk to you", "From their next reply on.")
                ChoiceCards(STYLES, preset) { pick ->
                    val before = preset
                    preset = pick
                    scope.launch { vm.attempt { putStyle(ResponseStyle(pick, saved?.custom.orEmpty())) }?.let { saved = it } ?: run { preset = before } }
                }
                Column { Label("In your own words (optional)"); TextArea(custom, { custom = it }, "e.g. Use metric units. Answer in Greek when I write in Greek.", minHeight = 90, maxLength = 2000) }
                val dirty = saved != null && custom.trim() != saved?.custom
                AnimatedVisibility(dirty) { Button("Save", {
                    busy = true
                    scope.launch {
                        vm.attempt { putStyle(ResponseStyle(preset, custom.trim())) }?.let { saved = it; vm.showToast("Saved") }
                        busy = false
                    }
                }, enabled = dirty, busy = busy) }
            }
        }
        item {
            val m = memory
            Card {
                CardTitle("What agents know about you", "Every agent reads this, and adds to it when you tell them something worth remembering.")
                TextArea(memoryText, { memoryText = it }, "Nothing yet.", minHeight = 140, mono = true, maxLength = m?.limit)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("${memoryText.trim().length} / ${m?.limit ?: "…"}", 12.sp, C.faint, modifier = Modifier.weight(1f))
                    Button("Save", {
                        savingMemory = true
                        scope.launch {
                            vm.attempt { putUserMemory(memoryText) }?.let { memory = it; memoryText = it.text; vm.showToast("Memory saved") }
                            savingMemory = false
                        }
                    }, enabled = m != null && memoryText != m.text, busy = savingMemory)
                }
            }
        }
    }
}

// ---- Limits ------------------------------------------------------------------------------

private val DAILY = listOf(0L, 250_000L, 500_000L, 1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L)
private val WEEKLY = listOf(0L, 1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L, 25_000_000L, 50_000_000L)

@Composable
private fun LimitsPage(vm: IrisViewModel, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var limits by remember { mutableStateOf<Limits?>(null) }
    var daily by remember { mutableLongStateOf(0L) }
    var weekly by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.attempt { limits() }?.let { limits = it; daily = it.dailyTokens; weekly = it.weeklyTokens } }
    var usage by remember { mutableStateOf<UsageDaily?>(null) }
    var usageMode by remember { mutableStateOf(vm.usageMode) }
    var range by remember { mutableIntStateOf(30) }
    LaunchedEffect(range) { usage = vm.attempt { usageDaily(range) } ?: usage }
    fun save() {
        busy = true
        scope.launch {
            val done = vm.attempt { putLimits(daily, weekly) }
            // (Refused or no answer: show what still holds.)
            (done ?: limits)?.let { limits = it; daily = it.dailyTokens; weekly = it.weeklyTokens }
            busy = false
        }
    }
    Page("Usage & limits", back) {
        item {
            Card {
                CardTitle("Usage")
                Segmented(listOf("tokens" to "Tokens", "money" to "Money", "both" to "Both"), usageMode) { usageMode = it; vm.usageMode = it }
                Segmented(listOf("14" to "14 days", "30" to "30 days", "90" to "90 days"), range.toString()) { range = it.toInt() }
                val u = usage
                if (u == null) Hint("Loading… (needs the server's newest version)") else UsageChart(u, usageMode)
            }
        }
        item { Hint("Limits hold for all agents together. At a limit they stop until it resets, or you raise it.") }
        for ((label, presets, row) in listOf(Triple("Daily limit", DAILY, 0), Triple("Weekly limit", WEEKLY, 1))) {
            item(label) {
                val value = if (row == 0) daily else weekly
                Card {
                    UsageBar(label, if (row == 0) limits?.usedToday ?: 0 else limits?.usedThisWeek ?: 0, value, if (row == 0) "Used today · resets at midnight" else "Used this week · resets on Monday")
                    Chips(presets.map { it.toString() to if (it == 0L) "Off" else formatTokens(it) }, value.toString()) {
                        if (row == 0) daily = it.toLong() else weekly = it.toLong()
                        save()
                    }
                    Field(
                        if (value == 0L || value in presets) "" else value.toString(),
                        { t -> val n = t.filter(Char::isDigit).take(10).toLongOrNull() ?: 0L; if (row == 0) daily = n else weekly = n },
                        placeholder = "Another amount (tokens)",
                        keyboard = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    val stored = if (row == 0) limits?.dailyTokens else limits?.weeklyTokens
                    AnimatedVisibility(stored != null && value != stored && value !in presets) { Button("Set this limit", ::save, busy = busy) }
                }
            }
        }
    }
}

// ---- Search ------------------------------------------------------------------------------

@Composable
private fun SearchPage(vm: IrisViewModel, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<SearchStatus?>(null) }
    var provider by remember { mutableStateOf("auto") }
    var key by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.attempt { search() }?.let { status = it; provider = it.provider } }
    Page("Web & services", back) {
        item {
            Card {
                CardTitle("Web search", status?.let { "Now: ${when (it.active) { "tavily" -> "Tavily"; "deepseek" -> "DeepSeek"; else -> "DuckDuckGo" }}." })
                ChoiceCards(
                    listOf(
                        Triple("auto", "Automatic", "Tavily when a key is saved, otherwise DuckDuckGo."),
                        Triple("duckduckgo", "DuckDuckGo", "Free, no key. Can turn busy agents away."),
                        Triple("tavily", "Tavily", "Best for most people, also in Greek. 1,000 free searches a month."),
                        Triple("deepseek", "DeepSeek", "Good for tech topics, weaker for local news. About $0.75 per 1,000 searches from your balance."),
                    ),
                    provider,
                ) { pick ->
                    val before = provider
                    provider = pick
                    scope.launch { vm.attempt { putSearch(pick, null) }?.let { status = it } ?: run { provider = before } }
                }
                if (provider == "auto" || provider == "tavily") {
                    Column {
                        Label(if (status?.hasTavilyKey == true) "Tavily key (one is saved)" else "Tavily key")
                        Field(key, { key = it.trim() }, placeholder = "tvly-…", password = true, keyboard = KeyboardOptions(keyboardType = KeyboardType.Password))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button("Save key", {
                            busy = true
                            scope.launch {
                                vm.attempt { putSearch(provider, key.ifEmpty { null }) }?.let { status = it; key = ""; vm.showToast("Key saved") }
                                busy = false
                            }
                        }, enabled = status != null && key.isNotEmpty(), busy = busy)
                        if (status?.hasTavilyKey == true) {
                            Button("Remove key", {
                                removing = true
                                scope.launch {
                                    vm.attempt { putSearch(provider, "") }?.let { status = it; vm.showToast("Tavily key removed") }
                                    removing = false
                                }
                            }, primary = false, busy = removing)
                        }
                    }
                }
            }
        }
        item { Links(vm, Triple("connections", "Connected services", Lucide.Plug), Triple("accounts", "Saved logins", Lucide.KeyRound)) }
    }
}

// ---- About -------------------------------------------------------------------------------

@Composable
private fun AboutPage(vm: IrisViewModel, back: () -> Unit) {
    val overlays = LocalOverlays.current
    Page("About & updates", back) {
        item {
            Card {
                CardTitle("I.R.I.S. for Android", "Version ${BuildConfig.VERSION_NAME}. Everything runs on your server.")
                Row { Txt("This device", 13.5.sp, C.muted, modifier = Modifier.weight(1f)); Txt(vm.deviceName, 13.5.sp, C.text, FontWeight.Medium) }
                vm.defaultModel?.let { Row { Txt("Default model", 13.5.sp, C.muted, modifier = Modifier.weight(1f)); Txt(modelName(it.model), 13.5.sp, C.text, FontWeight.Medium) } }
            }
        }
        item {
            Card {
                val offer = vm.phoneUpdate
                val progress = vm.updateProgress
                if (offer != null) {
                    val (release, _) = offer
                    CardTitle("Version ${release.version} is out", "You have ${BuildConfig.VERSION_NAME}. Your chats and pairing stay. Android asks you to confirm the install.")
                    if (release.notes.isNotBlank()) {
                        // What's new, rendered (the notes' own "What's new" heading is dropped).
                        Box(Modifier.fillMaxWidth().background(C.accentSoft.copy(alpha = 0.35f), RoundedCornerShape(Radius.md)).padding(12.dp)) {
                            Markdown(release.notes.replace(Regex("^\\s*#{1,3}\\s*What's new\\s*\\n", RegexOption.IGNORE_CASE), ""), color = C.muted, size = 13.5f)
                        }
                    }
                    Button(
                        if (progress != null) "Downloading… $progress%" else "Download and install",
                        { vm.installUpdate() },
                        icon = Lucide.Download,
                        enabled = progress == null,
                    )
                } else {
                    val latest = vm.update?.latest
                    CardTitle(
                        "Updates",
                        when {
                            vm.update == null -> "Looking for updates needs the server to answer."
                            latest != null -> "You have the newest version (${BuildConfig.VERSION_NAME})."
                            else -> "No published release was found yet."
                        },
                    )
                    Button(
                        if (vm.updateChecking) "Checking…" else "Check now",
                        { vm.checkUpdateNow() },
                        icon = Lucide.Info,
                        primary = false,
                        busy = vm.updateChecking,
                    )
                    vm.updateCheckResult?.let {
                        Txt(it, 12.5.sp, if (it.startsWith("Checked")) C.success else C.danger)
                    }
                }
                vm.updateNote?.let { Txt(it, 12.5.sp, C.danger) }
            }
        }
        item {
            Card {
                CardTitle("Unpair this phone", "Removes the pairing from this phone. To sign it out on the server too, remove it in Devices.")
                Button("Unpair", {
                    overlays.menu("Unpair this phone?", listOf(MenuItem("Unpair", Lucide.LogOut, danger = true) { vm.signOut() }))
                }, icon = Lucide.LogOut, primary = false)
            }
        }
        item { Txt("MIT license · Lucide icons (ISC)", 11.5.sp, C.faint, modifier = Modifier.padding(horizontal = 4.dp)) }
    }
}
