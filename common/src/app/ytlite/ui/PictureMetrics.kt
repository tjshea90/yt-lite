package app.ytlite.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A picture's brightness only: one byte a pixel (0 to 255), row after row. The picture test (PerfPictures.kt) measures sharpness and likeness on this: the eye
 * judges an edge by its brightness first, and a byte a pixel keeps a 1080p frame at 2 MB, which is what a 2 GB tablet's heap can afford while a video plays.
 */
class Plane(val w: Int, val h: Int, val v: ByteArray) {
    init { require(w > 0 && h > 0 && v.size == w * h) { "a $w x $h plane needs ${w * h} bytes, not ${v.size}" } }

    fun at(x: Int, y: Int): Int = v[y * w + x].toInt() and 0xFF
}

/** what [PictureMetrics.measure] says of a shown picture against a reference of the same size */
class Measure(
    /** [PictureMetrics.detail] of the shown picture over that of the reference: 1.0 equally sharp, below 1 softer, above 1 more edge than the reference (also what ringing, noise or aliasing add) */
    val sharpness: Double,
    /** structural similarity, 1.0 = the same picture ([PictureMetrics.ssim]) */
    val ssim: Double,
    /** peak signal to noise, in dB; [PictureMetrics.PSNR_SAME] when the two are equal ([PictureMetrics.psnr]) */
    val psnr: Double,
    /** [PictureMetrics.fine] of the shown picture over that of the reference: the share of the pixel-to-pixel texture that is left (NaN when the reference has none) */
    val fineness: Double = Double.NaN,
)

/**
 * A picture's mean red, green and blue in levels (0 to 255), or the difference of two of them (a still minus the reference's, the own picture's minus the TextureView's).
 * Brightness alone cannot tell a picture that went through another colour matrix from the same one: BT.601 against BT.709 moves red and green by several levels in a
 * teal scene and leaves the brightness likeness at 0.996.
 */
class Rgb(val r: Double, val g: Double, val b: Double) {
    operator fun minus(o: Rgb): Rgb = Rgb(r - o.r, g - o.g, b - o.b)

    /** the largest of the three, in levels, whatever its sign */
    val biggest: Double get() = max(abs(r), max(abs(g), abs(b)))

    val isNaN: Boolean get() = r.isNaN() || g.isNaN() || b.isNaN()
}

/**
 * The numbers the picture test's report is made of, on [Plane]s: pure functions, checked on a computer against numpy and PIL (PictureMetricsTest), because the tablet
 * can only run them, not tell whether they are right.
 *
 * - [resize] is the reference scaler: Lanczos-3 with the kernel widened by the reduction (what PIL and ImageMagick call LANCZOS), separable, no mip maps. The screen's own
 *   scaler (the GPU's bilinear sampling) is what is being judged against it.
 * - [detail] is the mean strength of the picture's edges (Sobel), [measure]'s sharpness the ratio of two of them.
 * - [ssim] and [psnr] say how near a picture is to a reference.
 */
object PictureMetrics {
    /** what [psnr] says for two equal pictures (the true value is infinite) */
    const val PSNR_SAME = 99.0

    /** [argb] (android.graphics.Color ints, row after row) as BT.709 brightness: (54 R + 183 G + 19 B) / 256, rounded */
    fun lumaOf(argb: IntArray, w: Int, h: Int): Plane {
        require(argb.size >= w * h) { "${argb.size} pixels for $w x $h" }
        val out = ByteArray(w * h)
        for (i in 0 until w * h) {
            val c = argb[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            out[i] = ((54 * r + 183 * g + 19 * b + 128) shr 8).toByte()
        }
        return Plane(w, h, out)
    }

    private fun lanczos3(x: Double): Double {
        val a = abs(x)
        if (a >= 3.0) return 0.0
        if (a < 1e-9) return 1.0
        val px = PI * a
        return 3.0 * sin(px) * sin(px / 3.0) / (px * px)
    }

    /** for each of [dst] output positions along an axis of [src] pixels: the first input it reads, how many, and their weights (stride [stride] apart) */
    private class Taps(val stride: Int, val first: IntArray, val count: IntArray, val weight: FloatArray)

    private fun taps(src: Int, dst: Int): Taps {
        val scale = src.toDouble() / dst
        // shrinking widens the kernel so that every input pixel counts (no aliasing); enlarging keeps it
        val widen = max(1.0, scale)
        val support = 3.0 * widen
        val stride = ceil(2.0 * support).toInt() + 2
        val first = IntArray(dst)
        val count = IntArray(dst)
        val weight = FloatArray(dst * stride)
        for (i in 0 until dst) {
            val center = (i + 0.5) * scale
            val lo = max(0, (center - support + 0.5).toInt())
            val hi = min(src, (center + support + 0.5).toInt())
            var sum = 0.0
            for (j in lo until hi) {
                val wt = lanczos3((j + 0.5 - center) / widen)
                weight[i * stride + (j - lo)] = wt.toFloat()
                sum += wt
            }
            // the kernel is cut off at the picture's edges: what is left is made to add up to 1 again
            if (sum != 0.0) for (k in 0 until hi - lo) weight[i * stride + k] = (weight[i * stride + k] / sum).toFloat()
            first[i] = lo
            count[i] = max(0, hi - lo)
        }
        return Taps(stride, first, count, weight)
    }

    /** [src] scaled to [w] x [h] by Lanczos-3 (up or down); the same plane when it already has that size */
    fun resize(src: Plane, w: Int, h: Int): Plane {
        require(w > 0 && h > 0) { "a $w x $h picture" }
        if (src.w == w && src.h == h) return src
        val tx = taps(src.w, w)
        val ty = taps(src.h, h)
        // horizontal pass: every source row to the output width, in floats (rounding once, at the end)
        val mid = FloatArray(w * src.h)
        for (y in 0 until src.h) {
            val row = y * src.w
            val o = y * w
            for (x in 0 until w) {
                val t0 = tx.first[x]
                val wo = x * tx.stride
                var acc = 0f
                for (k in 0 until tx.count[x]) acc += (src.v[row + t0 + k].toInt() and 0xFF) * tx.weight[wo + k]
                mid[o + x] = acc
            }
        }
        // vertical pass: a row of the output is a weighted sum of whole rows of `mid`, added row by row (reads run along memory)
        val out = ByteArray(w * h)
        val acc = FloatArray(w)
        for (y in 0 until h) {
            acc.fill(0f)
            val t0 = ty.first[y]
            val wo = y * ty.stride
            for (k in 0 until ty.count[y]) {
                val wt = ty.weight[wo + k]
                val r = (t0 + k) * w
                for (x in 0 until w) acc[x] += mid[r + x] * wt
            }
            val o = y * w
            for (x in 0 until w) out[o + x] = (acc[x] + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return Plane(w, h, out)
    }

    /**
     * How much edge the picture has: the mean Sobel gradient strength over its inside (the one-pixel border left out), divided by 8 so that it reads as about the
     * brightness step between neighbouring pixels. A natural frame at HD size is a few levels; a flat one under one.
     */
    fun detail(p: Plane): Double {
        if (p.w < 3 || p.h < 3) return 0.0
        val w = p.w
        val v = p.v
        var sum = 0.0
        for (y in 1 until p.h - 1) {
            var i = y * w + 1
            for (x in 1 until w - 1) {
                val a = v[i - w - 1].toInt() and 0xFF
                val b = v[i - w].toInt() and 0xFF
                val c = v[i - w + 1].toInt() and 0xFF
                val d = v[i - 1].toInt() and 0xFF
                val f = v[i + 1].toInt() and 0xFF
                val g = v[i + w - 1].toInt() and 0xFF
                val h = v[i + w].toInt() and 0xFF
                val k = v[i + w + 1].toInt() and 0xFF
                val gx = (c + 2 * f + k) - (a + 2 * d + g)
                val gy = (g + 2 * h + k) - (a + 2 * b + c)
                sum += sqrt((gx * gx + gy * gy).toDouble())
                i++
            }
        }
        return sum / ((p.w - 2).toLong() * (p.h - 2)) / 8.0
    }

    /** [detail] of [shown] over [detail] of [reference]; NaN when the reference has no edges at all (a ratio of nothing) */
    fun sharpness(shown: Plane, reference: Plane): Double {
        val r = detail(reference)
        return if (r < 1e-9) Double.NaN else detail(shown) / r
    }

    private const val C1 = 6.5025   // (0.01 * 255)^2
    private const val C2 = 58.5225  // (0.03 * 255)^2

    /**
     * Structural similarity of two pictures of one size: the mean over 8 x 8 windows, every 4 pixels, of Wang's index on brightness (uniform window, population
     * variance; 1.0 is the same picture, lower is further away). NaN when the pictures are smaller than one window.
     */
    fun ssim(a: Plane, b: Plane): Double {
        require(a.w == b.w && a.h == b.h) { "${a.w}x${a.h} against ${b.w}x${b.h}" }
        val win = 8
        val step = 4
        if (a.w < win || a.h < win) return Double.NaN
        val w = a.w
        var total = 0.0
        var n = 0
        var y0 = 0
        while (y0 + win <= a.h) {
            var x0 = 0
            while (x0 + win <= w) {
                var sa = 0; var sb = 0; var saa = 0; var sbb = 0; var sab = 0
                for (dy in 0 until win) {
                    var i = (y0 + dy) * w + x0
                    for (dx in 0 until win) {
                        val p = a.v[i].toInt() and 0xFF
                        val q = b.v[i].toInt() and 0xFF
                        sa += p; sb += q; saa += p * p; sbb += q * q; sab += p * q
                        i++
                    }
                }
                val cnt = (win * win).toDouble()
                val ma = sa / cnt
                val mb = sb / cnt
                val va = saa / cnt - ma * ma
                val vb = sbb / cnt - mb * mb
                val cov = sab / cnt - ma * mb
                total += ((2 * ma * mb + C1) * (2 * cov + C2)) / ((ma * ma + mb * mb + C1) * (va + vb + C2))
                n++
                x0 += step
            }
            y0 += step
        }
        return total / n
    }

    /** peak signal to noise ratio in dB (255 as the peak); [PSNR_SAME] for two equal pictures */
    fun psnr(a: Plane, b: Plane): Double {
        require(a.w == b.w && a.h == b.h) { "${a.w}x${a.h} against ${b.w}x${b.h}" }
        var sq = 0L
        for (i in a.v.indices) {
            val d = (a.v[i].toInt() and 0xFF) - (b.v[i].toInt() and 0xFF)
            sq += d * d
        }
        if (sq == 0L) return PSNR_SAME
        return min(PSNR_SAME, 10.0 * log10(255.0 * 255.0 / (sq.toDouble() / a.v.size)))
    }

    /** the mean absolute difference of brightness, in levels (0 to 255) */
    fun meanAbsDiff(a: Plane, b: Plane): Double {
        require(a.w == b.w && a.h == b.h) { "${a.w}x${a.h} against ${b.w}x${b.h}" }
        var sum = 0L
        for (i in a.v.indices) sum += abs((a.v[i].toInt() and 0xFF) - (b.v[i].toInt() and 0xFF))
        return sum.toDouble() / a.v.size
    }

    /**
     * The mean strength of the finest detail: the mean of the absolute 4-neighbour Laplacian (4 c - up - down - left - right) over the inside of the picture, in levels.
     * [detail] (Sobel) weighs the edges the eye sees first and loses little when a picture is scaled up from a smaller stream (95 % at 480p shown on 720p's size); this one
     * weighs the pixel-to-pixel texture, which a smaller or more compressed stream loses first (79 % for the same two pictures).
     */
    fun fine(p: Plane): Double {
        if (p.w < 3 || p.h < 3) return 0.0
        val w = p.w
        val v = p.v
        var sum = 0L
        for (y in 1 until p.h - 1) {
            var i = y * w + 1
            for (x in 1 until w - 1) {
                val c = v[i].toInt() and 0xFF
                val l = (v[i - w].toInt() and 0xFF) + (v[i + w].toInt() and 0xFF) + (v[i - 1].toInt() and 0xFF) + (v[i + 1].toInt() and 0xFF) - 4 * c
                sum += abs(l)
                i++
            }
        }
        return sum.toDouble() / ((p.w - 2).toLong() * (p.h - 2))
    }

    /** [fine] of [shown] over [fine] of [reference]; NaN when the reference has no texture at all */
    fun fineness(shown: Plane, reference: Plane): Double {
        val r = fine(reference)
        return if (r < 1e-9) Double.NaN else fine(shown) / r
    }

    /** adds the red, green and blue of the first [n] pixels of [argb] (android.graphics.Color ints) to [into] (three sums); [rgbOf] makes the means at the end */
    fun addColour(argb: IntArray, n: Int, into: LongArray) {
        require(into.size >= 3 && argb.size >= n) { "${argb.size} pixels for $n, ${into.size} sums" }
        var r = 0L
        var g = 0L
        var b = 0L
        for (i in 0 until n) {
            val c = argb[i]
            r += (c shr 16) and 0xFF
            g += (c shr 8) and 0xFF
            b += c and 0xFF
        }
        into[0] += r; into[1] += g; into[2] += b
    }

    /** the means of three sums made by [addColour] over [pixels] pixels */
    fun rgbOf(sums: LongArray, pixels: Long): Rgb {
        if (pixels <= 0L) return Rgb(Double.NaN, Double.NaN, Double.NaN)
        return Rgb(sums[0].toDouble() / pixels, sums[1].toDouble() / pixels, sums[2].toDouble() / pixels)
    }

    /** [shown] against [reference] (the same size): the numbers of [Measure] */
    fun measure(shown: Plane, reference: Plane): Measure =
        Measure(sharpness(shown, reference), ssim(shown, reference), psnr(shown, reference), fineness(shown, reference))

    /** the width both pictures are cut down to for [sameMoment] */
    const val COARSE_W = 160

    /** the likeness of two pictures that may differ in size, judged at 160 pixels wide: fine detail is gone, what is left is where things are */
    fun coarseSsim(a: Plane, b: Plane): Double {
        val h = max(8, (COARSE_W.toDouble() * a.h / a.w).roundToInt())
        return ssim(resize(a, COARSE_W, h), resize(b, COARSE_W, h))
    }

    /**
     * Whether two pictures show the same moment of a video (two streams of it, two paths to the screen): at 160 pixels wide the likeness is at least [SAME_MOMENT].
     * One frame apart in a moving scene is not enough; the same frame in two codecs and sizes is.
     */
    fun sameMoment(a: Plane, b: Plane): Boolean = coarseSsim(a, b) >= SAME_MOMENT

    /** a first guess, to be set by the first report (which prints the lowest likeness that counted): the coarse likeness from which two pictures count as one moment */
    const val SAME_MOMENT = 0.96

    /** the middle of [xs] (the mean of the two middle ones for an even count); NaN for none, ignoring NaN entries */
    fun median(xs: List<Double>): Double {
        val s = xs.filter { !it.isNaN() }.sorted()
        if (s.isEmpty()) return Double.NaN
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }
}
