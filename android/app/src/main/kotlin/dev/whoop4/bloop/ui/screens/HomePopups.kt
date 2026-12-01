package dev.whoop4.bloop.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.whoop4.bloop.app.BloopApplication
import dev.whoop4.bloop.app.Updater
import dev.whoop4.bloop.ui.theme.BloopColors
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * Pop-ups on the Home screen, one at a time, in this order: the one-off test pop-up (0.6.0), a new app version,
 * then activities Bloop detected on its own.
 */
@Composable
internal fun HomePopups(onOpenSession: (Long) -> Unit) {
    val ctx = LocalContext.current
    val app = remember { BloopApplication.from(ctx) }
    var testShown by remember { mutableStateOf(app.settings.testPopupShown) }
    val update by app.updater.state.collectAsStateWithLifecycle()
    var dismissedVersion by remember { mutableStateOf(app.settings.updatePopupDismissed) }
    val unseen by app.autoWorkouts.unseen.collectAsStateWithLifecycle()

    if (!testShown) {
        Popup(
            title = "Test pop-up",
            text = "If you can read this, Bloop's pop-ups work. From now on they appear here when Bloop detects an activity " +
                "and when a new version is ready. This test is shown only once.",
            confirm = "OK", onConfirm = { app.settings.testPopupShown = true; testShown = true },
        )
        return
    }

    val u = update
    if (u is Updater.State.Available && u.version != dismissedVersion) {
        Popup(
            title = "Update available",
            text = "Bloop ${u.version} is ready (you have ${app.updater.currentVersion}). Your data stays." +
                (if (u.notes.isNotBlank()) "\n\n" + u.notes.take(600) else ""),
            confirm = "Update now",
            onConfirm = {
                if (app.updater.canInstall()) app.scope.launch { app.updater.downloadAndInstall() }
                else app.updater.openInstallPermission(ctx)
            },
            dismiss = "Later", onDismiss = { app.settings.updatePopupDismissed = u.version; dismissedVersion = u.version },
        )
        return
    }

    val first = unseen.lastOrNull() ?: return   // newest first
    val activity by produceState<dev.whoop4.bloop.data.ActivitySessionEntity?>(null, first) { value = app.db.activities().get(first) }
    val a = activity
    if (a == null) {
        // Deleted meanwhile: forget it once the lookup has had a chance to run.
        androidx.compose.runtime.LaunchedEffect(first) { kotlinx.coroutines.delay(500); if (app.db.activities().get(first) == null) app.autoWorkouts.markSeen(listOf(first)) }
        return
    }
    val zone = ZoneId.systemDefault()
    val start = Instant.ofEpochMilli(a.startUtcMs).atZone(zone)
    val end = a.endUtcMs ?: a.startUtcMs
    val more = unseen.size - 1
    Popup(
        title = "Activity detected",
        text = "Bloop recognised an activity: ${dayLabel(start.toLocalDate())}, ${clock(a.startUtcMs)}–${clock(end)} (${elapsed(end - a.startUtcMs)}). " +
            "It's ready to view. Open it to choose what kind of activity it was." +
            (if (more > 0) "\n\n$more more detected." else ""),
        confirm = "View", onConfirm = { app.autoWorkouts.markSeen(listOf(a.id)); onOpenSession(a.id) },
        dismiss = if (more > 0) "Later (all)" else "Later", onDismiss = { app.autoWorkouts.markSeen(unseen) },
    )
}

@Composable
private fun Popup(title: String, text: String, confirm: String, onConfirm: () -> Unit, dismiss: String? = null, onDismiss: (() -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = { /* only the buttons close it, so it can't be missed by a stray tap */ },
        title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Text(text, style = MaterialTheme.typography.bodyMedium) } },
        confirmButton = { TextButton(onConfirm) { Text(confirm, color = BloopColors.Recovery) } },
        dismissButton = if (dismiss != null && onDismiss != null) ({ TextButton(onDismiss) { Text(dismiss) } }) else null,
        containerColor = BloopColors.Surface,
    )
}
