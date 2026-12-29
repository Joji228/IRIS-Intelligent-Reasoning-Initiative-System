package dev.iris.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.iris.app.data.Agent
import dev.iris.app.data.IrisViewModel
import dev.iris.app.data.Push

// What someone new sees: how to pair (on the sign-in screen), then on Home a few first tasks and
// one question about notifications. The rest of the setup is on the computer (Setup.svelte),
// because that's where the AI key is entered.

/** Turns notifications on, asking Android's permission first where it's needed. */
@Composable
fun rememberTurnOnPush(vm: IrisViewModel): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) Push.enable(context) else vm.showToast("Notifications are blocked for I.R.I.S. in Android's settings")
    }
    return {
        val needs = Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        if (needs) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else Push.enable(context)
    }
}

/** How to pair, in three short steps. */
@Composable
fun PairingSteps(modifier: Modifier = Modifier) = Column(
    modifier.fillMaxWidth().background(C.surface, RoundedCornerShape(Radius.lg)).padding(18.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
) {
    listOf(
        "Open I.R.I.S. on your computer",
        "Go to Settings → Devices & remote access",
        "Show a pairing code and scan it here",
    ).forEachIndexed { i, text ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(26.dp).background(C.elevated, CircleShape), contentAlignment = Alignment.Center) {
                Txt("${i + 1}", 13.sp, C.text, FontWeight.SemiBold)
            }
            Txt(text, 14.5.sp, C.muted, modifier = Modifier.weight(1f), lineHeight = 20.sp)
        }
    }
}

private val STARTERS = listOf(
    "What can you do for me?",
    "Check how my computer is doing: disk space, memory and updates",
    "Find the most important news of today and sum it up in five lines",
    "Help me plan my week. Ask me what you need to know",
)

/** Nothing was ever asked: first tasks that work right away, one tap each. */
@Composable
fun Starters(vm: IrisViewModel, iris: Agent) = Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    STARTERS.forEachIndexed { i, text ->
        Row(
            Modifier.appearIn(i).fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(Radius.lg)).background(C.surface)
                .press { vm.openAgent(iris.id); vm.send(iris, text) }.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Txt(text, 14.5.sp, C.text, modifier = Modifier.weight(1f), lineHeight = 20.sp)
            Icon(Lucide.ArrowUpRight, C.accentHi, 17.dp)
        }
    }
}

/** The AI isn't connected: agents can't answer, and this phone can't change that. */
@Composable
fun NoAiCard(name: String, modifier: Modifier = Modifier) = Row(
    modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth().background(C.surface, RoundedCornerShape(Radius.lg)).padding(16.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    Icon(Lucide.KeyRound, C.accentHi, 19.dp)
    Column(Modifier.weight(1f)) {
        Txt("One step left on your computer", 14.5.sp, C.text, FontWeight.SemiBold)
        Txt("$name can't answer until an AI is connected. Open I.R.I.S. there and follow the setup.", 13.sp, C.muted, modifier = Modifier.padding(top = 3.dp), lineHeight = 18.sp)
    }
}

/** Asked once on this phone, after it's paired. */
@Composable
fun NotificationsOffer(vm: IrisViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val turnOn = rememberTurnOnPush(vm)
    Column(modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).fillMaxWidth().background(C.surface, RoundedCornerShape(Radius.lg)).padding(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Lucide.Bell, C.accentHi, 19.dp)
            Column(Modifier.weight(1f)) {
                Txt("Know when an agent needs you", 14.5.sp, C.text, FontWeight.SemiBold)
                Txt("Get a notification when work is done or a step waits for your OK.", 13.sp, C.muted, modifier = Modifier.padding(top = 3.dp), lineHeight = 18.sp)
            }
        }
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button("Turn on", turnOn, Modifier.weight(1f))
            Button("Not now", { Push.disable(context) }, Modifier.weight(1f), primary = false)
        }
    }
}
