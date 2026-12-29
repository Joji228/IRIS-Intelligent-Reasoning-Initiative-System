package dev.iris.app.ui

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.Brief
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.Push
import dev.iris.app.data.Quiet
import kotlinx.coroutines.launch
import java.util.TimeZone

// The two cards about the user's day, the same as the desktop's: the morning brief (on top of
// Settings → Routines, BriefCard.svelte) and the quiet hours (Settings → Notifications,
// NotificationSettings.svelte).

/** Android's own clock dialog; times are "08:00". */
private fun pickTime(context: Context, now: String, onPick: (String) -> Unit) {
    val (h, m) = now.split(':').map { it.toIntOrNull() ?: 0 }.let { (it.getOrNull(0) ?: 0) to (it.getOrNull(1) ?: 0) }
    TimePickerDialog(context, { _, hour, minute -> onPick("%02d:%02d".format(java.util.Locale.ROOT, hour, minute)) }, h, m, DateFormat.is24HourFormat(context)).show()
}

/** The morning brief: a routine of its own kind. Nothing on a server that doesn't know it. */
@Composable
fun BriefCard(vm: IrisViewModel, nextText: (Long?) -> String) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var brief by remember { mutableStateOf<Brief?>(null) }
    var sending by remember { mutableStateOf(false) }
    LaunchedEffect(vm.routinesVersion) { vm.quiet { brief() }.getOrNull()?.let { brief = it } }
    val b = brief ?: return
    fun save(next: Brief) {
        brief = next
        scope.launch { brief = vm.attempt { putBrief(next) } ?: b }
    }
    val iris = vm.agents.firstOrNull { it.role == "main" }?.name ?: "Iris"
    Card {
        SwitchRow("Morning brief", "$iris tells you what needs you, what happened and what's coming up; with Google connected, also your day and important mail. Nothing to say, no message.", b.on, { save(b.copy(on = it)) })
        if (b.on) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) { SelectField("When", b.at, { pickTime(context, b.at) { save(b.copy(at = it)) } }) }
            }
            Segmented(listOf("daily" to "Every day", "weekdays" to "Weekdays"), b.days, fill = true) { save(b.copy(days = it)) }
            Txt("Next: ${nextText(b.nextRun)}", 11.5.sp, C.faint)
            if (b.lastResult.isNotEmpty()) Txt("Last: ${if (b.lastRun != null) nextText(b.lastRun) + " · " else ""}${b.lastResult}", 11.5.sp, C.faint)
            b.routineId?.let { id ->
                Button("Send one now", {
                    sending = true
                    scope.launch {
                        vm.attempt { runRoutine(id) }?.let { vm.showToast("Writing it: see $iris's chat") }
                        sending = false
                    }
                }, icon = Lucide.Play, primary = false, busy = sending)
            }
        }
    }
}

/** When this and every other device holds its notifications back (the server's hours). */
@Composable
fun QuietCard(vm: IrisViewModel) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var quiet by remember { mutableStateOf<Quiet?>(null) }
    LaunchedEffect(Unit) { vm.quiet { quiet() }.getOrNull()?.let { quiet = it } }
    val q = quiet ?: return
    fun save(next: Quiet) {
        quiet = next
        scope.launch { quiet = vm.attempt { putQuiet(next) }?.also { Push.quiet = it } ?: q }
    }
    Card {
        SwitchRow("Quiet hours", "Notifications wait and are shown together afterwards, on all your devices. Agents keep working.", q.on, { save(q.copy(on = it)) })
        if (q.on) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) { SelectField("From", q.from, { pickTime(context, q.from) { save(q.copy(from = it)) } }) }
                Box(Modifier.weight(1f)) { SelectField("Until", q.to, { pickTime(context, q.to) { save(q.copy(to = it)) } }) }
            }
            // The hours are the server's: say so only where that makes a difference.
            if (q.offset != TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000) {
                val there = java.time.Instant.now().atOffset(java.time.ZoneOffset.ofTotalSeconds(q.offset * 60))
                Hint("By the server's clock, where it is %02d:%02d now.".format(java.util.Locale.ROOT, there.hour, there.minute))
            }
            Divider()
            SwitchRow("Let approvals through", "An agent stands still until you answer one. Off: they wait for the end too.", q.approvals, { save(q.copy(approvals = it)) })
            Hint("Finished work, questions and problems wait. Your morning brief always comes at the time you picked.")
        }
    }
}
