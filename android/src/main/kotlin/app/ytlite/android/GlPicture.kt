package app.ytlite.android

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The sharp picture without redrawing the window (Settings → Own sharp picture, experimental, off by default).
 *
 * Why: the 1.9.0 report shows that a TextureView costs the window 17 ms (full screen) to 28 ms (video page) of work for EVERY video picture, so the window path tops
 * out near 46 pictures a second in full screen and about 31 on the page; a SurfaceView shows the same 720p60 video flawlessly (58.8 a second, none dropped) because
 * the window draws nothing. The TextureView looks sharper because the GPU samples the decoder's picture; this class keeps that and moves it out of the window:
 * the decoder (ExoPlayer, through [decoderSurface]) fills a SurfaceTexture that THIS class owns, on a thread of its own; every picture is drawn by the GPU
 * (bilinear, as the TextureView's) onto the Surface of an ordinary SurfaceView, stamped with the time Media3 chose for it (`eglPresentationTimeANDROID`), so the
 * display hardware shows it at that refresh, exactly as it does a picture sent straight to a SurfaceView. The window is not redrawn for it.
 *
 * Safety: any failure (no EGL, a shader that will not compile, GL errors while drawing, a swap that keeps failing) is reported once to [onFailed] (with this renderer, so a
 * late report of a renderer that was let go is not taken for the next one), which makes the
 * player show the video the plain way (SurfaceView); a marker file around the two risky moments (start, first picture) lets the next run see that the app stopped
 * for good there ([crashedBefore]) and switch this off. All GL work is on the thread of this class; [setWindow] waits (at most 0.4 s) only when a window is taken away,
 * because the system wants the surface let go of when `surfaceDestroyed` returns. Nothing here has run on the tablet.
 */
internal class GlPicture(private val dir: File, private val onFailed: (GlPicture, String) -> Unit) {
    companion object {
        private const val MARKER = "glpicture.trying"
        /** written by TubeApp after a first crash (off for that run); see M32 F16 */
        const val STRIKE = "glpicture.strike"
        private const val FAILS_MAX = 3
        /** a picture whose time is further ahead than this (or further behind than [BEHIND_NS]) is shown at once: Media3 never hands one over more than 50 ms early */
        private const val AHEAD_NS = 250_000_000L
        private const val BEHIND_NS = 5_000_000_000L

        /** why the renderer was switched off on this run, for the report: "" when it was not */
        @Volatile var crashNote = ""

        /** true when the app stopped for good while the renderer was starting or drawing its first picture on an earlier run (the marker is cleared) */
        fun crashedBefore(dir: File): Boolean = runCatching { File(dir, MARKER).let { f -> f.exists().also { if (it) f.delete() } } }.getOrDefault(false)

        const val VERTEX = "uniform mat4 uTexMatrix;\n" +
            "attribute vec4 aPosition;\n" +
            "attribute vec4 aTexCoord;\n" +
            "varying vec2 vTexCoord;\n" +
            "void main() {\n" +
            "    gl_Position = aPosition;\n" +
            "    vTexCoord = (uTexMatrix * aTexCoord).xy;\n" +
            "}\n"

        // highp where the chip has it (the texture coordinates of a 1280 pixel wide picture need more than half-float precision, or the picture shimmers);
        // the colour conversion of the decoder's YUV picture is the driver's, as it is for a TextureView
        const val FRAGMENT = "#extension GL_OES_EGL_image_external : require\n" +
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\n" +
            "precision highp float;\n" +
            "#else\n" +
            "precision mediump float;\n" +
            "#endif\n" +
            "varying vec2 vTexCoord;\n" +
            "uniform samplerExternalOES uTexture;\n" +
            "void main() {\n" +
            "    gl_FragColor = texture2D(uTexture, vTexCoord);\n" +
            "}\n"

        fun describe(e: Throwable) = e.javaClass.simpleName + (e.message?.let { ": " + it.take(160) } ?: "")
    }

    /** (counting starts now: a video that was loaded before this renderer was made never calls reset) */
    val stats = GlStats().also { it.reset(android.os.SystemClock.elapsedRealtime()) }
    /** the surface the decoder draws on (null until the start has finished); given to ExoPlayer with setVideoSurface */
    @Volatile var decoderSurface: Surface? = null; private set
    /** why it stopped working, null while it works */
    @Volatile var failure: String? = null; private set
    private val ready = CountDownLatch(1)
    @Volatile private var started = false
    @Volatile private var released = false

    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    // the thread's own (only touched there)
    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var cfg: EGLConfig? = null
    private var pbuf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var win: EGLSurface = EGL14.EGL_NO_SURFACE
    private var winSurface: Surface? = null
    private var tex = 0
    private var prog = 0
    private var aPos = 0
    private var aTex = 0
    private var uMat = 0
    private var uTexture = 0
    private var st: SurfaceTexture? = null
    private val mat = FloatArray(16)
    private val size = IntArray(2)
    private val pos: FloatBuffer = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texCoords: FloatBuffer = floats(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    private var canStamp = true
    private var haveFrame = false
    private var firstDone = false
    /** the first picture has been taken from the decoder without the app stopping (with or without a window) */
    private var texOk = false
    private var guardOn = false
    private var fails = 0
    /** when the last picture's work ended ([System.nanoTime], 0 = none yet): the gap before the next one says whether the thread had a rest */
    private var lastEndNs = 0L

    private fun floats(a: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

    private fun guard(on: Boolean) {
        runCatching { val f = File(dir, MARKER); if (on) f.writeText("1") else f.delete() }
    }

    /** the marker (see the class comment) is on disk before the first picture is taken from the decoder and drawn, once, and off again as soon as the call has come back */
    private fun arm() { if (!firstDone && !guardOn) { guardOn = true; guard(true) } }
    private fun disarm() { if (guardOn) { guardOn = false; guard(false) } }

    /** starts the thread and sets everything up on it; returns at once ([awaitReady] says when it is done) */
    fun start() {
        val h: Handler
        synchronized(this) {
            if (started || released) return
            started = true
            val t = HandlerThread("gl-picture", Process.THREAD_PRIORITY_DISPLAY)
            t.start()
            thread = t
            h = Handler(t.looper)
            handler = h
        }
        h.post {
            guard(true)
            try {
                init(h)
                guard(false)
            } catch (e: Throwable) {
                guard(false)
                fail("start: " + describe(e))
            } finally {
                ready.countDown()
            }
        }
    }

    /** true when the start has finished and worked */
    fun awaitReady(ms: Long): Boolean = runCatching { ready.await(ms, TimeUnit.MILLISECONDS) && failure == null && decoderSurface != null }.getOrDefault(false)

    private fun init(h: Handler) {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (dpy == EGL14.EGL_NO_DISPLAY) error("EGL has no display")
        val v = IntArray(2)
        // (the display is shared with the window's own renderer: initialised again here, never terminated)
        if (!EGL14.eglInitialize(dpy, v, 0, v, 1)) error("eglInitialize failed")
        // (libEGL of Android itself offers it, so the chip's driver is not asked; if it is missing anyway, pictures are shown as soon as they are drawn and the report says so)
        val ext = EGL14.eglQueryString(dpy, EGL14.EGL_EXTENSIONS) ?: ""
        canStamp = ext.contains("EGL_ANDROID_presentation_time")
        if (!canStamp) stats.note = "the driver lists no EGL_ANDROID_presentation_time: every picture was shown as soon as it was drawn, not at its time"
        val attrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, 0, EGL14.EGL_STENCIL_SIZE, 0,
            EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        if (!EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0) || n[0] == 0 || cfgs[0] == null) error("no GL ES 2 configuration for a window")
        cfg = cfgs[0]
        ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        if (ctx == EGL14.EGL_NO_CONTEXT) error("eglCreateContext failed (0x" + Integer.toHexString(EGL14.eglGetError()) + ")")
        pbuf = EGL14.eglCreatePbufferSurface(dpy, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (pbuf == EGL14.EGL_NO_SURFACE) error("eglCreatePbufferSurface failed (0x" + Integer.toHexString(EGL14.eglGetError()) + ")")
        if (!EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)) error("eglMakeCurrent failed (0x" + Integer.toHexString(EGL14.eglGetError()) + ")")

        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        tex = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT)
        prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) error("the shader program did not link: " + (GLES20.glGetProgramInfoLog(prog) ?: "").take(200))
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        aPos = GLES20.glGetAttribLocation(prog, "aPosition")
        aTex = GLES20.glGetAttribLocation(prog, "aTexCoord")
        uMat = GLES20.glGetUniformLocation(prog, "uTexMatrix")
        uTexture = GLES20.glGetUniformLocation(prog, "uTexture")
        if (aPos < 0 || aTex < 0 || uMat < 0 || uTexture < 0) error("the shader program lacks an input")
        checkGl("setting up")

        val s = SurfaceTexture(tex)
        s.setOnFrameAvailableListener({ onFrame() }, h)
        st = s
        decoderSurface = Surface(s)
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        if (s == 0) error("glCreateShader failed")
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = (GLES20.glGetShaderInfoLog(s) ?: "").take(200)
            GLES20.glDeleteShader(s)
            error("a shader did not compile: $log")
        }
        return s
    }

    private fun checkGl(what: String) {
        val e = GLES20.glGetError()
        if (e != GLES20.GL_NO_ERROR) error("GL error 0x" + Integer.toHexString(e) + " while " + what)
    }

    /** the picture that just arrived: taken from the decoder, drawn, stamped with its time and handed to the screen's buffer */
    private fun onFrame() {
        val s = st ?: return
        if (released) return
        // after a failure the pictures still arriving are taken from the decoder and thrown away: a SurfaceTexture nobody empties stops the decoder, and the player
        // (which is changing over to the plain view on the main thread) would wait for it
        if (failure != null) { runCatching { s.updateTexImage() }; return }
        try {
            // the two calls a driver could stop the app in are covered: the first picture taken from the decoder, and the first one drawn into a window (so a long run
            // without a window, a video played in the background, writes the marker no more than once)
            if (!texOk || win != EGL14.EGL_NO_SURFACE) arm()
            val t0 = System.nanoTime()
            val gapUs = if (lastEndNs > 0L) ((t0 - lastEndNs) / 1000L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt() else -1
            val c0 = Debug.threadCpuTimeNanos()
            s.updateTexImage()
            val c1 = Debug.threadCpuTimeNanos()
            texOk = true
            val t1 = System.nanoTime()
            haveFrame = true
            val w = win
            // (no window: the picture is taken and thrown away; the marker is let go, the next picture arms it again while no picture has been drawn)
            if (w == EGL14.EGL_NO_SURFACE) { disarm(); stats.noWindowPicture(); lastEndNs = t1; return }
            val ts = s.timestamp
            s.getTransformMatrix(mat)
            drawQuad(w)
            val t2 = System.nanoTime()
            // the time Media3 chose for this picture (System.nanoTime's clock): the display hardware holds it until that refresh. A time that cannot be right is not used
            val delta = ts - t2
            val stamped = canStamp && ts > 0L && delta < AHEAD_NS && delta > -BEHIND_NS
            if (stamped) EGLExt.eglPresentationTimeANDROID(dpy, w, ts) else if (canStamp && ts > 0L) stats.unstampedPicture()
            val swapped = EGL14.eglSwapBuffers(dpy, w)
            val t3 = System.nanoTime()
            if (!swapped) { lastEndNs = 0L; onSwapFailed(); return }
            // (the thread's own processor time inside the update: -1 when the system does not say)
            val cpuUs = if (c0 >= 0L && c1 >= c0) ((c1 - c0) / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else -1
            stats.picture(((t1 - t0) / 1000L).toInt(), ((t2 - t1) / 1000L).toInt(), ((t3 - t2) / 1000L).toInt(), if (stamped) (delta / 1000L).coerceIn(-1_000_000L, 1_000_000L).toInt() else null, cpuUs, gapUs)
            lastEndNs = t3
            // (the marker stays until a first picture has been drawn without a GL error: a driver that only complains is not a crash, and three complaints in a row end in fail())
            if (!firstDone) {
                checkGl("drawing the first picture"); firstDone = true; disarm()
                // M32 F16: the strike of an earlier crash is forgotten only once a picture was really drawn (a run that played no video kept it)
                runCatching { File(dir, STRIKE).delete() }
            }
            fails = 0
        } catch (e: Throwable) {
            lastEndNs = 0L      // (the gap to the next picture would count the time this one spent failing)
            stats.error()
            if (++fails >= FAILS_MAX) fail("drawing: " + describe(e))
        }
    }

    /** the whole window with the picture: the quad covers every pixel, so the buffer's old contents are cleared first (a tile-based chip then never loads them) */
    private fun drawQuad(w: EGLSurface) {
        EGL14.eglQuerySurface(dpy, w, EGL14.EGL_WIDTH, size, 0)
        EGL14.eglQuerySurface(dpy, w, EGL14.EGL_HEIGHT, size, 1)
        GLES20.glViewport(0, 0, size[0], size[1])
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glUniform1i(uTexture, 0)
        GLES20.glUniformMatrix4fv(uMat, 1, false, mat, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, pos)
        GLES20.glEnableVertexAttribArray(aTex)
        GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun onSwapFailed() {
        when (val err = EGL14.eglGetError()) {
            // the window went away under the swap (the page was left): wait for the next one
            EGL14.EGL_BAD_SURFACE, EGL14.EGL_BAD_NATIVE_WINDOW -> dropWindow()
            EGL14.EGL_CONTEXT_LOST -> fail("the GL context was lost")
            else -> { stats.error(); if (++fails >= FAILS_MAX) fail("eglSwapBuffers failed (0x" + Integer.toHexString(err) + ")") }
        }
    }

    /**
     * The picture on the screen is changed to [surface] (null: none now). With [wait] (the default when the window goes: [surface] null) the call returns only when
     * the old window's EGL surface is gone, 0.4 s at most: the system wants a SurfaceView's surface free when `surfaceDestroyed` returns.
     */
    fun setWindow(surface: Surface?, wait: Boolean = surface == null) {
        val h = handler ?: return
        if (failure != null || released) return
        val done = CountDownLatch(1)
        val posted = h.post {
            try { applyWindow(surface) } catch (e: Throwable) { fail("window: " + describe(e)) } finally { done.countDown() }
        }
        if (posted && wait) runCatching { done.await(400, TimeUnit.MILLISECONDS) }
    }

    private fun applyWindow(surface: Surface?) {
        if (surface != null && surface === winSurface && win != EGL14.EGL_NO_SURFACE) return
        dropWindow()
        if (surface == null || !surface.isValid) return
        val w = EGL14.eglCreateWindowSurface(dpy, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (w == null || w == EGL14.EGL_NO_SURFACE) {
            val err = EGL14.eglGetError()
            // the Surface was given up between the check above and now (the page was left, the screen went off): wait for the next one
            if (err == EGL14.EGL_BAD_NATIVE_WINDOW || err == EGL14.EGL_BAD_SURFACE) { stats.error(); return }
            error("eglCreateWindowSurface failed (0x" + Integer.toHexString(err) + ")")
        }
        if (!EGL14.eglMakeCurrent(dpy, w, w, ctx)) {
            val err = EGL14.eglGetError()
            EGL14.eglDestroySurface(dpy, w)
            EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)
            if (err == EGL14.EGL_BAD_NATIVE_WINDOW || err == EGL14.EGL_BAD_SURFACE) { stats.error(); return }
            error("eglMakeCurrent on the window failed (0x" + Integer.toHexString(err) + ")")
        }
        EGL14.eglSwapInterval(dpy, 1)
        win = w
        winSurface = surface
        drawAgain()
    }

    private fun dropWindow() {
        if (win == EGL14.EGL_NO_SURFACE) { winSurface = null; return }
        runCatching {
            EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)
            EGL14.eglDestroySurface(dpy, win)
        }
        win = EGL14.EGL_NO_SURFACE
        winSurface = null
    }

    /** the last picture again, for a window that is new or has a new size (a paused video would stay empty until the next picture otherwise) */
    fun redraw() {
        val h = handler ?: return
        if (failure != null || released) return
        h.post { try { drawAgain() } catch (e: Throwable) { stats.error() } }
    }

    private fun drawAgain() {
        val w = win
        val s = st
        if (w == EGL14.EGL_NO_SURFACE || s == null || !haveFrame || failure != null) return
        arm()
        s.getTransformMatrix(mat)
        drawQuad(w)
        if (EGL14.eglSwapBuffers(dpy, w)) {
            stats.redraw()
            // the call came back: the first draw into a window did not stop the app (a GL error is still looked at on the first picture of the video)
            if (!firstDone && GLES20.glGetError() == GLES20.GL_NO_ERROR) {
                firstDone = true
                runCatching { File(dir, STRIKE).delete() }      // M34 F17: as after a first picture in onFrame()
            }
            disarm()
        } else { disarm(); onSwapFailed() }
    }

    /** a new video is loaded (or the player stopped): the last picture of the old one must not be drawn again into a window that comes now */
    fun forget() {
        val h = handler ?: return
        if (released) return
        h.post { haveFrame = false; lastEndNs = 0L }
    }

    /**
     * A fresh external texture for the SurfaceTexture, made on the renderer's thread (where the pictures are taken, so none is taken half way): asked for each time a
     * decoder reports its output format, which is after the codec before it was drained and released and before the new one has released a picture. Why (1.14.0 to 1.14.2 picture reports, tuning doc 15): three times in three reports the first H.264 picture
     * after a VP9 stream of the SAME size was drawn with the VP9 stream's colours (about +4 red, +4.5 green of 255 off) while the window path never was; the renderer
     * and its one texture lived through the whole run, a different size cured it. The reading (INF): the driver keeps how it converts the picture with the texture
     * object while the buffers keep their size and format; a new texture object that is first given the OLD picture would keep it just the same, so the old
     * picture is let go too (see [renewTexture]). A failure while detaching or attaching ends the renderer at once (the SurfaceTexture is then without a texture); a
     * failure after that counts like a drawing error (three in a row end the renderer and the video goes on a plain SurfaceView, as for every other error here).
     */
    fun newTexture() {
        val h = handler ?: return
        if (released || failure != null) return
        h.post {
            if (released || failure != null) return@post
            try { renewTexture() } catch (e: Throwable) { stats.error(); if (++fails >= FAILS_MAX) fail("new texture: " + describe(e)) }
        }
    }

    /**
     * (on the renderer's thread, its context current) detach the SurfaceTexture, which deletes the old texture object, and attach it to a new one. Android 10's
     * GLConsumer::attachToContext binds the CURRENT buffer (the old stream's last picture) to the new texture, which would hand the new texture the very state it is
     * made to lose, so releaseTexImage() follows: it gives that buffer back to the decoder's queue and binds the 1x1 stand-in the system keeps for it, and the next
     * real picture is then the first image of a new kind this texture sees (read in GLConsumer.cpp, android-10.0.0_r47; not run on the tablet). The picture on the
     * screen stays (the window is not touched); [haveFrame] is off so a redraw does not draw the stand-in. The marker (class comment) is up meanwhile: a driver that
     * stops the app in these calls finds the renderer switched off at the next start, and now that it is on by default that matters on every video.
     */
    private fun renewTexture() {
        val s = st ?: return
        val mine = !guardOn
        if (mine) guard(true)
        try {
            // (an old error is not this texture's. At most 16 reads: a driver that keeps saying the context is lost would hold this thread for ever)
            var reads = 0
            while (GLES20.glGetError() != GLES20.GL_NO_ERROR && ++reads < 16) { /* read away */ }
            val ids = IntArray(1)
            try {
                s.detachFromGLContext()
                GLES20.glGenTextures(1, ids, 0)
                s.attachToGLContext(ids[0])
            } catch (e: Throwable) {
                // (the SurfaceTexture has no texture now: nothing more can be taken from the decoder through it)
                stats.error(); fail("new texture: " + describe(e)); return
            }
            tex = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            // (a failure here leaves the fresh texture with the old picture bound: still better than none, and not an error of the renderer)
            runCatching { s.releaseTexImage(); haveFrame = false }.onFailure { stats.error() }
            checkGl("making a new texture")
        } finally { if (mine) guard(false) }
    }

    /** it stopped working: the window's EGL surface is let go (the plain picture needs the Surface free), then [onFailed] is told once, on the main thread */
    private fun fail(reason: String) {
        synchronized(this) { if (failure != null) return; failure = reason }
        guard(false)
        val h = handler
        val tell = { if (!released) Handler(Looper.getMainLooper()).post { onFailed(this, reason) }; Unit }
        if (h != null && Looper.myLooper() != h.looper) h.post { runCatching { dropWindow() }; tell() }
        else { runCatching { dropWindow() }; tell() }
    }

    /** everything let go (the player must no longer use [decoderSurface]) */
    fun release() {
        synchronized(this) { if (released) return; released = true }
        val h = handler
        val t = thread
        if (h != null && t != null) {
            val done = CountDownLatch(1)
            if (h.post { try { cleanup() } finally { done.countDown() } }) runCatching { done.await(500, TimeUnit.MILLISECONDS) }
            t.quitSafely()
        }
        guard(false)
    }

    private fun cleanup() {
        runCatching { st?.setOnFrameAvailableListener(null) }
        runCatching { dropWindow() }
        runCatching {
            if (dpy != EGL14.EGL_NO_DISPLAY && ctx != EGL14.EGL_NO_CONTEXT && pbuf != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(dpy, pbuf, pbuf, ctx)
                if (prog != 0) GLES20.glDeleteProgram(prog)
                if (tex != 0) GLES20.glDeleteTextures(1, intArrayOf(tex), 0)
            }
        }
        runCatching { decoderSurface?.release() }
        runCatching { st?.release() }
        decoderSurface = null
        st = null
        runCatching {
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (pbuf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, pbuf)
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
            }
        }
        pbuf = EGL14.EGL_NO_SURFACE
        ctx = EGL14.EGL_NO_CONTEXT
    }
}
