package dev.amepaper.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.amepaper.data.K
import dev.amepaper.wallpaper.PaletteSync

/**
 * "Match Color palette": recolours the phone from each new home picture through ColorBlendr,
 * because One UI won't rebuild its palette for wallpapers set by apps.
 */
@Composable
fun PaletteCard() {
    val ctx = LocalContext.current
    val on = pref(K.PALETTE_SYNC)
    val seed = pref(K.PALETTE_SEED)
    var installed by remember { mutableStateOf(PaletteSync.installed(ctx)) }
    var setup by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    // check again when coming back from installing it
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) installed = PaletteSync.installed(ctx)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    GroupCard(Modifier.padding(top = 10.dp)) {
        SwitchRow(
            "Match Color palette",
            when {
                !on.value -> "Recolors your phone from each new picture, rain and all. One UI won't do this for " +
                    "wallpaper apps, so Amepaper hands the colors to the free ColorBlendr app."
                !installed -> "Needs ColorBlendr. Tap Set up."
                else -> "On: every new home picture recolors your phone through ColorBlendr, automatically."
            },
            on.value,
        ) { want ->
            on.value = want
            if (want && !installed) setup = true
        }
        if (on.value) {
            RowDivider()
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val c = seed.value
                Box(
                    Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(if (c != 0) Color(c) else MaterialTheme.colorScheme.surfaceVariant)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    if (c != 0) "Last color" else "Nothing sent yet",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { setup = true }) { Text("Set up") }
                FilledTonalButton(
                    enabled = installed && !busy,
                    onClick = {
                        busy = true
                        PaletteSync.matchNow(ctx) { s ->
                            busy = false
                            Toast.makeText(
                                ctx,
                                if (s != null) "Sent to ColorBlendr. If nothing changes, check its Tasker integration switch."
                                else "Couldn't read the home picture",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                ) { Text("Match now") }
            }
        }
    }
    if (setup) PaletteSetupDialog(installed) { setup = false }
}

@Composable
private fun PaletteSetupDialog(installed: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Automatic Color palette") },
        text = {
            Column {
                Text(
                    "Samsung only updates Color palette for wallpapers set in its own settings or Gallery. " +
                        "ColorBlendr (free, open source) can recolor the system, and Amepaper tells it which color " +
                        "to use each time your picture changes. One-time setup:",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                Step(1, if (installed) "ColorBlendr is installed ✓" else "Install ColorBlendr (button below).")
                Step(2, "Open it and finish its setup with Wireless ADB. It pairs with your phone by itself, no computer needed (Shizuku works too).")
                Step(3, "In ColorBlendr: Settings → Advanced → turn on Tasker integration. That lets Amepaper hand it colors.")
                Step(4, "Come back here and tap Match now. After that it's automatic.")
                Spacer(Modifier.height(8.dp))
                Text(
                    "The rain can stay on: static mode isn't needed for this. If colors stop following after a restart, " +
                        "open ColorBlendr once so it can reconnect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (installed) {
                    PaletteSync.openColorBlendr(ctx)
                } else {
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PaletteSync.GET_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                onClose()
            }) { Text(if (installed) "Open ColorBlendr" else "Get ColorBlendr") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

@Composable
private fun Step(n: Int, text: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text("$n.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
