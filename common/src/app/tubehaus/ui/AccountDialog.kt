package app.tubehaus.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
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
import app.tubehaus.engine.Account
import app.tubehaus.engine.DeviceCode
import app.tubehaus.engine.Poll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Settings → YouTube account. Signing in is the TV way: a code is shown here, the person approves it at google.com/device on any
 * other device (or this one) and picks the Google account; this tablet never sees the password. Signed in, it offers a check
 * of what the account's playback gets (Premium formats, start ad) and signing out.
 */
@Composable
fun AccountDialog(app: AppState, onClose: () -> Unit) {
    val signedIn by Account.signedIn.collectAsState()
    var code by remember { mutableStateOf<DeviceCode?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    // while a code shows: ask YouTube every few seconds whether it was approved
    LaunchedEffect(code) {
        val d = code ?: return@LaunchedEffect
        var wait = d.intervalSec * 1000L
        while (true) {
            delay(wait)
            val r = try { Account.poll(d) } catch (e: CancellationException) { throw e } catch (e: Exception) { Poll.PENDING }
            when (r) {
                Poll.DONE -> {
                    code = null
                    // on the dialog's own scope: clearing the code restarts this effect, which would cancel the check
                    scope.launch {
                        busy = true
                        report = try { Account.probe(app.platform.diagnostics()).report } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
                        busy = false
                        app.toast(tr("Signed in"))
                    }
                    return@LaunchedEffect
                }
                Poll.SLOW_DOWN -> wait += 5_000
                Poll.DENIED -> { code = null; error = tr("The sign-in was declined on the other device."); return@LaunchedEffect }
                Poll.EXPIRED -> { code = null; error = tr("The code ran out. Get a new one."); return@LaunchedEffect }
                Poll.FAILED -> { code = null; error = tr("YouTube didn't accept the sign-in. Try again."); return@LaunchedEffect }
                Poll.PENDING -> {}
            }
        }
    }

    fun getCode() {
        scope.launch {
            busy = true; error = null; report = null
            try { code = Account.begin() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: tr("No connection to YouTube") }
            busy = false
        }
    }

    fun check() {
        scope.launch {
            busy = true; error = null
            report = try { Account.probe(app.platform.diagnostics()).report } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "?" }
            busy = false
        }
    }

    val d = code
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("YouTube account")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    busy -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(tr("Working… (the first time can take a minute)"))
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
                    }
                    report != null -> {
                        Text(if (signedIn) tr("Signed in. What the account gets:") else tr("Not signed in"), fontWeight = FontWeight.Bold)
                        SelectionContainer { Text(report ?: "", fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
                        Text(
                            tr("\"Premium formats: none seen\" can also mean this account has no Premium, or YouTube hands them out another way. The tablet can only play what its video chip decodes."),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    signedIn -> {
                        Text(tr("This tablet is signed in. Playback uses the account where that helps: the TV player with your token (no start ad and Premium's formats with Premium), and age-restricted videos."))
                        if (!Account.kept) Text(tr("The sign-in could not be stored securely here, so it lasts only until the app closes."), color = MaterialTheme.colorScheme.error)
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
                busy -> {}
                d != null -> Row {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(d.userCode)); app.toast(tr("Code copied")) }) { Text(tr("Copy code")) }
                    TextButton(onClick = { app.platform.openExternal(d.url) }) { Text(tr("Open the page")) }
                }
                signedIn -> Row {
                    if (report != null) TextButton(onClick = { clipboard.setText(AnnotatedString(report ?: "")); app.toast(tr("Report copied")) }) { Text(tr("Copy report")) }
                    else TextButton(onClick = { check() }) { Text(tr("Check what it gets")) }
                    TextButton(onClick = { Account.signOut(); report = null; app.toast(tr("Signed out")) }) { Text(tr("Sign out")) }
                }
                else -> TextButton(onClick = { getCode() }) { Text(tr("Get a sign-in code")) }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(tr("Close")) } },
    )
}
