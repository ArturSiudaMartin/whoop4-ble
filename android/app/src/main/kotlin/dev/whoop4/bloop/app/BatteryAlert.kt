package dev.whoop4.bloop.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import dev.whoop4.bloop.MainActivity
import dev.whoop4.bloop.R
import dev.whoop4.bloop.data.DeviceEntity

/**
 * "Charge your band" notification: posted once when a fresh battery reading from the chosen band drops below
 * [LOW_PCT] %, and armed again once a reading is back at [REARM_PCT] % or more (the band was charged).
 * Readings arrive with syncs (hourly in the background) and live sessions.
 */
object BatteryAlert {
    const val LOW_PCT = 25.0
    const val REARM_PCT = 30.0
    private const val MAX_AGE_MS = 6 * 3_600_000L
    private const val CHANNEL = "battery"
    private const val ID = 3

    fun check(c: Context, d: DeviceEntity) {
        val app = BloopApplication.from(c)
        val s = app.settings
        if (d.address != s.bandAddress) return
        val pct = d.lastBatteryPct ?: return
        val at = d.lastBatteryAtUtcMs ?: return
        if (at <= s.batteryAlertLastAt) return
        s.batteryAlertLastAt = at
        if (pct >= REARM_PCT) { s.batteryAlerted = false; return }
        if (pct >= LOW_PCT || s.batteryAlerted || !s.batteryAlertEnabled) return
        if (System.currentTimeMillis() - at > MAX_AGE_MS) return
        if (post(c, pct)) { s.batteryAlerted = true; app.log.i("battery alert: ${"%.0f".format(pct)}%") }
    }

    private fun post(c: Context, pct: Double): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            BloopApplication.from(c).log.w("battery alert: notifications not allowed")
            return false
        }
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Band battery low", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_bloop)
            .setContentTitle("Band battery low: ${"%.0f".format(pct)}%")
            .setContentText("Charge your band soon so it keeps recording.")
            .setContentIntent(open).setAutoCancel(true)
            .build()
        nm.notify(ID, n)
        return true
    }
}
