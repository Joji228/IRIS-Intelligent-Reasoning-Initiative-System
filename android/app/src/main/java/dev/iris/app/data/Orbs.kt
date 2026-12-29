package dev.iris.app.data

// What an agent's orb shows: its state (what it's up to) and what its speech bubble says
// (app/src/lib/orbs.ts).

/** Ten minutes without a touch, or that long in the background: idle orbs doze. */
const val SLEEP_AFTER = 10 * 60_000L

enum class OrbState {
    Idle, Sleeping, Thinking, Searching, Reading, Working, Team, Reviewing, Compacting, Waiting, Designing,
    Celebrate, Failed, Unread, Spawn, Spin;

    /** Doing something (rings spin, a chip shows the step). */
    val busy get() = this !in setOf(Idle, Sleeping, Unread, Celebrate, Failed, Spawn)
}

/**
 * A small thing an orb with nothing to do does now and then: a movement (Orb.kt; some are faces
 * only), how long it takes, the faces it makes on the way [when in ms, which face], and how
 * often it comes up against the others. Between them it rests.
 */
class Act(val name: String, val ms: Int, val weight: Float, vararg val faces: Pair<Int, String>)

val ACTS = listOf(
    Act("blink", 260, 9f),
    Act("blink2", 520, 3f),
    Act("look", 2400, 4f, 0 to "glanceLeft", 900 to "glanceRight", 1900 to "neutral"),
    Act("wonder", 2600, 2f, 0 to "upRight", 1100 to "upLeft", 2100 to "soft"),
    Act("drift", 4200, 2f),
    Act("tilt", 1800, 3f, 0 to "curious"),
    Act("twinkle", 1100, 2f),
    Act("orbit", 1900, 2.5f, 0 to "glanceRight", 300 to "lookDown", 750 to "glanceLeft", 1200 to "lookUp", 1650 to "neutral"),
    Act("hop", 900, 1.5f, 0 to "happy"),
    Act("hula", 2400, 1.5f, 0 to "happy", 1900 to "proud"),
    Act("peek", 2100, 1.5f, 0 to "neutral", 500 to "glanceLeft", 980 to "glanceRight", 1450 to "wide"),
    Act("spin", 1300, 1.5f, 0 to "neutral", 440 to "happy"),
    Act("comet", 1500, 1.5f, 0 to "upLeft", 550 to "lookUp", 850 to "upRight", 1300 to "starry"),
    Act("hum", 2600, 1.2f, 0 to "bliss", 2100 to "happy"),
    Act("yawn", 2500, 1f, 0 to "drowsy", 650 to "squeezed", 1750 to "drowsy", 2200 to "soft"),
    Act("doze", 2900, 0.8f, 0 to "drowsy", 900 to "asleep", 1920 to "wide", 2550 to "neutral"),
    Act("sneeze", 1300, 0.5f, 0 to "worried", 380 to "squeezed", 780 to "dazed", 1100 to "neutral"),
)

private fun acts(vararg names: String) = ACTS.filter { it.name in names }

/** With a reply to read: it tries to catch your eye. */
val NUDGES = listOf(Act("nudge", 1100, 5f, 0 to "wide", 600 to "happy")) + acts("hop", "blink")

/** When it's tapped. */
val POKES = listOf(Act("squish", 750, 5f, 0 to "squeezed", 220 to "happy")) + acts("hop", "spin", "hula", "sneeze")

/** Picks an act; [x] is a random number from 0 to 1. */
fun pickAct(from: List<Act>, x: Float): Act {
    var left = x * from.sumOf { it.weight.toDouble() }.toFloat()
    for (a in from) { left -= a.weight; if (left <= 0) return a }
    return from[0]
}

private val SEARCH = setOf(
    "web_search", "web_fetch", "search_chats", "search_files", "code_search", "search_apps", "browser_open", "browser_click",
    "browser_type", "browser_scroll", "browser_back", "browser_login",
)
private val READ = setOf(
    "read_file", "list_files", "code_read", "code_diff", "browser_read", "view_image", "use_skill", "get_settings",
    "list_routines", "list_accounts", "list_models", "get_time", "system_status", "code_status",
)
private val TEAM = setOf("list_agents", "create_agent", "delegate_task", "check_task", "dismiss_agent", "keep_agent", "request_tools")

/** What the orb is up to, from the agent's run, mood and unread replies. */
fun orbState(
    activity: String? = null,
    mood: String? = null,
    working: Boolean = false,
    waiting: Boolean = false,
    unread: Boolean = false,
    sleepy: Boolean = false,
): OrbState {
    when (mood) {
        "spawn" -> return OrbState.Spawn
        "spin" -> return OrbState.Spin
        "happy" -> return OrbState.Celebrate
        "sad" -> return OrbState.Failed
    }
    if (waiting || activity == "waiting") return OrbState.Waiting
    if (activity != null || working) {
        val a = activity ?: "thinking"
        return when {
            a == "thinking" || a == "writing" -> OrbState.Thinking
            a == "compacting" -> OrbState.Compacting
            a == "reviewing" -> OrbState.Reviewing
            a == "designing" -> OrbState.Designing
            a in TEAM -> OrbState.Team
            a in SEARCH || a.startsWith("browser_") -> OrbState.Searching
            a in READ -> OrbState.Reading
            else -> OrbState.Working
        }
    }
    if (unread) return OrbState.Unread
    if (sleepy) return OrbState.Sleeping
    return OrbState.Idle
}

private val BY_TOOL = mapOf(
    "web_search" to listOf("Searching the web…", "Looking it up…", "Going through results…"),
    "web_fetch" to listOf("Reading a page…", "Skimming the page…"),
    "search_chats" to listOf("Searching past chats…", "Jogging my memory…"),
    "read_file" to listOf("Reading files…", "Looking it over…"),
    "list_files" to listOf("Looking at files…"),
    "write_file" to listOf("Writing it down…", "Saving a file…"),
    "edit_file" to listOf("Making a change…", "Editing a file…"),
    "search_files" to listOf("Searching the files…"),
    "check_command" to listOf("Checking on a command…"),
    "update_plan" to listOf("Making a plan…"),
    "retrying" to listOf("No answer yet, trying again…"),
    "run_command" to listOf("Running a command…", "Checking the output…"),
    "view_image" to listOf("Looking at the picture…"),
    "memory" to listOf("Making a note…"),
    "get_time" to listOf("Checking the time…"),
    "system_status" to listOf("Checking the server…", "Taking its pulse…"),
    "app_updates" to listOf("Checking for updates…"),
    "search_apps" to listOf("Looking for the app…"),
    "update_apps" to listOf("Updating apps…"),
    "install_app" to listOf("Installing an app…"),
    "uninstall_app" to listOf("Removing an app…"),
    "windows_updates" to listOf("Checking Windows Update…"),
    "power" to listOf("Getting ready to restart…"),
    "list_agents" to listOf("Checking the team…"),
    "create_agent" to listOf("Bringing in a new agent…"),
    "delegate_task" to listOf("Handing out a task…", "Passing it along…"),
    "check_task" to listOf("Checking on the team…"),
    "dismiss_agent" to listOf("Wrapping up with an agent…"),
    "keep_agent" to listOf("Keeping an agent on…"),
    "request_tools" to listOf("Asking Iris for tools…"),
    "create_routine" to listOf("Scheduling a routine…"),
    "list_routines" to listOf("Checking the routines…"),
    "delete_routine" to listOf("Removing a routine…"),
    "get_settings" to listOf("Checking the settings…"),
    "change_setting" to listOf("Changing a setting…"),
    "list_models" to listOf("Checking the models…"),
    "switch_model" to listOf("Switching models…"),
    "use_skill" to listOf("Reading a how-to…"),
    "save_skill" to listOf("Saving a how-to…"),
    "list_accounts" to listOf("Checking saved accounts…"),
    "mail_search" to listOf("Looking through the mail…"),
    "mail_read" to listOf("Reading a mail…"),
    "mail_send" to listOf("Sending a mail…"),
    "calendar_events" to listOf("Looking at the calendar…"),
    "calendar_change" to listOf("Changing the calendar…"),
    "browser_open" to listOf("Opening a page…", "Browsing…"),
    "browser_read" to listOf("Reading the page…"),
    "browser_click" to listOf("Clicking through…"),
    "browser_type" to listOf("Typing…"),
    "browser_scroll" to listOf("Scrolling…"),
    "browser_login" to listOf("Signing in…"),
    "code_status" to listOf("Checking the code…"),
    "code_search" to listOf("Searching the code…"),
    "code_read" to listOf("Reading the code…"),
    "code_edit" to listOf("Editing the code…", "Making changes…"),
    "code_write" to listOf("Writing code…"),
    "code_diff" to listOf("Looking at the changes…"),
    "code_apply" to listOf("Testing the change…"),
    "code_install" to listOf("Building the new version…"),
    "code_verify" to listOf("Checking the new version…"),
    "compacting" to listOf("Tidying up the chat…"),
    "designing" to listOf("Getting to know my job…", "Setting myself up…"),
    "reviewing" to listOf("Double-checking that command…"),
    "ask_user" to listOf("Asking you something…"),
)

/** Plain words for the speech bubble, a few to rotate through on long steps. */
fun phrases(state: OrbState, activity: String?): List<String> {
    val a = activity.orEmpty()
    return when (state) {
        OrbState.Waiting -> listOf("Waiting for you…", "Need your OK…")
        OrbState.Celebrate -> listOf("Done!", "All done!")
        OrbState.Failed -> listOf("Hit a snag…")
        OrbState.Unread -> listOf("New reply!")
        OrbState.Spawn -> listOf("Hi!")
        OrbState.Sleeping -> listOf("Zzz…")
        OrbState.Idle -> emptyList()
        OrbState.Thinking ->
            if (a == "writing") listOf("Writing…")
            else listOf("Thinking…", "Mulling it over…", "Piecing it together…", "Working it out…")
        else -> BY_TOOL[a]
            ?: if (a.startsWith("mcp__")) listOf("Using ${a.removePrefix("mcp__").substringBefore("__")}…")
            else listOf("Working on it…", "Chipping away…")
    }
}
