package app.ytlite.android

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/** Puts the app's one player in a media session: notification, lock screen, headset buttons and background play. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        Slow.time("making the media session service") { made() }
    }

    private fun made() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        setMediaNotificationProvider(DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) })
        session = MediaSession.Builder(this, SessionPlayer(this, tube.platform.androidPlayer.exo)).setSessionActivity(open).build()
    }

    /** Media3 builds the notification and starts the foreground service here, on the main thread (a binder call): timed for the report's slow-call log */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        Slow.time("the media notification") { super.onUpdateNotification(session, startInForegroundRequired) }
    }

    /**
     * M39: the session is for this app itself (its activity, Media3's notification), for apps the system trusts with media control, and for a headset or notification button, which
     * Media3 1.7.1 asks for with a caller that has no uid (`createLegacyControllerInfo`). Any other app that binds the service gets none: it could read what plays and steer it. The
     * uid is the one the system gives with the call ([MediaSession.ControllerInfo.getPackageName] is only what the caller says). The lock screen, Bluetooth and the system's own controls go
     * through the platform's session and never ask here
     */
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { mayControl(controllerInfo.uid, android.os.Process.myUid(), controllerInfo.isTrusted) }

    /** the old media browser interface (not in the manifest, nothing here uses it) would be answered for the same caller without a uid, whoever binds */
    override fun onBind(intent: Intent?): android.os.IBinder? = if (intent?.action == "android.media.browse.MediaBrowserService") null else super.onBind(intent)

    override fun onTaskRemoved(rootIntent: Intent?) {
        // swiped away from recents while paused, or while playing unless Settings says to go on: stop and close
        val p = session?.player
        val goOn = tube.state.store.settings.value.playAfterSwipe
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || !goOn) {
            p?.stop()
            stopSelf()
        }
    }

    override fun onDestroy() {
        session?.run { release() }   // the player itself belongs to the app and stays
        session = null
        super.onDestroy()
    }
}

/** who gets the media session ([uid]: the caller's, -1 for Media3's own stand-in for a media button) */
internal fun mayControl(uid: Int, own: Int, trusted: Boolean): Boolean = uid == own || uid == -1 || trusted
