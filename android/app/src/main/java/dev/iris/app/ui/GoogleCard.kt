package dev.iris.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.iris.app.data.GoogleReturn
import dev.iris.app.data.GoogleStatus
import dev.iris.app.data.IrisViewModel
import kotlinx.coroutines.launch

// Gmail and Google Calendar with a sign-in button, on top of Settings → Web & services →
// Connected services (the desktop's GoogleSettings.svelte). The phone's own browser shows
// Google's page; this app waits for it to come back (GoogleReturn), so there is nothing to paste.

/** Google's own page for an app that only its maker uses. */
private const val SETUP = "https://console.cloud.google.com/auth/overview/personal?apis=ws&clientType=desktop&isAgent=true"
private const val PERMISSIONS = "https://myaccount.google.com/permissions"

private enum class Step { None, App, Choose, Wait }

@Composable
fun GoogleCard(vm: IrisViewModel) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var google by remember { mutableStateOf<GoogleStatus?>(null) }
    var want by remember { mutableStateOf(GoogleStatus(mail = true, calendar = true)) }
    var step by remember { mutableStateOf(Step.None) }
    var id by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }

    fun show(g: GoogleStatus) {
        if (step == Step.Wait && g.connected && g.since != google?.since) {
            step = Step.None
            address = ""
            vm.showToast(if (g.email.isEmpty()) "Google is connected" else "Connected to ${g.email}")
        }
        google = g
    }
    fun open(url: String) = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        .onFailure { vm.showToast("There is no browser to open the page with") }
    fun work(block: suspend () -> Unit) {
        busy = true
        scope.launch { block(); busy = false }
    }
    LaunchedEffect(vm.googleVersion) { vm.quiet { google() }.getOrNull()?.let(::show) }
    // The browser came back (maybe while this app slept): finish now.
    LaunchedEffect(GoogleReturn.address) {
        val back = GoogleReturn.address ?: return@LaunchedEffect
        GoogleReturn.address = null
        if (step == Step.Wait) work { vm.attempt { finishGoogle(back) }?.let(::show) }
    }
    val g = google ?: return
    Card {
        CardTitle(
            "Gmail & Google Calendar",
            if (g.connected) null
            else "Agents can look things up in your mail and calendar, and your morning brief knows your day. They only read, unless you allow more.",
        )
        if (g.connected) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Badge(if (g.problem.isEmpty()) "Connected" else "Problem", if (g.problem.isEmpty()) C.success else C.danger)
                Txt(g.email, 13.sp, C.muted, maxLines = 1)
            }
            val allowed = listOfNotNull(
                (if (g.send) "Reads and sends mail" else "Reads mail").takeIf { g.mail },
                (if (g.change) "Reads and changes the calendar" else "Reads the calendar").takeIf { g.calendar },
            )
            Hint(allowed.joinToString(". "))
        }
        if (g.problem.isNotEmpty() && step == Step.None) {
            Hint(g.problem, C.danger)
            Button("Check again", { work { vm.attempt { checkGoogle() }?.let { google = it } } }, primary = false, busy = busy)
        }
        when (step) {
            Step.None -> Button(
                if (g.connected) "Change" else if (g.ready) "Sign in" else "Set up",
                {
                    if (g.connected) want = g
                    step = if (g.ready) Step.Choose else Step.App
                },
                primary = !g.connected,
            )

            Step.App -> {
                Hint("Google lets software read a mailbox only through an app registered with it. You make your own, for you alone. It is free, takes about five minutes and is needed once. It is easier on a computer.")
                Hint("1. Open Google's setup page and sign in with the account whose mail you want.\n2. If it asks for the kind of app, choose Desktop. Give it any name, for example I.R.I.S.\n3. Read Google's terms, and accept them if you agree. At the end it shows a client ID and a client secret.\n4. Paste both here.")
                Button("Open Google's setup page", { open(SETUP) }, Modifier.fillMaxWidth(), primary = false)
                Column {
                    Label("Client ID")
                    Field(id, { id = it.trim() }, placeholder = "….apps.googleusercontent.com", mono = true)
                }
                Column {
                    Label("Client secret")
                    Field(secret, { secret = it.trim() }, password = true, keyboard = KeyboardOptions(keyboardType = KeyboardType.Password))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button("Next", {
                        work { vm.attempt { putGoogleApp(id, secret) }?.let { google = it; secret = ""; step = Step.Choose } }
                    }, enabled = id.isNotEmpty() && secret.isNotEmpty(), busy = busy)
                    Button("Cancel", { step = Step.None }, primary = false)
                }
            }

            Step.Choose -> {
                SwitchRow("Read mail", "Find and read mails. Deleting is never possible.", want.mail, { want = want.copy(mail = it) })
                if (want.mail) SwitchRow("Send mail", "Every mail is shown to you first and waits for your OK, also in Full auto.", want.send, { want = want.copy(send = it) })
                SwitchRow("Read the calendar", "All calendars you have ticked in Google Calendar.", want.calendar, { want = want.copy(calendar = it) })
                if (want.calendar) SwitchRow("Change events", "Every new, changed or deleted event waits for your OK, also in Full auto.", want.change, { want = want.copy(change = it) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(if (g.connected) "Sign in again" else "Sign in with Google", {
                        work {
                            val port = GoogleReturn.wait()
                            vm.attempt { startGoogle(want, port) }?.let { url -> step = Step.Wait; open(url) }
                        }
                    }, enabled = want.mail || want.calendar, busy = busy)
                    Button("Cancel", { step = Step.None; leaving = false }, primary = false)
                }
                if (!g.connected) Button("Use another client ID", { id = ""; secret = ""; step = Step.App }, primary = false)
                else if (!leaving) Button("Disconnect", { leaving = true }, primary = false)
                else Button("Yes, disconnect", {
                    work {
                        vm.attempt { disconnectGoogle() }?.let { revoked ->
                            vm.showToast(if (revoked) "Disconnected: Google took the permission back" else "Disconnected here, but Google couldn't be reached. Remove I.R.I.S. yourself at $PERMISSIONS")
                            step = Step.None
                            leaving = false
                            vm.attempt { google() }?.let { google = it }
                        }
                    }
                }, primary = false, busy = busy)
                Hint("The sign-in stays on your server, encrypted, and is never in a backup. What agents read goes to your AI provider, like everything in a chat.")
            }

            Step.Wait -> {
                Hint("Allow it on Google's page, then come back here.")
                Txt("Didn't it work by itself?", 13.sp, C.muted, FontWeight.Medium)
                Hint("Copy the address of the last page (it starts with http://127.0.0.1) and paste it here.")
                Field(address, { address = it.trim() }, placeholder = "http://127.0.0.1:…", mono = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button("Finish", { work { vm.attempt { finishGoogle(address) }?.let(::show) } }, enabled = address.isNotEmpty(), busy = busy)
                    Button("Back", { step = Step.Choose }, primary = false)
                }
            }
        }
    }
}
