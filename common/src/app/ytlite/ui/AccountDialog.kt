package app.ytlite.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ytlite.engine.Account
import app.ytlite.engine.DeviceCode
import app.ytlite.engine.Poll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Settings → YouTube account. Signing in is the TV way: a code is shown here, the person approves it at google.com/device on any
 * other device (or this one) and picks the Google account; this tablet never sees the password. Signed in, it offers a check
 * of what the account's playback gets (Premium formats, start ad) and signing out.
 *
 * Nothing here waits on the main thread: the asking, the keeping of the tokens and the check all run elsewhere, and the page says
 * at every step what it is doing (a page that only shows the code looks frozen when something takes long).
 */
@Composable
fun AccountDialog(app: AppState, onClose: () -> Unit) {
    val signedIn by Account.signedIn.collectAsState()
    var code by remember { mutableStateOf<DeviceCode?>(null) }
    var starting by remember { mutableStateOf(false) }      // asking YouTube for a code
    var checking by remember { mutableStateOf(false) }      // asking what the account gets (the first time takes a while)
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("") }           // what the waiting is doing right now
    val nudge = remember { Channel<Unit>(Channel.CONFLATED) } // "I approved it": ask at once, don't wait out the interval
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    /** what the account gets; the slow parts (the link solver, the network, the device facts) never run on the main thread */
    fun check() {
        if (checking) return
        checking = true; error = null      // before the launch: a second tap in the same moment finds it set
        scope.launch {
            try {
                val extra = withContext(Dispatchers.Default) { app.platform.diagnostics() }
                report = Account.probe(extra).report
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report = e.message ?: "?"
            } finally {
                checking = false
            }
        }
    }

    // while a code shows: ask YouTube every few seconds whether it was approved, and show what it answered
    LaunchedEffect(code) {
        val d = code ?: return@LaunchedEffect
        nudge.tryReceive()
        var wait = d.intervalSec * 1000L
        var tries = 0
        status = tr("Waiting for you to approve the code. This page asks YouTube every few seconds.")
        while (true) {
            withTimeoutOrNull(wait) { nudge.receive() }
            tries++
            status = tr("Asking YouTube…") + " ($tries)"
            val r = try {
                Account.poll(d)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = tr("No answer from YouTube") + " (" + (e::class.simpleName ?: "error") + "). " + tr("Trying again…") + " ($tries)"
                continue
            }
            when (r) {
                Poll.DONE -> {
                    code = null
                    status = ""
                    // the check goes on the dialog's own scope: clearing the code restarts this effect, which would cancel it
                    check()
                    app.toast(tr("Signed in"))
                    return@LaunchedEffect
                }
                Poll.SLOW_DOWN -> { wait = Account.nextWaitMs(wait, r); status = tr("YouTube asked for a little more time between checks.") + " ($tries)" }
                Poll.PENDING -> status = tr("Not approved yet. Waiting…") + " ($tries)"
                Poll.DENIED -> { code = null; error = tr("The sign-in was declined on the other device."); return@LaunchedEffect }
                Poll.EXPIRED -> { code = null; error = tr("The code ran out. Get a new one."); return@LaunchedEffect }
                Poll.FAILED -> { code = null; error = tr("YouTube didn't accept the sign-in. Try again."); return@LaunchedEffect }
            }
        }
    }

    fun getCode() {
        if (starting || code != null) return
        starting = true; error = null; report = null      // before the launch: two codes would leave the person entering the one that is not polled
        scope.launch {
            try {
                code = Account.begin()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: tr("No connection to YouTube")
            } finally {
                starting = false
            }
        }
    }

    val d = code
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("YouTube account")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    starting -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(tr("Asking YouTube for a code…"))
                    }
                    d != null -> {
                        Text(tr("On your phone or a computer, open"))
                        Text(d.url, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(tr("and enter this code, then choose the Google account that has YouTube Premium:"))
                        Text(d.userCode, fontFamily = FontFamily.Monospace, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        Text(
                            tr("This tablet never sees your Google password. The code works for a few minutes; this page finishes by itself once you approve it."),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        TextButton(onClick = { nudge.trySend(Unit) }) { Text(tr("I approved it: check now")) }
                    }
                    signedIn -> {
                        Text(tr("This tablet is signed in. Playback uses the account where that helps: the TV player with your token (no start ad and Premium's formats with Premium), and age-restricted videos."))
                        if (!Account.kept) Text(tr("The sign-in could not be stored securely here, so it lasts only until the app closes."), color = MaterialTheme.colorScheme.error)
                        if (checking) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(tr("Checking what the account gets… the first time can take a minute or two. The sign-in itself is done."))
                        }
                        report?.let { r ->
                            Text(tr("Signed in. What the account gets:"), fontWeight = FontWeight.Bold)
                            SelectionContainer { Text(r, fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                            Text(
                                tr("\"Premium formats: none seen\" can also mean this account has no Premium, or YouTube hands them out another way. The tablet can only play what its video chip decodes."),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    else -> Text(
                        tr("Sign in to play age-restricted videos and, with YouTube Premium, to get the Premium formats and no start ad. You get a code to approve on another device, so no password is typed on this tablet. The sign-in stays encrypted on this tablet and goes only to YouTube."),
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                starting -> {}
                d != null -> Row {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(d.userCode)); app.toast(tr("Code copied")) }) { Text(tr("Copy code")) }
                    TextButton(onClick = { app.platform.openExternal(d.url) }) { Text(tr("Open the page")) }
                }
                signedIn -> Row {
                    if (report != null) TextButton(onClick = { clipboard.setText(AnnotatedString(report ?: "")); app.toast(tr("Report copied")) }) { Text(tr("Copy report")) }
                    else if (!checking) TextButton(onClick = { check() }) { Text(tr("Check what it gets")) }
                    // the tokens are forgotten off the main thread: the vault is the Keystore and the disk
                    TextButton(onClick = {
                        scope.launch { withContext(Dispatchers.IO) { Account.signOut() }; report = null; app.toast(tr("Signed out")) }
                    }) { Text(tr("Sign out")) }
                }
                else -> TextButton(onClick = { getCode() }) { Text(tr("Get a sign-in code")) }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("Close")) } },
    )
}
