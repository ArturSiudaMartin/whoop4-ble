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
 * Band battery notifications, from each new battery reading of the chosen band (readings arrive with syncs,
 * hourly in the background, and live sessions):
 *  - **low:** once when a fresh reading drops below [LOW_PCT] %, armed again once a reading is back at
 *    [REARM_PCT] % or more;
 *  - **charging:** once when a reading is at least [CHARGE_RISE] points above the previous one (a band only
 *    gains charge on the charger; Bloop doesn't decode a charging flag from the band), armed again when the
 *    level falls;
 *  - **charged:** once when a reading reaches [FULL_PCT] % after charging was seen.
 */
object BatteryAlert {
    const val LOW_PCT = 25.0
    const val REARM_PCT = 30.0
    const val CHARGE_RISE = 2.0
    const val FULL_PCT = 99.0
    private const val MAX_AGE_MS = 6 * 3_600_000L
    private const val CHANNEL = "battery"
    private const val CHANNEL_CHARGE = "battery_charge"
    private const val ID = 3
    private const val ID_CHARGE = 4

    private val _charging = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** The band looked like it was charging at its latest reading (for the Device screen). */
    val charging: kotlinx.coroutines.flow.StateFlow<Boolean> = _charging

    fun check(c: Context, d: DeviceEntity) {
        val app = BloopApplication.from(c)
        val s = app.settings
        if (d.address != s.bandAddress) return
        val pct = d.lastBatteryPct ?: return
        val at = d.lastBatteryAtUtcMs ?: return
        _charging.value = s.batteryCharging
        if (at <= s.batteryAlertLastAt) return
        val prev = s.batteryLastPct.takeIf { it >= 0 }
        s.batteryAlertLastAt = at
        s.batteryLastPct = pct
        val fresh = System.currentTimeMillis() - at <= MAX_AGE_MS

        // Charging, judged from the change since the previous reading.
        if (prev != null) {
            if (pct - prev >= CHARGE_RISE) {
                if (!s.batteryCharging) {
                    s.batteryCharging = true
                    if (fresh && s.batteryChargeAlertEnabled && pct < FULL_PCT)
                        post(c, CHANNEL_CHARGE, "Band charging", ID_CHARGE, "Band is charging: ${"%.0f".format(pct)}%", "Bloop will tell you when it's full.")
                }
            } else if (pct <= prev - 1) {   // a clear drop: off the charger
                s.batteryCharging = false; s.batteryFullAlerted = false
            }
        }
        if (s.batteryCharging && pct >= FULL_PCT && !s.batteryFullAlerted) {
            s.batteryFullAlerted = true; s.batteryCharging = false
            if (fresh && s.batteryChargeAlertEnabled)
                post(c, CHANNEL_CHARGE, "Band charging", ID_CHARGE, "Band fully charged", "You can take it off the charger.")
        }
        _charging.value = s.batteryCharging

        // Low battery.
        if (pct >= REARM_PCT) { s.batteryAlerted = false; return }
        if (pct >= LOW_PCT || s.batteryAlerted || !s.batteryAlertEnabled || !fresh) return
        if (post(c, CHANNEL, "Band battery low", ID, "Band battery low: ${"%.0f".format(pct)}%", "Charge your band soon so it keeps recording.")) {
            s.batteryAlerted = true; app.log.i("battery alert: ${"%.0f".format(pct)}%")
        }
    }

    private fun post(c: Context, channel: String, channelName: String, id: Int, title: String, text: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            BloopApplication.from(c).log.w("battery notification not allowed: $title")
            return false
        }
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(c, id, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(id, Notification.Builder(c, channel)
            .setSmallIcon(R.drawable.ic_stat_bloop).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build())
        BloopApplication.from(c).log.i("battery notification: $title")
        return true
    }
}
