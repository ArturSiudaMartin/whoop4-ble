package dev.whoop4.bloop.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxHeight
import dev.whoop4.bloop.app.BandService
import dev.whoop4.bloop.app.WakeAlarm
import dev.whoop4.bloop.data.SampleSource
import kotlinx.coroutines.launch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.whoop4.bloop.analytics.Recovery as RecoveryModel
import dev.whoop4.bloop.analytics.HrPoint
import dev.whoop4.bloop.analytics.SleepConsistency
import dev.whoop4.bloop.analytics.SleepDebt
import dev.whoop4.bloop.app.BloopApplication
import dev.whoop4.bloop.app.MetricKeys
import dev.whoop4.bloop.data.MetricKind
import dev.whoop4.bloop.data.MetricValueEntity
import dev.whoop4.bloop.ui.theme.BloopColors
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/*
 * Phase 8/9 dashboards. Every number comes from metric_value rows written by AnalyticsRunner; a metric
 * without a row shows "—" and the reason. Computed values carry a small "estimate" or "derived" tag.
 */

/** All stored metrics for the last [days] days, grouped by local date (newest first). */
@Composable
private fun rememberDays(days: Long = 30): List<Pair<LocalDate, Map<String, MetricValueEntity>>> {
    val app = BloopApplication.from(LocalContext.current)
    val address = app.band.status.collectAsState().value.address
    val zone = ZoneId.systemDefault()
    val since = remember(days) { LocalDate.now(zone).minusDays(days).atStartOfDay(zone).toInstant().toEpochMilli() }
    val flow = remember(address) { address?.let { app.db.metrics().observeSince(it, since) } ?: flowOf(emptyList()) }
    val rows by flow.collectAsState(initial = emptyList())
    return rows.groupBy { Instant.ofEpochMilli(it.periodStartUtcMs).atZone(zone).toLocalDate() }
        .mapValues { (_, v) -> v.sortedBy { it.computedAtUtcMs }.associateBy { it.key } }   // newest wins if a stale row is left
        .toList().sortedByDescending { it.first }
}

private fun nightsWithBaseline(days: List<Pair<LocalDate, Map<String, MetricValueEntity>>>) =
    days.count { it.second.containsKey(MetricKeys.HRV_LN_RMSSD) && it.second.containsKey(MetricKeys.RHR) }

@Composable
fun HomeScreen(onOpenSession: (Long) -> Unit = {}) {
    val days = rememberDays()
    val today = days.firstOrNull()?.takeIf { it.first == LocalDate.now() }?.second.orEmpty()
    HomePopups(onOpenSession)
    Page {
        UpdateCard(onlyWhenAvailable = true)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            RingTile("Recovery", recoveryColor(today[MetricKeys.RECOVERY]?.value), today[MetricKeys.RECOVERY]?.let { it.value / 100 }, today[MetricKeys.RECOVERY]?.let { "%.0f%%".format(it.value) }, Modifier.weight(1f))
            RingTile("Strain", BloopColors.Caution, today[MetricKeys.STRAIN]?.let { it.value / 21 }, today[MetricKeys.STRAIN]?.let { "%.1f".format(it.value) }, Modifier.weight(1f))
            RingTile("Sleep", BloopColors.Sleep, today[MetricKeys.SLEEP_PERFORMANCE]?.value, today[MetricKeys.SLEEP_PERFORMANCE]?.let { "%.0f%%".format(it.value * 100) }, Modifier.weight(1f))
        }
        if (days.isEmpty()) {
            InfoCard("No data yet", "Sync your band on the Device screen (sliders icon, top right). Sleep, HRV and resting heart rate appear after a synced night; recovery after ${RecoveryModel.MIN_NIGHTS} nights.")
        } else {
            CardBox(Modifier.fillMaxWidth()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Last night", style = MaterialTheme.typography.titleMedium)
                    MetricRow("Asleep", today[MetricKeys.SLEEP_ASLEEP_MS]) { fmtDuration(it) }
                    MetricRow("HRV (RMSSD)", today[MetricKeys.HRV_RMSSD]) { "%.0f ms".format(it) }
                    MetricRow("Resting heart rate", today[MetricKeys.RHR]) { "%.0f bpm".format(it) }
                    MetricRow("Average heart rate today", today[MetricKeys.HR_AVG]) { "%.0f bpm".format(it) }
                }
            }
            if (today[MetricKeys.RECOVERY] == null) CalibratingNote(nightsWithBaseline(days))
        }
        InfoCard("About these numbers", "Measured: heart rate and RR from the band. Derived: fixed formulas on that data (HRV, resting HR). " +
            "Estimate: inferred by Bloop's models (sleep, strain, recovery). Strain uses Bloop's own 0–21 scale.")
    }
}

@Composable
fun RecoveryScreen() {
    val days = rememberDays()
    val pick = rememberPickedDay()
    val day = pick.day
    val today = days.firstOrNull { it.first == day }?.second.orEmpty()
    val baseline = days.filter { it.first < day }.take(RecoveryModel.BASELINE_DAYS)
    Page(pick.scroll) {
        pick.Banner()
        val rec = today[MetricKeys.RECOVERY]?.value
        BigRing("Recovery", recoveryColor(rec), rec?.let { it / 100 }, rec?.let { "%.0f%%".format(it) })
        rec?.let { Text(recoveryMeaning(it), color = recoveryColor(it), style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        if (today[MetricKeys.RECOVERY] == null && pick.isToday) CalibratingNote(nightsWithBaseline(days))
        CardBox(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MetricRow("HRV (RMSSD)", today[MetricKeys.HRV_RMSSD]) { "%.0f ms".format(it) }
                Baseline("28-day average", baseline.mapNotNull { it.second[MetricKeys.HRV_RMSSD]?.value }) { "%.0f ms".format(it) }
                MetricRow("Resting heart rate", today[MetricKeys.RHR]) { "%.0f bpm".format(it) }
                Baseline("28-day average", baseline.mapNotNull { it.second[MetricKeys.RHR]?.value }) { "%.0f bpm".format(it) }
                MetricRow("Sleep performance", today[MetricKeys.SLEEP_PERFORMANCE]) { "%.0f%%".format(it * 100) }
            }
        }
        History("Recovery, last 14 days", days.take(14), MetricKeys.RECOVERY, BloopColors.Recovery, 100.0, colorOf = ::recoveryColor,
            selected = pick.picked, onPick = pick::open) { "%.0f%%".format(it) }
        History("HRV, last 14 days", days.take(14), MetricKeys.HRV_RMSSD, BloopColors.Recovery, null, selected = pick.picked, onPick = pick::open) { "%.0f ms".format(it) }
        InfoCard("How recovery works", "Last night's HRV (ln RMSSD) and resting heart rate as z-scores against your previous 28 days, plus sleep performance, " +
            "mapped to 1–99 %. 50 % is a typical night for you. Shown once ${RecoveryModel.MIN_NIGHTS} nights have HRV and resting HR.")
    }
}

@Composable
fun SleepScreen() {
    val days = rememberDays()
    val pick = rememberPickedDay()
    val today = days.firstOrNull { it.first == pick.day }?.second.orEmpty()
    Page(pick.scroll) {
        pick.Banner()
        BigRing("Sleep performance", BloopColors.Sleep, today[MetricKeys.SLEEP_PERFORMANCE]?.value, today[MetricKeys.SLEEP_PERFORMANCE]?.let { "%.0f%%".format(it.value * 100) })
        if (pick.isToday) LastNightData(today[MetricKeys.SLEEP_END]?.value?.toLong())
        SleepHeartRateCard(today[MetricKeys.SLEEP_START]?.value?.toLong(), today[MetricKeys.SLEEP_END]?.value?.toLong())
        CardBox(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MetricRow("Asleep", today[MetricKeys.SLEEP_ASLEEP_MS]) { fmtDuration(it) }
                MetricRow("Awake during the night", today[MetricKeys.SLEEP_AWAKE_MS]) { fmtDuration(it) }
                MetricRow("Fell asleep", today[MetricKeys.SLEEP_START]) { fmtClock(it) }
                MetricRow("Woke up", today[MetricKeys.SLEEP_END]) { fmtClock(it) }
                val asleep = today[MetricKeys.SLEEP_ASLEEP_MS]?.value; val awake = today[MetricKeys.SLEEP_AWAKE_MS]?.value
                Row2("Efficiency", if (asleep != null && awake != null && asleep + awake > 0) "%.0f%%".format(100 * asleep / (asleep + awake)) else "—")
            }
        }
        SleepDebtCard(days, pick)
        ConsistencyCard(days, pick)
        if (pick.isToday) WakeAlarmCard()
        History("Time asleep, last 14 nights", days.take(14), MetricKeys.SLEEP_ASLEEP_MS, BloopColors.Sleep, 10 * 3_600_000.0,
            selected = pick.picked, onPick = pick::open) { fmtDuration(it) }
        InfoCard("How sleep debt works", "Each night you sleep less than your sleep need (Device → Profile) adds the difference to your debt, " +
            "and each night you sleep more pays it back. Debt never drops below zero: extra sleep can't be saved up for later. Only the last " +
            "${SleepDebt.WINDOW_NIGHTS} nights count, and nights without data change nothing. The need for your next sleep is your normal need plus the debt.")
        InfoCard("How sleep consistency works", "Like WHOOP's: how likely you are to be asleep (or awake) at the same time as the day before, " +
            "over the last ${SleepConsistency.WINDOW_DAYS} days. Each minute of a day is compared with the same minute 24 hours earlier, and the share that " +
            "match is put on the Sleep Regularity Index scale: same bedtime and wake time every day = 100 %, random sleep times = 0 %. " +
            "85 %+ is optimal, 70–84 % sufficient, under 70 % poor. Only back-to-back nights are compared.")
        InfoCard("How sleep is detected", "From wrist motion (arm-angle method of van Hees et al.): the longest quiet period between 18:00 and 14:00, " +
            "with asleep vs awake from 5-minute stillness. Times with the band off your wrist are never counted as sleep. Sleep stages are not estimated: " +
            "a wrist band can't tell them apart reliably.")
    }
}

@Composable
fun StrainScreen() {
    val app = BloopApplication.from(LocalContext.current)
    val days = rememberDays()
    val pick = rememberPickedDay()
    val today = days.firstOrNull { it.first == pick.day }?.second.orEmpty()
    val dayWord = if (pick.isToday) "today" else "that day"
    val maxBpm = today[MetricKeys.ZONE_MAX]?.value
    val restBpm = today[MetricKeys.ZONE_REST]?.value
    val custom = app.settings.zoneBounds
    Page(pick.scroll) {
        pick.Banner(dayLabel = true)
        BigRing("Strain", BloopColors.Caution, today[MetricKeys.STRAIN]?.let { it.value / 21 }, today[MetricKeys.STRAIN]?.let { "%.1f".format(it.value) })
        if (today[MetricKeys.STRAIN] == null) Text(
            "Strain needs a resting heart rate (one synced night) and either your age (Device screen → Profile) or 3 days of data.",
            color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium,
        )
        CardBox(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Time in heart-rate zones $dayWord", style = MaterialTheme.typography.titleMedium)
                val zoneColors = listOf(BloopColors.Muted, BloopColors.Sleep, BloopColors.Recovery, BloopColors.Caution, BloopColors.Strain)
                val mins = (1..5).map { today[MetricKeys.zoneMinutes(it)]?.value }
                val top = mins.filterNotNull().maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
                for (z in 1..5) {
                    if (custom != null) {
                        ZoneBar("Zone $z", if (z < 5) "${custom[z - 1]}–${custom[z] - 1} bpm" else "${custom[4]}+ bpm", mins[z - 1], top, zoneColors[z - 1])
                        continue
                    }
                    val lo = maxBpm?.let { "%.0f".format(it * dev.whoop4.bloop.analytics.Zones.lowerFraction(z)) }
                    val hi = maxBpm?.let { if (z == 5) "max" else "%.0f".format(it * dev.whoop4.bloop.analytics.Zones.lowerFraction(z + 1) - 1) }
                    ZoneBar("Zone $z", if (lo != null) "$lo–$hi bpm" else "${40 + 10 * z}–${50 + 10 * z} % max", mins[z - 1], top, zoneColors[z - 1])
                }
                val inZones = mins.filterNotNull().sum()
                if (today[MetricKeys.STRAIN_DATA_MIN] != null) Row2("Total in zones 1–5", fmtMinutes(inZones))
            }
        }
        CardBox(Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (pick.isToday) "Today's data" else "That day's data", style = MaterialTheme.typography.titleMedium)
                Row2("Heart rate recorded", today[MetricKeys.STRAIN_DATA_MIN]?.let { fmtMinutes(it.value) } ?: "—")
                today[MetricKeys.STRAIN_LIVE_MIN]?.takeIf { it.value >= 1 }?.let { Row2("   of which from live readings", fmtMinutes(it.value)) }
                Row2("Latest reading", today[MetricKeys.STRAIN_LAST_MS]?.let { fmtClock(it.value) } ?: "—")
                Row2("Max heart rate used", maxBpm?.let { "%.0f bpm".format(it) } ?: "—")
                today[MetricKeys.ZONE_MAX]?.method?.takeIf { it.isNotEmpty() }?.let { Row2("", it, BloopColors.Muted) }
                Row2("Resting heart rate used", restBpm?.let { "%.0f bpm".format(it) } ?: "—")
                today[MetricKeys.ZONE_REST]?.method?.takeIf { it.isNotEmpty() }?.let { Row2("", restSource(it), BloopColors.Muted) }
                if (custom != null && (maxBpm != null || restBpm != null)) Text("Your custom zones are on, so these don't change the zones or strain.",
                    color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
                if (maxBpm == null || restBpm == null) Text("Not known yet: enter them on the Device screen → Profile, or set your age and sync a night.",
                    color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
                MetricRow("Average heart rate", today[MetricKeys.HR_AVG]) { "%.0f bpm".format(it) }
                MetricRow("TRIMP (Banister)", today[MetricKeys.TRIMP]) { "%.0f".format(it) }
                Text("Minutes only count once the band's data is on the phone: sync after a workout (or record it with Go live). " +
                    "If strain looks off, check the max and resting heart rate used above.",
                    color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
                if (pick.isToday) SecondaryButton("Recalculate today", Modifier.fillMaxWidth()) { app.recomputeToday() }
            }
        }
        History("Strain, last 14 days", days.take(14), MetricKeys.STRAIN, BloopColors.Caution, 21.0,
            selected = pick.picked, onPick = pick::open) { "%.1f".format(it) }
        InfoCard("How strain works", "Every second of the day is weighted by how hard your heart works: heart-rate reserve, " +
            "(HR − resting) / (max − resting), with Banister's TRIMP weighting, so a minute near max counts about 7× a brisk walk and " +
            "sitting adds nothing. The total is mapped to 0–21 on a curve tuned to read like WHOOP's day strain: an ordinary day ≈ 6, " +
            "plus an easy hour's run ≈ 13, a long hard day 18+. " + (if (app.settings.zoneBounds != null) "Your custom zones change the time in zones shown above, not the score. " else "") +
            "An accurate max heart rate matters most: set it on the Device screen → Profile if you know it.")
    }
}

private fun restSource(method: String) = when (method) {
    "median-7-nights" -> "median of your last 7 nights"
    else -> method
}

internal fun fmtMinutes(m: Double): String {
    val t = m.toLong()
    return if (t < 60) "$t min" else "%dh %02dm".format(t / 60, t % 60)
}

// ------------------------------------------------------------------ last night's data + wake alarm

/**
 * How much of last night (18:00 yesterday to 14:00 today) is on the phone: one bar per hour, the newest
 * downloaded record, and a warning while the night is still being downloaded, so a short sleep caused by a
 * partial sync is never mistaken for a short night.
 */
@Composable
private fun LastNightData(sleepEndMs: Long?) {
    val app = BloopApplication.from(LocalContext.current)
    val address = app.band.status.collectAsState().value.address ?: return
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val from = today.minusDays(1).atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
    val to = today.atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
    val latestFlow = remember(address) { app.db.samples().observeLatest(address, SampleSource.HISTORICAL) }
    val latest by latestFlow.collectAsState(initial = null)
    val counts by produceState(emptyMap<Long, Int>(), address, latest) {
        value = app.db.samples().hourlyCounts(address, SampleSource.HISTORICAL, from, to).associate { it.hour to it.n }
    }
    val reason = app.analytics.sleepReasons.collectAsState().value[today]

    CardBox(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Last night's band data", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth().height(36.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
                var h = from / 3_600_000
                while (h < to / 3_600_000) {
                    val f = ((counts[h] ?: 0) / 3600f).coerceIn(0f, 1f)
                    Box(Modifier.weight(1f).height(36.dp).background(BloopColors.SurfaceHigh, RoundedCornerShape(2.dp)), contentAlignment = Alignment.BottomCenter) {
                        if (f > 0) Box(Modifier.fillMaxWidth().fillMaxHeight(f.coerceAtLeast(0.05f)).background(BloopColors.Sleep, RoundedCornerShape(2.dp)))
                    }
                    h++
                }
            }
            Row(Modifier.fillMaxWidth()) {
                Text("18:00", color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                Text("14:00", color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
            }
            Text("Downloaded up to " + (latest?.let { fmtClockDay(it) } ?: "-") + ". Each bar is one hour of records.",
                color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
            val l = latest
            val incomplete = l == null || (l < to && (sleepEndMs == null || l - sleepEndMs < 30 * 60_000L))
            if (incomplete && (l ?: 0) < System.currentTimeMillis() - 30 * 60_000L) Text(
                "Last night is not fully downloaded yet, so sleep may be missing or too short. Run Sync now on the Device screen " +
                    "and let it finish: the band sends its oldest records first.",
                color = BloopColors.Caution, style = MaterialTheme.typography.bodyMedium,
            )
            reason?.let { Text("No sleep found: $it.", color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

/** Heart rate over last night's sleep (band data, live readings filling gaps), with awake periods shaded. */
@Composable
private fun SleepHeartRateCard(startMs: Long?, endMs: Long?) {
    val app = BloopApplication.from(LocalContext.current)
    val address = app.band.status.collectAsState().value.address ?: return
    if (startMs == null || endMs == null || endMs <= startMs) return
    val sessionsFlow = remember(address) { app.db.sleep().observeRecent(address, 20) }
    val sessions by sessionsFlow.collectAsState(initial = emptyList())
    val session = sessions.firstOrNull { it.startUtcMs == startMs } ?: sessions.firstOrNull { it.endUtcMs > startMs && it.startUtcMs < endMs }
    val data by produceState<Pair<List<HrPoint>, List<Pair<Long, Long>>>?>(null, address, startMs, endMs, session?.id) {
        val hr = app.analytics.heartRate(address, startMs, endMs)
        val wake = session?.let { s -> app.db.sleep().stages(s.id).filter { it.stage == "WAKE" }.map { it.startUtcMs to it.endUtcMs } }.orEmpty()
        value = hr to wake
    }
    CardBox(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Heart rate during sleep", style = MaterialTheme.typography.titleMedium)
            val d = data
            when {
                d == null -> Text("Loading…", color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
                d.first.isEmpty() -> Text("No heart rate for this sleep on the phone.", color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
                else -> {
                    val (hr, wake) = d
                    // lowest / highest of 1-minute averages, so a single noisy reading doesn't set them
                    val perMinute = remember(hr) { hr.groupBy { it.tsMs / 60_000 }.values.map { m -> m.sumOf { it.hr }.toDouble() / m.size } }
                    val avg = hr.sumOf { it.hr }.toDouble() / hr.size
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        StatTile("Average", "%.0f".format(avg), Modifier.weight(1f))
                        StatTile("Lowest", "%.0f".format(perMinute.min()), Modifier.weight(1f))
                        StatTile("Highest", "%.0f".format(perMinute.max()), Modifier.weight(1f))
                    }
                    HrChart(hr, startMs, endMs, avg, null, null, shade = wake)
                    Text("Shaded: awake. Dashed line: average. Gaps: no data. Touch and hold (or tap) the chart to read the time and heart rate.",
                        color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WakeAlarmCard() {
    val ctx = LocalContext.current
    val app = BloopApplication.from(ctx)
    val s = app.band.status.collectAsState().value
    var enabled by remember { mutableStateOf(app.settings.alarmEnabled) }
    var days by remember { mutableStateOf(app.settings.alarmDays) }
    var lastTime by remember { mutableStateOf(days.firstNotNullOfOrNull { it } ?: app.settings.alarmMinutes ?: (7 * 60)) }
    var picking by remember { mutableStateOf<Int?>(null) }   // weekday index being edited
    var next by remember { mutableStateOf(WakeAlarm.next(ctx)) }
    fun save() {
        app.settings.alarmEnabled = enabled; app.settings.alarmDays = days
        WakeAlarm.reschedule(ctx)
        next = WakeAlarm.next(ctx)
    }
    val locale = java.util.Locale.getDefault()
    val names = java.time.DayOfWeek.entries.map { it.getDisplayName(java.time.format.TextStyle.FULL, locale) }
    val short = java.time.DayOfWeek.entries.map { it.getDisplayName(java.time.format.TextStyle.SHORT, locale).take(2) }
    fun hm(m: Int) = "%02d:%02d".format(m / 60, m % 60)

    CardBox(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Wake alarm", style = MaterialTheme.typography.titleMedium)
                    Text(next?.let { "Next buzz: " + it.format(DateTimeFormatter.ofPattern("EEEE HH:mm")) }
                        ?: if (enabled) "Choose at least one day" else "Off",
                        color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
                }
                Switch(enabled, onCheckedChange = { enabled = it; save() }, enabled = s.address != null,
                    colors = SwitchDefaults.colors(checkedTrackColor = BloopColors.Sleep))
            }
            // one toggle per weekday
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (d in 0 until 7) {
                    val on = days[d] != null
                    Box(
                        Modifier.size(40.dp)
                            .background(if (on) BloopColors.Sleep else BloopColors.SurfaceHigh, androidx.compose.foundation.shape.CircleShape)
                            .clickable {
                                days = days.toMutableList().also { it[d] = if (on) null else lastTime }
                                if (!on) enabled = true
                                save()
                            },
                        contentAlignment = Alignment.Center,
                    ) { Text(short[d], color = if (on) BloopColors.Background else BloopColors.Muted, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            // the time for each chosen day; tap to change it
            for (d in 0 until 7) {
                val m = days[d] ?: continue
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(names[d], modifier = Modifier.weight(1f), color = if (enabled) BloopColors.OnSurface else BloopColors.Muted)
                    TextButton({ picking = d }) {
                        Text(hm(m), style = MaterialTheme.typography.headlineMedium, color = if (enabled) BloopColors.OnSurface else BloopColors.Muted)
                    }
                }
            }
            if (days.all { it == null }) Text("Tap the days you want the band to wake you, then tap a time to change it.",
                color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(if (s.buzzing) "Buzzing…" else "Test buzz", Modifier.weight(1f), enabled = s.address != null && !s.buzzing) {
                    BandService.ensureRunning(ctx)
                    app.scope.launch { app.band.buzz("test") }
                }
                SecondaryButton("Stop buzz", Modifier.weight(1f), enabled = s.address != null) { BandService.ensureRunning(ctx); app.band.stopBuzz() }
            }
            Text("At alarm time Bloop connects to the band and makes it vibrate; the phone itself makes no sound. Keep Bluetooth on " +
                "and the phone near you. Try Test buzz first.", color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }

    picking?.let { d ->
        val m = days[d] ?: lastTime
        val state = rememberTimePickerState(m / 60, m % 60, is24Hour = true)
        fun set(all: Boolean) {
            val t = state.hour * 60 + state.minute
            lastTime = t
            days = days.mapIndexed { i, v -> if (i == d || (all && v != null)) t else v }
            enabled = true; picking = null; save()
        }
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text(names[d]) },
            confirmButton = { TextButton({ set(false) }) { Text("Set") } },
            dismissButton = {
                Row {
                    TextButton({ picking = null }) { Text("Cancel") }
                    if (days.count { it != null } > 1) TextButton({ set(true) }) { Text("All days") }
                }
            },
            text = { TimePicker(state) },
            containerColor = BloopColors.Surface,
        )
    }
}

private fun fmtClockDay(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))

// ------------------------------------------------------------------ pieces

@Composable
private fun MetricRow(label: String, m: MetricValueEntity?, fmt: (Double) -> String) = Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(label, color = BloopColors.Muted, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    if (m == null) Text("—", color = BloopColors.Muted)
    else {
        KindTag(m)
        Spacer(Modifier.width(8.dp))
        Text(fmt(m.value), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun KindTag(m: MetricValueEntity) {
    val (t, c) = when (m.kind) {
        MetricKind.ESTIMATED -> "estimate" to BloopColors.Caution
        MetricKind.DERIVED -> "derived" to BloopColors.Muted
        else -> "measured" to BloopColors.Recovery
    }
    val conf = m.confidence?.let { if (it < 0.5) " · low confidence" else "" }.orEmpty()
    Text(t + conf, color = c, style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun Baseline(label: String, values: List<Double>, fmt: (Double) -> String) =
    Row2("   $label", if (values.isEmpty()) "—" else fmt(values.average()) + " (${values.size} nights)", BloopColors.Muted)

@Composable
private fun CalibratingNote(nights: Int) = Text(
    "Recovery is calibrating: ${minOf(nights, RecoveryModel.MIN_NIGHTS)} of ${RecoveryModel.MIN_NIGHTS} nights with HRV and resting heart rate so far. Wear the band to sleep and sync in the morning.",
    color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium,
)

@Composable
internal fun ZoneBar(label: String, range: String, minutes: Double?, top: Double, color: Color, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.width(96.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(range, color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
    }
    Box(Modifier.weight(1f).height(10.dp).background(BloopColors.SurfaceHigh, RoundedCornerShape(5.dp))) {
        if (minutes != null && minutes > 0) Box(Modifier.fillMaxWidth((minutes / top).toFloat().coerceIn(0.02f, 1f)).height(10.dp).background(color, RoundedCornerShape(5.dp)))
    }
    Text(minutes?.let { fmtMinutes(it) } ?: "—", modifier = Modifier.width(72.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
}

/** One bar per day for [key]; days without a value are shown as an empty slot. */
@Composable
private fun History(title: String, days: List<Pair<LocalDate, Map<String, MetricValueEntity>>>, key: String, color: Color, max: Double?,
                    colorOf: ((Double) -> Color)? = null, selected: LocalDate? = null, onPick: ((LocalDate) -> Unit)? = null,
                    fmt: (Double) -> String) {
    val vals = days.mapNotNull { it.second[key]?.value }
    if (vals.isEmpty()) return
    val top = max ?: (vals.max() * 1.1)
    CardBox(Modifier.fillMaxWidth()) {
        Dropdown(title, summary = "avg " + fmt(vals.average()), titleStyle = MaterialTheme.typography.titleMedium) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (onPick != null) Text("Tap a day to open it.", color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
                val d = DateTimeFormatter.ofPattern("EEE d")
                days.forEach { (date, m) ->
                    val v = m[key]?.value
                    val rowMod = Modifier.fillMaxWidth()
                        .then(if (date == selected) Modifier.background(BloopColors.SurfaceHigh, RoundedCornerShape(6.dp)) else Modifier)
                        .then(if (onPick != null && v != null) Modifier.clickable { onPick(date) } else Modifier)
                        .padding(vertical = 3.dp)
                    Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
                        Text(date.format(d), color = BloopColors.Muted, modifier = Modifier.width(64.dp), style = MaterialTheme.typography.bodyMedium)
                        Box(Modifier.weight(1f).height(8.dp).background(BloopColors.SurfaceHigh, RoundedCornerShape(4.dp))) {
                            if (v != null) Box(Modifier.fillMaxWidth((v / top).toFloat().coerceIn(0.02f, 1f)).height(8.dp).background(colorOf?.invoke(v) ?: color, RoundedCornerShape(4.dp)))
                        }
                        Text(v?.let(fmt) ?: "—", modifier = Modifier.width(72.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/**
 * A section that starts closed: tap the header (title, optional [summary], chevron) to show or hide [content].
 * Used for every long list so the screens stay short.
 */
@Composable
internal fun Dropdown(title: String, summary: String? = null, titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
                      content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    Column {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = titleStyle, modifier = Modifier.weight(1f),
                color = if (titleStyle == MaterialTheme.typography.titleMedium) BloopColors.OnSurface else BloopColors.Muted)
            if (summary != null) Text(summary, color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
            androidx.compose.material3.Icon(dev.whoop4.bloop.ui.BloopIcons.Chevron, contentDescription = if (open) "Hide" else "Show",
                tint = BloopColors.Muted, modifier = Modifier.padding(start = 6.dp).size(20.dp).graphicsLayer { rotationZ = turn })
        }
        androidx.compose.animation.AnimatedVisibility(open) {
            Column(Modifier.padding(top = 4.dp)) { content() }
        }
    }
}

/**
 * Recovery bands (WHOOP-style): green 67–100 % high readiness, yellow 34–66 % moderate, red 0–33 % low.
 * Judged on the rounded value shown on screen, so "67%" is always green. Null (no score) stays the neutral green.
 */
internal fun recoveryColor(pct: Double?): Color {
    val r = pct?.let { Math.round(it) } ?: return BloopColors.Recovery
    return when {
        r >= 67 -> BloopColors.Recovery
        r >= 34 -> BloopColors.Caution
        else -> BloopColors.Strain
    }
}

private fun recoveryMeaning(pct: Double): String = when (Math.round(pct)) {
    in 67..100 -> "High readiness: well rested and primed for strenuous workouts or a demanding day."
    in 34..66 -> "Moderate readiness: suited to moderate activity or steady training."
    else -> "Low readiness: rest or light recovery. Poor sleep, high prior strain, stress, alcohol or illness can cause this."
}

private fun fmtDuration(ms: Double): String {
    val m = (ms / 60_000).toLong()
    return "%dh %02dm".format(m / 60, m % 60)
}

private fun fmtClock(epochMs: Double): String =
    Instant.ofEpochMilli(epochMs.toLong()).atZone(ZoneId.systemDefault()).toLocalTime().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

// ------------------------------------------------------------------ building blocks

@Composable
internal fun Page(scroll: ScrollState? = null, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(scroll ?: rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content(); Spacer(Modifier.height(8.dp)) }
}

@Composable
internal fun CardBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .background(BloopColors.Surface, RoundedCornerShape(20.dp))
            .border(1.dp, BloopColors.Outline, RoundedCornerShape(20.dp))
            .padding(16.dp),
    ) { content() }
}

@Composable
internal fun InfoCard(title: String, body: String) = CardBox(Modifier.fillMaxWidth()) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = BloopColors.Muted)
    }
}

@Composable
private fun RingTile(label: String, color: Color, fraction: Double?, text: String?, modifier: Modifier) = CardBox(modifier) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Ring(color, 76.dp, fraction, text)
        Spacer(Modifier.height(8.dp))
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = BloopColors.Muted)
    }
}

@Composable
private fun BigRing(label: String, color: Color, fraction: Double?, text: String?) =
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Ring(color, 200.dp, fraction, text)
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = BloopColors.Muted,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 70.dp))
    }

/** Ring filled to [fraction]; with no value it stays empty and shows "—". */
@Composable
private fun Ring(color: Color, size: Dp, fraction: Double?, text: String?) = Box(contentAlignment = Alignment.Center) {
    Canvas(Modifier.size(size)) {
        val w = this.size.minDimension * 0.08f
        val tl = Offset(w / 2, w / 2)
        val sz = Size(this.size.width - w, this.size.height - w)
        drawArc(color.copy(alpha = 0.18f), 0f, 360f, false, style = Stroke(w, cap = StrokeCap.Round), topLeft = tl, size = sz)
        if (fraction != null) drawArc(color, -90f, 360f * fraction.toFloat().coerceIn(0f, 1f), false, style = Stroke(w, cap = StrokeCap.Round), topLeft = tl, size = sz)
    }
    Text(text ?: "—", style = if (size > 100.dp) MaterialTheme.typography.displayLarge else MaterialTheme.typography.headlineMedium,
        color = if (text == null) BloopColors.Muted else BloopColors.OnSurface)
}


// ------------------------------------------------------------------ looking at an earlier night

/**
 * Which night a Sleep / Recovery screen shows: today unless one was tapped in its history list. Held with plain
 * `remember` (not saveable), so leaving the screen and coming back always starts at today again. Back returns to
 * today first.
 */
internal class PickedDay(val scroll: ScrollState, private val scope: kotlinx.coroutines.CoroutineScope) {
    var picked by mutableStateOf<LocalDate?>(null)
        private set
    val day: LocalDate get() = picked ?: LocalDate.now()
    val isToday: Boolean get() = picked == null

    fun open(date: LocalDate) {
        picked = if (date == LocalDate.now()) null else date
        scope.launch { scroll.animateScrollTo(0) }
    }

    fun backToToday() = open(LocalDate.now())

    @Composable
    fun Banner(dayLabel: Boolean = false) {
        val p = picked ?: return
        CardBox(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (dayLabel) p.format(DateTimeFormatter.ofPattern("EEEE d MMM"))
                        else "Night of " + p.minusDays(1).format(DateTimeFormatter.ofPattern("EEE d MMM")) + " → " + p.format(DateTimeFormatter.ofPattern("EEE d MMM")),
                        style = MaterialTheme.typography.titleMedium)
                    Text(if (dayLabel) "You're looking at an earlier day." else "You're looking at an earlier night.", color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
                }
                TextButton({ backToToday() }) { Text("Back to today", color = BloopColors.Recovery) }
            }
        }
    }
}

@Composable
internal fun rememberPickedDay(): PickedDay {
    val scroll = rememberScrollState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val p = remember { PickedDay(scroll, scope) }
    BackHandler(enabled = p.picked != null) { p.backToToday() }
    return p
}


// ------------------------------------------------------------------ sleep consistency

/** WHOOP's bands: green 85+ (optimal), yellow 70–84 (sufficient), red below 70 (poor). */
internal fun consistencyColor(pct: Double): Color = when {
    Math.round(pct) >= 85 -> BloopColors.Recovery
    Math.round(pct) >= 70 -> BloopColors.Caution
    else -> BloopColors.Strain
}

private fun clockOf(minAfterNoon: Double): String {
    val m = ((Math.round(minAfterNoon) + 12 * 60) % 1440 + 1440) % 1440
    return "%02d:%02d".format(m / 60, m % 60)
}

@Composable
private fun ConsistencyCard(days: List<Pair<LocalDate, Map<String, MetricValueEntity>>>, pick: PickedDay) {
    val zone = ZoneId.systemDefault()
    val nights = remember(days) {
        days.mapNotNull { (d, m) ->
            val s = m[MetricKeys.SLEEP_START]?.value?.toLong(); val e = m[MetricKeys.SLEEP_END]?.value?.toLong()
            if (s != null && e != null && e > s) d to SleepConsistency.Night(s, e) else null
        }.toMap()
    }
    val history = remember(nights) {
        val newest = LocalDate.now(zone)
        (0L until 14L).map { newest.minusDays(it) }.map { it to SleepConsistency.score(nights, it, zone) }
    }
    val r = remember(nights, pick.day) { SleepConsistency.score(nights, pick.day, zone) }
    CardBox(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sleep consistency", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(r?.let { "%.0f%%".format(it.score) } ?: "—", style = MaterialTheme.typography.headlineMedium,
                    color = r?.let { consistencyColor(it.score) } ?: BloopColors.Muted)
            }
            if (r == null) {
                Text("Needs this night, the night before and one more back-to-back pair in the last ${SleepConsistency.WINDOW_DAYS} days.",
                    color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(consistencyMeaning(r.score), color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
                ConsistencyChart(r)
                Row2("Average bedtime", clockOf(r.avgBedMin) + "  (± ${Math.round(r.bedtimeSdMin)} min)")
                Row2("Average wake time", clockOf(r.avgWakeMin) + "  (± ${Math.round(r.wakeSdMin)} min)")
                Row2("Same state as the day before", "%.0f%% of minutes".format(r.matchPct))
            }
            if (history.any { it.second != null }) Dropdown("Last 14 nights") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Tap a night to open it.", color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
                    val fmt = DateTimeFormatter.ofPattern("EEE d")
                    history.forEach { (date, res) ->
                        val rowMod = Modifier.fillMaxWidth()
                            .then(if (date == pick.picked) Modifier.background(BloopColors.SurfaceHigh, RoundedCornerShape(6.dp)) else Modifier)
                            .then(if (res != null) Modifier.clickable { pick.open(date) } else Modifier)
                            .padding(vertical = 3.dp)
                        Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
                            Text(date.format(fmt), color = BloopColors.Muted, modifier = Modifier.width(64.dp), style = MaterialTheme.typography.bodyMedium)
                            Box(Modifier.weight(1f).height(8.dp).background(BloopColors.SurfaceHigh, RoundedCornerShape(4.dp))) {
                                if (res != null) Box(Modifier.fillMaxWidth((res.score / 100).toFloat().coerceIn(0.02f, 1f)).height(8.dp)
                                    .background(consistencyColor(res.score), RoundedCornerShape(4.dp)))
                            }
                            Text(res?.let { "%.0f%%".format(it.score) } ?: "—", modifier = Modifier.width(72.dp), textAlign = TextAlign.End,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

private fun consistencyMeaning(pct: Double): String = when (Math.round(pct)) {
    in 85..100 -> "Optimal: you fall asleep and wake up at nearly the same times each day."
    in 70..84 -> "Sufficient: your sleep times shift a little from day to day."
    else -> "Poor: your sleep times vary a lot. Regular bed and wake times help recovery."
}

/**
 * The window's nights as bars on one clock (WHOOP-style): one row per day, oldest at the top, the axis spanning
 * the earliest bedtime to the latest wake time with an hour of margin.
 */
@Composable
private fun ConsistencyChart(r: SleepConsistency.Result) {
    val present = r.window.mapNotNull { it.second }
    val lo = (kotlin.math.floor((present.minOf { it.first } - 60) / 60) * 60)
    val hi = (kotlin.math.ceil((present.maxOf { it.second } + 60) / 60) * 60)
    val span = (hi - lo).coerceAtLeast(60.0)
    val fmt = DateTimeFormatter.ofPattern("EEE")
    val barColor = consistencyColor(r.score)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(vertical = 4.dp)) {
        r.window.forEach { (date, w) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(date.format(fmt), color = BloopColors.Muted, modifier = Modifier.width(40.dp), style = MaterialTheme.typography.labelSmall)
                Canvas(Modifier.weight(1f).height(14.dp)) {
                    val h = size.height
                    drawRoundRect(BloopColors.SurfaceHigh, size = size, cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2))
                    if (w != null) {
                        val x0 = ((w.first - lo) / span * size.width).toFloat()
                        val x1 = ((w.second - lo) / span * size.width).toFloat()
                        drawRoundRect(barColor, topLeft = Offset(x0, 0f), size = Size((x1 - x0).coerceAtLeast(h), h),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2))
                    }
                }
                Text(w?.let { clockOf(it.first) + "–" + clockOf(it.second) } ?: "no data", color = BloopColors.Muted,
                    modifier = Modifier.width(92.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.labelSmall)
            }
        }
        Row(Modifier.padding(start = 40.dp, end = 92.dp)) {
            Text(clockOf(lo), color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
            Text(clockOf(hi), color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}


// ------------------------------------------------------------------ sleep debt

/** Green under 1 h, yellow under 3 h, red from 3 h. */
internal fun debtColor(ms: Long): Color = when {
    ms < 3_600_000L -> BloopColors.Recovery
    ms < 3 * 3_600_000L -> BloopColors.Caution
    else -> BloopColors.Strain
}

@Composable
private fun SleepDebtCard(days: List<Pair<LocalDate, Map<String, MetricValueEntity>>>, pick: PickedDay) {
    val app = BloopApplication.from(LocalContext.current)
    val needMs = (app.settings.sleepNeedHours * 3_600_000).toLong()
    val asleep = remember(days) {
        days.mapNotNull { (d, m) -> m[MetricKeys.SLEEP_ASLEEP_MS]?.value?.toLong()?.let { d to it } }.toMap()
    }
    val r = remember(asleep, pick.day, needMs) { SleepDebt.compute(asleep, pick.day, needMs) }
    val fmt = DateTimeFormatter.ofPattern("EEE d")
    CardBox(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sleep debt", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(if (asleep.isEmpty()) "—" else if (r.debtMs == 0L) "None" else fmtDuration(r.debtMs.toDouble()),
                    style = MaterialTheme.typography.headlineMedium, color = if (asleep.isEmpty()) BloopColors.Muted else debtColor(r.debtMs))
            }
            Row2("Your usual sleep need", fmtDuration(needMs.toDouble()))
            Row2(if (pick.isToday) "Sleep needed tonight" else "Sleep needed the next night", fmtDuration(r.nextNeedMs.toDouble()),
                valueColor = if (r.debtMs > 0) debtColor(r.debtMs) else BloopColors.OnSurface)
            if (r.entries.any { it.asleepMs != null }) Dropdown("Last ${SleepDebt.WINDOW_NIGHTS} nights") { Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Tap a night to open it.", color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
                Row(Modifier.fillMaxWidth()) {
                    val st = MaterialTheme.typography.labelSmall
                    Text("Night", color = BloopColors.Muted, modifier = Modifier.width(64.dp), style = st)
                    Text("Asleep", color = BloopColors.Muted, modifier = Modifier.weight(1f), style = st)
                    Text("Added / paid", color = BloopColors.Muted, modifier = Modifier.width(92.dp), textAlign = TextAlign.End, style = st)
                    Text("Debt", color = BloopColors.Muted, modifier = Modifier.width(72.dp), textAlign = TextAlign.End, style = st)
                }
                r.entries.asReversed().forEach { e ->
                    val rowMod = Modifier.fillMaxWidth()
                        .then(if (e.date == pick.picked) Modifier.background(BloopColors.SurfaceHigh, RoundedCornerShape(6.dp)) else Modifier)
                        .then(if (e.asleepMs != null) Modifier.clickable { pick.open(e.date) } else Modifier)
                        .padding(vertical = 3.dp)
                    val st = MaterialTheme.typography.bodyMedium
                    Row(rowMod, verticalAlignment = Alignment.CenterVertically) {
                        Text(e.date.format(fmt), color = BloopColors.Muted, modifier = Modifier.width(64.dp), style = st)
                        Text(e.asleepMs?.let { fmtDuration(it.toDouble()) } ?: "no data", modifier = Modifier.weight(1f), style = st,
                            color = if (e.asleepMs == null) BloopColors.Muted else BloopColors.OnSurface)
                        val c = e.changeMs
                        Text(when { e.asleepMs == null -> "—"; c > 0 -> "+" + fmtDuration(c.toDouble()); c < 0 -> "−" + fmtDuration(-c.toDouble()); else -> "0" },
                            color = when { c > 0 -> BloopColors.Strain; c < 0 -> BloopColors.Recovery; else -> BloopColors.Muted },
                            modifier = Modifier.width(92.dp), textAlign = TextAlign.End, style = st)
                        Text(if (e.debtAfterMs == 0L) "0" else fmtDuration(e.debtAfterMs.toDouble()), modifier = Modifier.width(72.dp),
                            textAlign = TextAlign.End, style = st)
                    }
                }
                Text("Red = debt added that night, green = debt paid back.", color = BloopColors.Muted, style = MaterialTheme.typography.labelSmall)
            } }
        }
    }
}
