package app.ytlite.android

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.PowerManager
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicReference

/**
 * Facts about the screen and the graphics driver for the report, because the video picture's smoothness and sharpness depend on them and nobody can read them
 * without a computer: the panel's refresh rate and modes (is it really 60 Hz?), and what the GL driver says it is and has (which Mali, whether the window can be
 * redrawn in part, whether the decoder's pictures can be sampled as they are). No personal data. Read once; a failure leaves a line saying so.
 */
object DisplayGpu {
    /** the panel: size, density, the refresh rate now and every mode it offers, HDR / wide colour, and whether the system has a sustained-performance mode */
    @Suppress("DEPRECATION")
    fun display(ctx: Context): String = runCatching {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val d = wm.defaultDisplay
        val modes = d.supportedModes.joinToString("; ") { "${it.physicalWidth}x${it.physicalHeight} at ${"%.2f".format(it.refreshRate)} Hz" }
        val hdr = d.hdrCapabilities?.supportedHdrTypes?.size ?: 0
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        "Panel: refresh ${"%.2f".format(d.refreshRate)} Hz now; modes: $modes; HDR types $hdr; wide colour gamut ${if (d.isWideColorGamut) "yes" else "no"}; " +
            "sustained-performance mode ${if (pm.isSustainedPerformanceModeSupported) "supported" else "not supported"}\n"
    }.getOrElse { "Panel: could not be read (${it.javaClass.simpleName})\n" }

    private val glText = AtomicReference<String?>(null)

    /** the graphics driver's identity and the few extensions that matter for video; read once through a throwaway context on a thread of its own (2 s limit) */
    fun gl(): String {
        glText.get()?.let { return it }
        val out = AtomicReference<String?>(null)
        val t = Thread({ out.set(readGl()) }, "gl-info").apply { priority = Thread.MIN_PRIORITY; isDaemon = true; start() }
        t.join(2_000)
        val text = out.get() ?: return "Graphics driver: not read within 2 s\n"
        glText.set(text)
        return text
    }

    /** the extensions asked for, in the order they matter, split by whether the driver lists them */
    internal fun present(all: String, wanted: List<String>): String {
        val have = all.split(' ').filter { it.isNotEmpty() }.toSet()
        val yes = wanted.filter { it in have }
        val no = wanted.filter { it !in have }
        return (if (yes.isEmpty()) "none of them" else yes.joinToString(" ")) + if (no.isEmpty()) "" else "; missing: " + no.joinToString(" ")
    }

    private val EGL_ASKED = listOf(
        "EGL_EXT_buffer_age", "EGL_KHR_partial_update", "EGL_KHR_swap_buffers_with_damage", "EGL_EXT_swap_buffers_with_damage",
        "EGL_ANDROID_native_fence_sync", "EGL_ANDROID_front_buffer_auto_refresh", "EGL_EXT_protected_content",
    )
    private val GL_ASKED = listOf(
        "GL_OES_EGL_image_external", "GL_OES_EGL_image_external_essl3", "GL_EXT_YUV_target", "GL_EXT_texture_filter_anisotropic",
        "GL_EXT_texture_format_BGRA8888", "GL_EXT_shader_framebuffer_fetch", "GL_ARM_shader_framebuffer_fetch", "GL_EXT_multisampled_render_to_texture",
        "GL_KHR_texture_compression_astc_ldr", "GL_OES_texture_float", "GL_EXT_texture_sRGB_decode",
    )

    private fun readGl(): String = runCatching {
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        // (an initialised display is shared with the window's own renderer: it is never terminated here)
        if (d == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(d, v, 0, v, 1)) return@runCatching "Graphics driver: EGL has no display\n"
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
        if (!EGL14.eglChooseConfig(d, attrs, 0, cfgs, 0, 1, n, 0) || n[0] == 0) return@runCatching "Graphics driver: no GL ES 2 configuration\n"
        val ctx = EGL14.eglCreateContext(d, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(d, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        try {
            if (!EGL14.eglMakeCurrent(d, surf, surf, ctx)) return@runCatching "Graphics driver: could not make a context current\n"
            val eglExt = EGL14.eglQueryString(d, EGL14.EGL_EXTENSIONS) ?: ""
            val glExt = GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: ""
            val size = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, it, 0) }[0]
            val units = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_IMAGE_UNITS, it, 0) }[0]
            "Graphics driver: ${GLES20.glGetString(GLES20.GL_RENDERER)} (${GLES20.glGetString(GLES20.GL_VENDOR)}), ${GLES20.glGetString(GLES20.GL_VERSION)}; " +
                "EGL ${v[0]}.${v[1]}; largest texture $size, $units texture units\n" +
                "  EGL extensions of interest: ${present(eglExt, EGL_ASKED)}\n  GL extensions of interest: ${present(glExt, GL_ASKED)}\n"
        } finally {
            EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surf != null && surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(d, surf)
            if (ctx != null && ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(d, ctx)
        }
    }.getOrElse { "Graphics driver: could not be read (${it.javaClass.simpleName})\n" }

    /** the graphics chip's way of working, timed (see [probeText]); run from the performance test only, about 8 s, on a thread and a throwaway surface of its own */
    fun probe(): String {
        val out = AtomicReference<String?>(null)
        val t = Thread({ out.set(runProbe()) }, "gpu-probe").apply { priority = Thread.NORM_PRIORITY; isDaemon = true; start() }
        t.join(15_000)
        return out.get() ?: "GPU probe: did not finish within 15 s\n"
    }

    /** the lines of the probe, from the timings in ms of each group of jobs; pure, so it is tested */
    internal fun probeText(size: String, cold: Double, followers: List<Double>, back: List<Double>, at60: List<Double>, at30: List<Double>, after: List<Double>): String {
        fun med(l: List<Double>) = if (l.isEmpty()) 0.0 else l.sorted()[l.size / 2]
        fun p90(l: List<Double>) = if (l.isEmpty()) 0.0 else l.sorted()[((l.size - 1) * 0.9).toInt()]
        fun f(d: Double) = "%.1f".format(d)
        return "GPU probe (the same pass over a $size surface each time, timed to its end): the first job after 1.5 s of idleness ${f(cold)} ms, the next ones ${followers.joinToString(", ") { f(it) }} ms; " +
            "back to back: ${f(med(back))} ms (90 % under ${f(p90(back))}); one job every 16.7 ms (a 60 Hz window): ${f(med(at60))} ms (90 % under ${f(p90(at60))}); " +
            "one every 33 ms: ${f(med(at30))} ms (90 % under ${f(p90(at30))}); back to back again afterwards: ${f(med(after))} ms. " +
            "A job that is slower at the sparser cadences means the chip rests and clocks down between jobs; one that is fast only back to back means it needs the load to speed up.\n"
    }

    private fun runProbe(): String = runCatching {
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        if (d == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(d, v, 0, v, 1)) return@runCatching "GPU probe: EGL has no display\n"
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE)
        if (!EGL14.eglChooseConfig(d, attrs, 0, cfgs, 0, 1, n, 0) || n[0] == 0) return@runCatching "GPU probe: no GL ES 2 configuration\n"
        val w = 1024
        val h = 600
        val ctx = EGL14.eglCreateContext(d, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surf = EGL14.eglCreatePbufferSurface(d, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        try {
            if (!EGL14.eglMakeCurrent(d, surf, surf, ctx)) return@runCatching "GPU probe: could not make a context current\n"
            val vs = shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 p; varying vec2 u; void main(){ u = p * 0.5 + 0.5; gl_Position = vec4(p, 0.0, 1.0); }")
            // a fixed amount of arithmetic per pixel: enough for a few ms on a small chip, no texture, no memory beyond the one write
            val fs = shader(GLES20.GL_FRAGMENT_SHADER, "precision mediump float; varying vec2 u; void main(){ float a = u.x; float b = u.y; " +
                "for (int i = 0; i < 24; i++) { a = a * 1.0003 + b * 0.5; b = b * 0.9997 - a * 0.25; } gl_FragColor = vec4(fract(a), fract(b), 0.5, 1.0); }")
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs); GLES20.glAttachShader(prog, fs); GLES20.glLinkProgram(prog)
            GLES20.glUseProgram(prog)
            val loc = GLES20.glGetAttribLocation(prog, "p")
            // one triangle that covers the whole surface
            val tri = java.nio.ByteBuffer.allocateDirect(6 * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)); position(0) }
            GLES20.glEnableVertexAttribArray(loc)
            GLES20.glVertexAttribPointer(loc, 2, GLES20.GL_FLOAT, false, 0, tri)
            GLES20.glViewport(0, 0, w, h)
            fun job(): Double {
                val t0 = System.nanoTime()
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
                GLES20.glFinish()
                return (System.nanoTime() - t0) / 1e6
            }
            fun every(ms: Double, count: Int): List<Double> {
                val out = ArrayList<Double>()
                var next = System.nanoTime()
                repeat(count) {
                    next += (ms * 1e6).toLong()
                    val wait = next - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                    out += job()
                }
                return out
            }
            job()                                  // the first ever run includes the compile and the first power-up: not the idle one below
            Thread.sleep(1_500)
            val cold = job()
            val followers = List(4) { job() }
            val back = List(30) { job() }
            val at60 = every(16.667, 40)
            val at30 = every(33.333, 30)
            val after = List(30) { job() }
            probeText("$w x $h", cold, followers, back, at60, at30, after)
        } finally {
            EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surf != null && surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(d, surf)
            if (ctx != null && ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(d, ctx)
        }
    }.getOrElse { "GPU probe: could not run (${it.javaClass.simpleName})\n" }

    private fun shader(type: Int, src: String): Int = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
}
