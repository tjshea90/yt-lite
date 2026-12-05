package app.ytlite.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ytlite.engine.Sys
import kotlinx.coroutines.withContext

/**
 * The pages of Settings → About → Performance test (the test itself is PerfTest.kt): the question, the strip that shows while it runs, and the
 * report. They hang off the root of the app, so they stay while the test moves from page to page.
 */
@Composable
fun PerfTestHost(app: AppState) {
    val t = app.perf
    if (t.asking) PerfConfirm(app)
    if (t.running) PerfBanner(app)
    t.result?.let { PerfResult(app, it) { t.result = null } }
}

@Composable
private fun PerfConfirm(app: AppState) {
    val t = app.perf
    val scope = rememberCoroutineScope()
    var last by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableStateOf(DeviceNow()) }
    LaunchedEffect(Unit) {
        last = t.lastSaved()
        now = withContext(Sys.IO) { app.platform.deviceNow() }
    }
    val metered = remember { app.platform.metered() }
    val lowBattery = now.batteryPercent in 0..34 && !now.charging
    AlertDialog(
        onDismissRequest = { t.asking = false },
        title = { Text(tr("Performance test")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("The app tests itself and writes one report, which you send to Claude. Choose what it tests:"))
                PerfOption(t.doSpeed, { t.doSpeed = it }, tr("Speed (about 10 minutes)"),
                    tr("Scrolls the lists and plays two videos several times (about 250 to 300 MB of data), and measures dropped frames, start-up of the picture, memory and heat."))
                PerfOption(t.doPictures, { t.doPictures = it }, tr("Picture comparison (about 6 minutes)"),
                    tr("Pauses one video on the same three frames, in the video page and in full screen, with different streams (480p, 720p, 1080p; H.264, VP9) and both sharp pictures (the sharper video picture and the own one), takes a still of each and measures how sharp it is, how near the best one and whether its colours are the same. The plain SurfaceView cannot be measured this way. Every stop loads a few seconds of video, so it can use 100 to 300 MB of data (the report says how much it was)."))
                if (t.doPictures) PerfOption(t.keepPictures, { t.keepPictures = it }, tr("Keep the pictures as files"),
                    tr("Saves the first frame of each stream and picture as a PNG in Pictures/YT Lite/Picture test (about 20 files, 20 MB), to look at or to send."))
                Text(tr("Leave the tablet on its charger and don't touch it until the bar at the top says it is your turn: a touch changes the numbers. The screen stays on, and the video may turn sideways for a moment. Nothing goes into your history or into what the app learned about you, and no setting is changed."))
                if (t.doSpeed) Text(tr("The very last step of the speed test, after all the other parts, asks you to flick the list with your finger for about 45 seconds. It waits 3 minutes for you; if nobody comes it is skipped and the report is complete without it."))
                if (metered) Text(tr("This connection is metered (mobile data): the test uses a lot of it."), color = MaterialTheme.colorScheme.error)
                if (lowBattery) Text(tr("The battery is low and not charging: plug the tablet in first."), color = MaterialTheme.colorScheme.error)
                if (now.text.isNotEmpty()) Text(tr("Now:") + " " + now.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { t.start(scope.coroutineContext) }, enabled = t.doSpeed || t.doPictures) { Text(tr("Start")) } },
        dismissButton = {
            Row {
                last?.let { text -> TextButton(onClick = { t.asking = false; t.result = text }) { Text(tr("Last report")) } }
                TextButton(onClick = { t.asking = false }) { Text(tr("Cancel")) }
            }
        },
    )
}

/** a part of the test to choose in the start dialog: a box, its name and what it does */
@Composable
private fun PerfOption(on: Boolean, change: (Boolean) -> Unit, title: String, text: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Checkbox(on, change)
        Column(Modifier.padding(top = 12.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * the strip at the top while the test runs; the rest of the screen takes no touch (the test drives it, a finger would change what is measured),
 * except in the last step, which asks for a finger on the list ([PerfTest.handsOn]): then nothing stands between the finger and the list
 */
@Composable
private fun PerfBanner(app: AppState) {
    val t = app.perf
    Box(Modifier.fillMaxSize()) {
        if (!t.handsOn) Box(Modifier.fillMaxSize().pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
        })
        Surface(
            Modifier.align(Alignment.TopCenter).padding(top = 6.dp, start = 10.dp, end = 10.dp).widthIn(max = 520.dp).fillMaxWidth(),
            shape = RoundedCornerShape(14.dp), tonalElevation = 6.dp, shadowElevation = 4.dp,
        ) {
            Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (t.handsOn) tr("Performance test: your turn") else tr("Performance test: please don't touch"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(t.ask.ifEmpty { t.status }, fontSize = 12.sp, maxLines = if (t.handsOn) 3 else 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { t.stop("the Stop button") }) { Text(tr("Stop")) }
                }
                LinearProgressIndicator(progress = { if (t.stepTotal > 0) t.stepNo.toFloat() / t.stepTotal else 0f }, Modifier.fillMaxWidth().padding(end = 10.dp))
            }
        }
    }
}

@Composable
private fun PerfResult(app: AppState, report: String, onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    // copied at once: the person only has to paste it
    LaunchedEffect(report) {
        clipboard.setText(AnnotatedString(report))
        app.toast(tr("Report copied"))
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("Performance report")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("It is copied already: paste it into your chat with Claude. (Also saved on the tablet as perftest-last.txt; Settings → About → Performance test → Last report shows it again.)"), style = MaterialTheme.typography.bodySmall)
                SelectionContainer { Text(report, fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, lineHeight = 14.sp) }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(report)); app.toast(tr("Report copied")) }) { Text(tr("Copy report")) }
                TextButton(onClick = { app.share(tr("YT Lite performance report"), report) }) { Text(tr("Share")) }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("Close")) } },
    )
}
