package dev.whoop4.bloop.app

import android.app.Application
import android.content.Context
import dev.whoop4.bloop.ble.BandManager
import dev.whoop4.bloop.ble.DebugLog
import dev.whoop4.bloop.data.BloopDatabase
import dev.whoop4.bloop.data.DeviceEntity
import dev.whoop4.bloop.data.IngestRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Manual dependency container (plan §3: no Hilt). One instance per process. */
class BloopApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var db: BloopDatabase; private set
    lateinit var ingest: IngestRepository; private set
    lateinit var log: DebugLog; private set
    lateinit var band: BandManager; private set
    lateinit var settings: Settings; private set
    lateinit var analytics: AnalyticsRunner; private set
    lateinit var strava: Strava; private set
    lateinit var updater: Updater; private set
    lateinit var autoWorkouts: AutoWorkouts; private set

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        db = BloopDatabase.create(this)
        ingest = IngestRepository(db)
        log = DebugLog(File(filesDir, "logs/debug.log"))
        log.i("Bloop ${packageManager.getPackageInfo(packageName, 0).versionName} started")
        // A crash would otherwise leave no trace in the shareable log (a sync on 2026-11-20 just stopped).
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { log.w("CRASH in ${t.name}: ${e.stackTraceToString().take(4000)}") }
            previous?.uncaughtException(t, e)
        }
        logLastExit()
        band = BandManager(this, log, scope) { address -> RoomSyncStore(db, ingest, address) }
        analytics = AnalyticsRunner(db, settings, log)
        strava = Strava(settings, log)
        updater = Updater(this, settings, log)
        autoWorkouts = AutoWorkouts(db, settings, analytics, log)

        scope.launch { db.syncRuns().markInterrupted(System.currentTimeMillis()).takeIf { it > 0 }?.let { log.w("$it interrupted sync run(s) marked PARTIAL") } }
        // Live measurements are stored as they arrive.
        scope.launch {
            band.heartRate.collect { m ->
                val a = band.status.value.address ?: return@collect
                runCatching { ingest.ingestLive(a, m, System.currentTimeMillis()) }.onFailure { log.w("storing live HR failed: ${it.message}") }
            }
        }
        // Low-battery notification, from each new battery reading.
        scope.launch {
            db.devices().observeAll().collect { list ->
                list.forEach { d -> runCatching { BatteryAlert.check(this@BloopApplication, d) }.onFailure { log.w("battery alert failed: ${it.message}") } }
            }
        }
        settings.bandAddress?.let { band.selectBand(it, settings.bandName) }
        scheduleAnalytics()
        WakeAlarm.reschedule(this)
        AutoSync.reschedule(this)
    }

    /** Why the previous process ended (killed by the system, crash, user swipe…), from Android 11 on. */
    private fun logLastExit() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        runCatching {
            val am = getSystemService(android.app.ActivityManager::class.java)
            am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull()?.let { x ->
                log.i("previous exit: reason=${exitReason(x.reason)} importance=${x.importance} at=${java.time.Instant.ofEpochMilli(x.timestamp)} ${x.description ?: ""}")
            }
        }
    }

    private fun exitReason(r: Int) = when (r) {
        android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
        android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        android.app.ApplicationExitInfo.REASON_OTHER -> "OTHER"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED (force stop / swipe away)"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        android.app.ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        else -> "code $r"
    }

    /** Metrics are recomputed on start (recent days, or everything once) and after every sync, from the run's earliest record. */
    private fun scheduleAnalytics() {
        scope.launch {
            val a = band.status.value.address ?: return@launch
            val now = System.currentTimeMillis()
            val from = if (settings.analyticsBackfilled) now - 2 * DAY_MS
                else db.samples().earliest(a, dev.whoop4.bloop.data.SampleSource.HISTORICAL) ?: return@launch
            analytics.recompute(a, from)
            settings.analyticsBackfilled = true
            detectWorkouts(a, now - 2 * DAY_MS)
        }
        scope.launch {
            var wasSyncing = false
            var wasLive = false
            band.status.collect { s ->
                if (wasLive && !s.liveRequested) recomputeToday()   // a live workout counts right away
                wasLive = s.liveRequested
                if (wasSyncing && !s.syncing) {
                    val a = s.address
                    val run = s.sync?.runId?.takeIf { it > 0 }
                    if (a != null && run != null) launch {
                        val from = db.samples().earliestInRun(run) ?: return@launch
                        analytics.recompute(a, from)
                        settings.analyticsBackfilled = true
                        detectWorkouts(a, from)
                    }
                }
                wasSyncing = s.syncing
            }
        }
    }

    /** Recompute today (Strain screen refresh, end of a live session). */
    fun recomputeToday() {
        scope.launch {
            val a = band.status.value.address ?: return@launch
            val midnight = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            analytics.recompute(a, midnight)
            detectWorkouts(a, midnight)
        }
    }

    private suspend fun detectWorkouts(device: String, from: Long) =
        runCatching { autoWorkouts.detect(device, from) }.onFailure { log.w("auto-detect failed: ${it.javaClass.simpleName}: ${it.message}") }

    /** Recompute from the day containing [fromUtcMs] (e.g. after an activity was added, retyped or deleted). */
    fun recomputeFrom(fromUtcMs: Long) {
        scope.launch {
            val a = band.status.value.address ?: return@launch
            analytics.recompute(a, fromUtcMs)
        }
    }

    /** Recompute everything (e.g. after the profile changed). */
    fun recomputeAll() {
        scope.launch {
            val a = band.status.value.address ?: return@launch
            analytics.recompute(a, db.samples().earliest(a, dev.whoop4.bloop.data.SampleSource.HISTORICAL) ?: return@launch)
        }
    }

    fun chooseBand(address: String, name: String?) {
        settings.bandAddress = address; settings.bandName = name
        band.selectBand(address, name)
        AutoSync.reschedule(this)
        scope.launch {
            val now = System.currentTimeMillis()
            val d = db.devices().get(address)
            db.devices().upsert(d?.copy(name = name ?: d.name, lastSeenUtcMs = now) ?: DeviceEntity(address, name, now, firstSeenUtcMs = now))
        }
    }

    companion object {
        const val DAY_MS = 86_400_000L
        fun from(c: Context) = c.applicationContext as BloopApplication
    }
}

/** Change to recompute every stored day once on the next start (0.4.6: clears rows 0.4.5 left next to the new strain). */
private val ANALYTICS_VERSION = dev.whoop4.bloop.analytics.Strain.METHOD + "+day-replace"

class Settings(c: Context) {
    private val p = c.getSharedPreferences("bloop", Context.MODE_PRIVATE)
    var bandAddress: String?
        get() = p.getString("bandAddress", null)
        set(v) = p.edit().putString("bandAddress", v).apply()
    var bandName: String?
        get() = p.getString("bandName", null)
        set(v) = p.edit().putString("bandName", v).apply()
    /** Read-only sync: download without ACKing, so nothing is freed on the band. Default off (plan D3). */
    var readOnlySync: Boolean
        get() = p.getBoolean("readOnlySync", false)
        set(v) = p.edit().putBoolean("readOnlySync", v).apply()
    /** For the Tanaka maximum-HR formula; null = not set (maximum HR is then estimated from data). */
    var age: Int?
        get() = p.getInt("age", -1).takeIf { it > 0 }
        set(v) = p.edit().putInt("age", v ?: -1).apply()
    /** Maximum heart rate entered by the user (bpm); overrides the age formula and the estimate. */
    var maxHr: Int?
        get() = p.getInt("maxHr", -1).takeIf { it > 0 }
        set(v) = p.edit().putInt("maxHr", v ?: -1).apply()
    /** Resting heart rate entered by the user (bpm); overrides the value measured at night. */
    var restingHr: Int?
        get() = p.getInt("restingHr", -1).takeIf { it > 0 }
        set(v) = p.edit().putInt("restingHr", v ?: -1).apply()
    /** Custom zone lower bounds in bpm for zones 1..5 (ascending), or null for % of max HR. */
    var zoneBounds: List<Int>?
        get() = p.getString("zoneBounds", null)?.split(",")?.mapNotNull { it.trim().toIntOrNull() }?.takeIf { it.size == 5 && it.zipWithNext().all { (a, b) -> a < b } }
        set(v) = p.edit().putString("zoneBounds", v?.joinToString(",")).apply()

    /** Sleep need for sleep performance; 8 h unless the user changes it. */
    var sleepNeedHours: Double
        get() = p.getFloat("sleepNeedHours", 8f).toDouble()
        set(v) = p.edit().putFloat("sleepNeedHours", v.toFloat()).apply()
    /** Sync in the background every hour (AutoSync). On unless the user turns it off. */
    var autoSyncEnabled: Boolean
        get() = p.getBoolean("autoSyncEnabled", true)
        set(v) = p.edit().putBoolean("autoSyncEnabled", v).apply()
    /** When the next scheduled sync is planned (epoch ms), 0 = none. */
    var autoSyncNextAt: Long
        get() = p.getLong("autoSyncNextAt", 0)
        set(v) = p.edit().putLong("autoSyncNextAt", v).apply()
    /** Notify when the band's battery drops below 25 % (BatteryAlert). On unless the user turns it off. */
    var batteryAlertEnabled: Boolean
        get() = p.getBoolean("batteryAlertEnabled", true)
        set(v) = p.edit().putBoolean("batteryAlertEnabled", v).apply()
    /** The low-battery notification was posted and the band hasn't been charged since. */
    var batteryAlerted: Boolean
        get() = p.getBoolean("batteryAlerted", false)
        set(v) = p.edit().putBoolean("batteryAlerted", v).apply()
    /** Time of the newest battery reading already checked (epoch ms). */
    var batteryAlertLastAt: Long
        get() = p.getLong("batteryAlertLastAt", 0)
        set(v) = p.edit().putLong("batteryAlertLastAt", v).apply()
    /** Notify when the band starts charging and when it's full (BatteryAlert). On by default. */
    var batteryChargeAlertEnabled: Boolean
        get() = p.getBoolean("batteryChargeAlertEnabled", true)
        set(v) = p.edit().putBoolean("batteryChargeAlertEnabled", v).apply()
    /** Previous battery reading (%), to see the level rise on the charger. */
    var batteryLastPct: Double
        get() = p.getFloat("batteryLastPct", -1f).toDouble()
        set(v) = p.edit().putFloat("batteryLastPct", v.toFloat()).apply()
    var batteryCharging: Boolean
        get() = p.getBoolean("batteryCharging", false)
        set(v) = p.edit().putBoolean("batteryCharging", v).apply()
    var batteryFullAlerted: Boolean
        get() = p.getBoolean("batteryFullAlerted", false)
        set(v) = p.edit().putBoolean("batteryFullAlerted", v).apply()
    var alarmEnabled: Boolean
        get() = p.getBoolean("alarmEnabled", false)
        set(v) = p.edit().putBoolean("alarmEnabled", v).apply()
    /** Wake alarm time as minutes after midnight (local), or null if never set. */
    var alarmMinutes: Int?
        get() = p.getInt("alarmMinutes", -1).takeIf { it >= 0 }
        set(v) = p.edit().putInt("alarmMinutes", v ?: -1).apply()
    /**
     * Alarm time per weekday (index 0 = Monday) in minutes after midnight, null = no alarm that day. Before 0.4.2 there
     * was one daily time ([alarmMinutes]); it becomes the time for every day.
     */
    var alarmDays: List<Int?>
        get() = p.getString("alarmDays", null)?.split(",")?.map { it.toIntOrNull() }?.takeIf { it.size == 7 }
            ?: List(7) { alarmMinutes }
        set(v) = p.edit().putString("alarmDays", v.joinToString(",") { it?.toString().orEmpty() }).apply()
    /** The running activity session started Live, so ending the session stops Live too. */
    var sessionStartedLive: Boolean
        get() = p.getBoolean("sessionStartedLive", false)
        set(v) = p.edit().putBoolean("sessionStartedLive", v).apply()
    // Strava: the user's own API application, and the tokens from signing in (kept only on this phone).
    var stravaClientId: String?
        get() = p.getString("stravaClientId", null)
        set(v) = p.edit().putString("stravaClientId", v).apply()
    var stravaClientSecret: String?
        get() = p.getString("stravaClientSecret", null)
        set(v) = p.edit().putString("stravaClientSecret", v).apply()
    var stravaAccessToken: String?
        get() = p.getString("stravaAccessToken", null)
        set(v) = p.edit().putString("stravaAccessToken", v).apply()
    var stravaRefreshToken: String?
        get() = p.getString("stravaRefreshToken", null)
        set(v) = p.edit().putString("stravaRefreshToken", v).apply()
    var stravaAthlete: String?
        get() = p.getString("stravaAthlete", null)
        set(v) = p.edit().putString("stravaAthlete", v).apply()
    var stravaExpiresAt: Long
        get() = p.getLong("stravaExpiresAt", 0)
        set(v) = p.edit().putLong("stravaExpiresAt", v).apply()
    /** Strava activity ID a session was uploaded as, or null. */
    fun stravaActivity(sessionId: Long): Long? = p.getLong("strava_$sessionId", 0).takeIf { it > 0 }
    fun setStravaActivity(sessionId: Long, activityId: Long?) = p.edit().putLong("strava_$sessionId", activityId ?: 0).apply()
    /** Detected activities not yet announced by the Home pop-up. */
    var unseenAutoActivities: List<Long>
        get() = p.getString("unseenAuto", "")!!.split(",").mapNotNull { it.toLongOrNull() }
        set(v) = p.edit().putString("unseenAuto", v.distinct().joinToString(",")).apply()
    /** Detected activities the user deleted (start..end), so they aren't detected again. */
    var rejectedAutoActivities: List<Pair<Long, Long>>
        get() = p.getString("rejectedAuto", "")!!.split(",").mapNotNull { r ->
            r.split("-").takeIf { it.size == 2 }?.let { (a, b) -> a.toLongOrNull()?.let { x -> b.toLongOrNull()?.let { y -> x to y } } }
        }
        set(v) = p.edit().putString("rejectedAuto", v.joinToString(",") { "${it.first}-${it.second}" }).apply()
    /** Workouts are detected only after this time (set a week back on the first run). */
    var autoDetectSince: Long?
        get() = p.getLong("autoDetectSince", 0).takeIf { it > 0 }
        set(v) = p.edit().putLong("autoDetectSince", v ?: 0).apply()
    /** The one-off test pop-up (0.6.0) was shown. */
    var testPopupShown: Boolean
        get() = p.getBoolean("testPopupShown", false)
        set(v) = p.edit().putBoolean("testPopupShown", v).apply()
    /** Version whose update pop-up the user closed with "Later" (it then shows again only for a newer one). */
    var updatePopupDismissed: String?
        get() = p.getString("updatePopupDismissed", null)
        set(v) = p.edit().putString("updatePopupDismissed", v).apply()
    /** When Bloop last asked GitHub for a newer release (epoch ms). */
    var updateLastCheck: Long
        get() = p.getLong("updateLastCheck", 0)
        set(v) = p.edit().putLong("updateLastCheck", v).apply()
    var analyticsBackfilled: Boolean
        // Tied to the analytics version, so a new model recomputes all stored days once.
        get() = p.getString("analyticsBackfilledFor", null) == ANALYTICS_VERSION
        set(v) = p.edit().putString("analyticsBackfilledFor", if (v) ANALYTICS_VERSION else null).apply()
}
