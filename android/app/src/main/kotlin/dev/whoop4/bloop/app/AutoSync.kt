package dev.whoop4.bloop.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Scheduled background sync (plan phase 10): every [INTERVAL_MS] Bloop wakes itself with the same Doze-proof exact
 * alarm as the wake alarm, starts the band foreground service, runs a normal connect → download → disconnect sync,
 * and schedules the next one. A run is skipped when a sync is already running, the band is buzzing, or a sync
 * completed less than [RECENT_MS] ago (e.g. the user just tapped "Sync now").
 */
object AutoSync {
    const val ACTION_FIRE = "dev.whoop4.bloop.AUTO_SYNC"
    const val INTERVAL_MS = 60 * 60_000L
    private const val RECENT_MS = 15 * 60_000L

    private fun pending(c: Context) = PendingIntent.getBroadcast(c, 1, Intent(c, AutoSyncReceiver::class.java).setAction(ACTION_FIRE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /**
     * (Re)schedules or cancels according to Settings. Keeps an already planned time that is still ahead (so opening
     * the app doesn't keep pushing the sync back); [fromNow] plans a full interval from now instead.
     */
    fun reschedule(c: Context, fromNow: Boolean = false) {
        val app = BloopApplication.from(c)
        val s = app.settings
        val am = c.getSystemService(AlarmManager::class.java)
        if (!s.autoSyncEnabled || s.bandAddress == null) {
            am.cancel(pending(c)); s.autoSyncNextAt = 0
            app.log.i("auto sync: off" + if (s.bandAddress == null) " (no band chosen)" else ""); return
        }
        val now = System.currentTimeMillis()
        val planned = s.autoSyncNextAt
        val at = if (!fromNow && planned > now + 5_000 && planned <= now + INTERVAL_MS) planned else now + INTERVAL_MS
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(c))
            s.autoSyncNextAt = at
            app.log.i("auto sync: next at ${Instant.ofEpochMilli(at)}")
        } catch (e: SecurityException) {
            app.log.w("auto sync: exact alarms not allowed: ${e.message}")
        }
    }

    fun fire(c: Context) {
        val app = BloopApplication.from(c)
        reschedule(c, fromNow = true)
        val st = app.band.status.value
        val address = st.address ?: return app.log.w("auto sync: no band selected")
        when {
            st.syncing -> return app.log.i("auto sync: skipped, a sync is already running")
            st.buzzing -> return app.log.i("auto sync: skipped, the band is buzzing")
        }
        app.scope.launch {
            val last = runCatching { app.db.syncRuns().observeLastComplete(address).first()?.endedAtUtcMs }.getOrNull()
            if (last != null && System.currentTimeMillis() - last < RECENT_MS) {
                app.log.i("auto sync: skipped, last complete sync ${(System.currentTimeMillis() - last) / 60_000} min ago"); return@launch
            }
            app.log.i("auto sync: starting")
            BandService.ensureRunning(c)
            app.band.sync(app.settings.readOnlySync, trigger = "scheduled")
        }
    }
}

class AutoSyncReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (intent.action == AutoSync.ACTION_FIRE) {
            // Keep the process alive until the sync has been started (the foreground service then holds it).
            val done = goAsync()
            AutoSync.fire(c)
            BloopApplication.from(c).scope.launch { kotlinx.coroutines.delay(3_000); done.finish() }
        }
    }
}
