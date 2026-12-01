package dev.whoop4.bloop.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import dev.whoop4.bloop.app.Activities
import dev.whoop4.bloop.app.BloopApplication
import dev.whoop4.bloop.app.Tcx
import dev.whoop4.bloop.data.ActivitySessionEntity
import dev.whoop4.bloop.ui.theme.BloopColors
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * Strava's own upload page (strava.com/upload/select) inside Bloop. Bloop doesn't script the page or send
 * anything to Strava by itself (Strava's terms forbid automated access): the user signs in, taps Choose files
 * and saves. Bloop only answers the page's file picker with this activity's .tcx, and notices when Strava opens
 * the new activity so the session shows "On Strava".
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun StravaUploadScreen(id: Long, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val app = remember { BloopApplication.from(ctx) }
    val session by produceState<ActivitySessionEntity?>(null, id) { value = app.db.activities().get(id) }
    val a = session ?: return Page { Text("Loading…", color = BloopColors.Muted) }
    val type = Activities.of(a.type)
    val file by produceState<Uri?>(null, a) {
        val device = a.deviceAddress ?: app.band.status.value.address
        val hr = if (device == null) emptyList() else app.analytics.heartRate(device, a.startUtcMs, a.endUtcMs ?: System.currentTimeMillis())
        val date = Instant.ofEpochMilli(a.startUtcMs).atZone(ZoneId.systemDefault()).toLocalDate()
        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val f = File(dir, "bloop-${type.key}-$date-${a.id}.tcx").apply { writeText(Tcx.build(a, hr, type)) }
        value = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
    }
    var progress by remember { mutableStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val title = a.name ?: type.label
    val sport = type.strava.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ")

    BackHandler(enabled = web?.canGoBack() == true) { web?.goBack() }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Sign in, tap Choose files (Bloop gives Strava this activity's file), then Save & View.",
                color = BloopColors.Muted, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CopyChip("Title: $title", title, ctx, Modifier.weight(1f))
                CopyChip("Sport: $sport", sport, ctx, Modifier.weight(1f))
            }
            note?.let { Text(it, color = BloopColors.Recovery, style = MaterialTheme.typography.bodyMedium) }
            if (progress in 1..99) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth(),
                color = Color(0xFFFC5200), trackColor = BloopColors.SurfaceHigh)
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { c ->
                WebView(c).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    settings.javaScriptEnabled = true          // Strava's own page needs it; Bloop injects nothing
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    // Strava's phone site sends you to the app; the file upload is only on the desktop site
                    // (the same as Chrome's "Desktop site" switch).
                    settings.userAgentString = DESKTOP_UA
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                            // After Save & View Strava opens /activities/<id>: remember it for this session.
                            ACTIVITY.find(url)?.groupValues?.get(1)?.toLongOrNull()?.let { sid ->
                                if (app.settings.stravaActivity(a.id) != sid) {
                                    app.settings.setStravaActivity(a.id, sid)
                                    app.log.i("strava: session ${a.id} uploaded as activity $sid (in-app page)")
                                }
                                note = "Uploaded. You can go back to Bloop."
                            }
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, p: Int) { progress = p }
                        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                            val u = file
                            cb.onReceiveValue(if (u != null) arrayOf(u) else null)
                            if (u == null) note = "The file isn't ready yet. Tap Choose files again in a moment."
                            return true
                        }
                    }
                    loadUrl(UPLOAD_URL)
                    web = this
                }
            },
            onRelease = { it.stopLoading(); it.destroy(); CookieManager.getInstance().flush() },
        )
        if (note != null) Text("Done", color = BloopColors.Recovery, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.fillMaxWidth().clickable { onDone() }.padding(16.dp))
    }
}

@Composable
private fun CopyChip(label: String, value: String, ctx: Context, modifier: Modifier) {
    var copied by remember { mutableStateOf(false) }
    Text(
        if (copied) "Copied" else label, maxLines = 1, style = MaterialTheme.typography.labelSmall,
        modifier = modifier.background(BloopColors.SurfaceHigh, RoundedCornerShape(10.dp)).clickable {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, value)); copied = true
        }.padding(horizontal = 10.dp, vertical = 8.dp),
    )
}

private const val UPLOAD_URL = "https://www.strava.com/upload/select"
private val ACTIVITY = Regex("""strava\.com/activities/(\d+)""")
private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
