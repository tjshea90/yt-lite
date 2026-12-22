package app.ytlite.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Process

/**
 * After an update (Android tells only this app, not exported): Android 10 installs a new version without machine code, so it is
 * compiled now ([SpeedUp]). This process still has the slow code; when nobody has used it yet it ends, and the next start is the
 * fast one. Newer Android compiles while it installs, from the profile in the APK, and this does nothing there.
 */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED || !SpeedUp.needed(app)) return
        SpeedUp.afterUpdate(app, goAsync()) { compiled -> if (compiled && SpeedUp.unused()) Process.killProcess(Process.myPid()) }
    }
}
