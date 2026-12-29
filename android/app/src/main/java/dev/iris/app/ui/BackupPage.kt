package dev.iris.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.Backup
import dev.iris.app.data.BackupStatus
import dev.iris.app.data.Change
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.fileSize
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

// Settings → Backups & undo, the same as the desktop's (BackupSettings.svelte), and the one-time
// question about how long backups are kept.

private val KEEP = listOf("week" to "Week", "month" to "Month", "year" to "Year", "off" to "Off")

private fun dayAndTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

private fun kindOf(b: Backup) = when (b.kind) {
    "manual" -> "made by you"
    "safety" -> "before a restore"
    "upgrade" -> "before an update"
    else -> "daily"
}

@Composable
fun BackupPage(vm: IrisViewModel, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    var status by remember { mutableStateOf<BackupStatus?>(null) }
    var changes by remember { mutableStateOf<List<Change>?>(null) }
    var folder by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf("") }
    var all by remember { mutableStateOf(false) }

    fun take(s: BackupStatus) {
        // (Not while another folder is being typed.)
        if (status == null || folder == status?.copyTo) folder = s.copyTo
        status = s
        vm.backupsChosen = s.chosen
    }
    fun put(name: String, keep: String? = null, copyTo: String? = null) {
        busy = name
        scope.launch {
            vm.attempt { putBackupSettings(keep, copyTo) }?.let { if (copyTo != null) folder = it.copyTo; take(it) }
            busy = ""
        }
    }
    LaunchedEffect(vm.backupsVersion) { vm.attempt { backups() }?.let(::take) }
    LaunchedEffect(vm.changesVersion) { vm.attempt { changes() }?.let { changes = it } }

    Page("Backups & undo", back) {
        val s = status
        item {
            Card {
                CardTitle("Backups", "Every night the server saves your chats, agents, memory, skills and settings, and checks the copy.")
                if (s == null) Hint("Loading… (needs the server's newest version)")
                else {
                    if (s.error.isNotEmpty()) Hint("The last backup failed: ${s.error}", C.danger)
                    else if (s.copyError.isNotEmpty()) Hint("The backup is fine, but the second copy failed: ${s.copyError}", C.danger)
                    Column {
                        Label("Keep backups for a")
                        Segmented(KEEP, s.keep, fill = true) { if (it != s.keep) put("keep", keep = it) }
                    }
                    Hint("Older ones are thinned out: the last days, then one a week, then one a month.")
                    Hint(
                        listOf(
                            s.list.firstOrNull()?.let { "Last one ${relativeTime(it.createdAt)}" } ?: "None yet",
                            s.next?.let { "next ${dayAndTime(it)}" } ?: "daily backups are off",
                            "${fileSize(s.bytes)} in all",
                        ).joinToString(" · "),
                        C.muted,
                    )
                    Button("Back up now", {
                        busy = "make"
                        scope.launch {
                            vm.attempt { makeBackup() }?.let { take(it); vm.showToast("Backup made and checked") }
                            busy = ""
                        }
                    }, icon = Lucide.Archive, primary = false, busy = busy == "make" || s.running)
                }
            }
        }
        if (s != null && s.list.isNotEmpty()) item {
            Card(padding = false) {
                Column {
                    (if (all) s.list else s.list.take(5)).forEachIndexed { i, b ->
                        if (i > 0) Divider()
                        Row(
                            Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                            Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Txt(dayAndTime(b.createdAt), 15.sp, C.text, FontWeight.Medium, maxLines = 1)
                                Txt(
                                    listOfNotNull(
                                        kindOf(b), "${b.messages} ${if (b.messages == 1L) "message" else "messages"}", fileSize(b.bytes),
                                        if (!b.here) "only in the second folder" else if (b.copied) "two copies" else null,
                                    ).joinToString(" · "),
                                    13.sp, C.faint, maxLines = 2,
                                )
                            }
                            Button("Restore", {
                                overlays.show { dismiss ->
                                    SheetTitle("Go back to ${dayAndTime(b.createdAt)}?")
                                    Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Hint("Chats, agents, memory, skills, routines and settings become what they were then. Anything newer goes away. Agents that are working are stopped.", C.muted)
                                        Hint("First the server makes a backup of how things are now, so you can come back. Your devices, API keys, saved logins and the files in agents' folders stay as they are.", C.muted)
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Button("Yes, restore it", {
                                                dismiss()
                                                busy = "restore"
                                                scope.launch {
                                                    vm.attempt { restoreBackup(b.id) }?.let { vm.showToast("Everything is back to ${dayAndTime(b.createdAt)}") }
                                                    busy = ""
                                                }
                                            })
                                            Button("Cancel", { dismiss() }, primary = false)
                                        }
                                    }
                                }
                            }, primary = false, enabled = busy != "restore", busy = busy == "restore")
                        }
                    }
                    if (s.list.size > 5) {
                        Divider()
                        Txt(
                            if (all) "Show fewer" else "Show all ${s.list.size}", 14.sp, C.accentHi, FontWeight.Medium,
                            Modifier.fillMaxWidth().press { all = !all }.padding(horizontal = 18.dp, vertical = 14.dp),
                        )
                    }
                }
            }
        }
        if (s != null) item {
            Card {
                CardTitle(
                    "A second copy",
                    "Backups on the server's own disk are lost if that disk dies. Name a folder on another drive of the server and each backup is copied there too. Chats in it can be read by anyone who can open the folder.",
                )
                Field(folder, { folder = it }, placeholder = "D:\\IRIS backups")
                val changed = folder.trim() != s.copyTo
                AnimatedVisibility(changed || s.copyTo.isNotEmpty()) {
                    if (changed) Button("Save", { put("folder", copyTo = folder) }, busy = busy == "folder")
                    else Button("Turn off", { put("folder", copyTo = "") }, primary = false, busy = busy == "folder")
                }
            }
        }
        item {
            Hint("Not in the backups, for safety: API keys, saved logins, connected services and which devices may sign in. On this server they stay in place; on a new one you enter them again. The files in agents' own folders aren't in them either. Chats you delete stay in older backups until those are gone.")
        }
        item {
            Card {
                CardTitle(
                    "Undo",
                    "What agents changed in the last 30 days, and what you changed in their memory: files in their folders, memory, skills, settings and routines. Commands, sent messages and what they did on websites can't be undone.",
                )
                val list = changes
                if (list == null || list.isEmpty()) Hint(if (list == null) "Loading…" else "Nothing to undo.")
                else list.forEachIndexed { i, c ->
                    if (i > 0) Divider()
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Txt(c.title, 14.5.sp, if (c.undone) C.faint else C.text, maxLines = 2)
                            Txt("${if (c.agentId.isEmpty()) "You" else vm.agent(c.agentId)?.name ?: "removed agent"} · ${relativeTime(c.createdAt)}${if (c.undone) " · undone" else ""}", 12.5.sp, C.faint, maxLines = 1)
                        }
                        UndoButton(vm, c.id, c.undone)
                    }
                }
            }
        }
    }
}

/** Undo, or Put back once undone. If it was changed again since, a sheet asks first. */
@Composable
fun UndoButton(vm: IrisViewModel, id: String, undone: Boolean) {
    val overlays = LocalOverlays.current
    val what = if (undone) "Put back" else "Undo"
    Txt(
        what, 13.5.sp, if (vm.undoing == id) C.faint else C.accentHi, FontWeight.Medium,
        Modifier.press(vm.undoing == null) {
            vm.undo(id, undone) { why ->
                overlays.menu("Careful: $why.", listOf(MenuItem("$what anyway", Lucide.RotateCcw, danger = true) { vm.undo(id, undone, force = true) {} }))
            }
        }.heightIn(min = 44.dp).padding(horizontal = 10.dp, vertical = 12.dp),
    )
}

/** Asked once: how far back the daily backups go. Closing it any other way asks again next time. */
@Composable
fun AskAboutBackups(vm: IrisViewModel) {
    val overlays = LocalOverlays.current
    LaunchedEffect(vm.backupsChosen, vm.setup.done) {
        // (The setup on the computer asks it as well.)
        if (vm.backupsChosen || !vm.setup.done) return@LaunchedEffect
        overlays.show { dismiss ->
            SheetTitle("How long should backups be kept?")
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hint("The server saves your chats, agents, memory and settings every night, so you can go back if something goes wrong. How far back?", C.muted)
                ChoiceCards(
                    listOf(
                        Triple("week", "A week", "The last 7 days"),
                        Triple("month", "A month", "The last 7 days, then one a week"),
                        Triple("year", "A year", "The same, then one a month. Still small on the disk"),
                    ),
                    "",
                ) { pick -> dismiss(); vm.keepBackups(pick) }
                Hint("You can change it any time in Settings → Backups & undo. API keys and saved logins are never in a backup.")
            }
        }
    }
}
