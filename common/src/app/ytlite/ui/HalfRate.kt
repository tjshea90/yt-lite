package app.ytlite.ui

/**
 * A 60 frames-a-second video on the sharper picture (a TextureView): show every second picture when the screen cannot draw them all.
 *
 * Why: on the TextureView the window is drawn again for every picture, and the 1.5.0 report (60 fps video, video page) shows the tablet's graphics chip
 * managing about 36 of the 60 a second, unevenly, with the decoder dropping nothing: the pictures that came too late for a draw were thrown away by the
 * window, and the rest arrived at uneven gaps. Every second picture, at an even 30 a second, costs half the work and has no such gaps. (A SurfaceView does not
 * have the problem: the screen's own hardware shows each picture, so this never applies to it.)
 *
 * Three ways, Settings → Player → "60 fps videos": [AUTO] (the default) watches how many pictures the window really draws a second and switches to every second
 * picture for the rest of that video when it is under [SHARE] of the video's rate for [STRIKES] windows of [WINDOW_MS] in a row (a faster screen never does);
 * [ON] always; [OFF] never. Pure logic, so it is tested without a tablet: the player gives it the clock, the window's frame count and what is playing.
 */
class HalfRate {
    companion object {
        const val AUTO = ""
        const val ON = "on"
        const val OFF = "off"
        /** a video this fast (frames a second) or more is a candidate: 50, 59.94 and 60 qualify, 30 and 29.97 never do */
        const val MIN_FPS = 48f
        const val WINDOW_MS = 3_000L
        const val STRIKES = 2
        const val SHARE = 0.8

        fun eligible(fps: Float, textureView: Boolean): Boolean = textureView && fps >= MIN_FPS

        /**
         * Whether the picture with this time stamp is one of the second ones, which are left out: the picture's number in the video's own frame count, rounded,
         * is odd. Rounding takes up the small jitter of the time stamps. A picture that is kept always has its neighbours left out, so the gaps are even.
         */
        fun leaveOut(presentationUs: Long, fps: Float): Boolean {
            if (fps <= 0f) return false
            return Math.round(presentationUs.toDouble() * fps / 1_000_000.0) and 1L == 1L
        }
    }

    @Volatile var mode: String = AUTO
    @Volatile var active = false
        private set

    private var since = -1L
    private var framesThen = 0L
    private var strikes = 0

    /** a new video, or a new surface: judge from the start */
    fun reset() { active = false; since = -1L; strikes = 0 }

    /** whether pictures are being left out now (read for every picture, on the player's own thread) */
    fun wants(fps: Float, textureView: Boolean): Boolean = eligible(fps, textureView) && when (mode) { ON -> true; OFF -> false; else -> active }

    /**
     * Called by the player's own position clock (twice a second while it plays), no extra wake-up. [windowFrames] is how many frames the window has drawn
     * in all so far; [playing] is false while it is paused or loading, which starts the count again.
     */
    fun tick(nowMs: Long, windowFrames: Long, playing: Boolean, fps: Float, textureView: Boolean) {
        if (mode != AUTO || active || !eligible(fps, textureView) || !playing) { since = -1L; strikes = 0; return }
        if (since < 0) { since = nowMs; framesThen = windowFrames; return }
        val span = nowMs - since
        if (span < WINDOW_MS) return
        val perSecond = (windowFrames - framesThen) * 1000.0 / span
        strikes = if (perSecond < SHARE * fps) strikes + 1 else 0
        since = nowMs; framesThen = windowFrames
        if (strikes >= STRIKES) active = true
    }
}
