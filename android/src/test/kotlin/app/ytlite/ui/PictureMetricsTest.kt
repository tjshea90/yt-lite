package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The picture test's measuring (PictureMetrics.kt), checked against numpy and PIL: the constants come from `tools/picture_reference.py` (run it again to
 * make them), which builds the same synthetic pictures with an integer generator both languages run and measures them with code written separately.
 */
class PictureMetricsTest {
    /** the generator of tools/picture_reference.py: smooth waves, a block pattern of hard edges, a little noise */
    private fun synth(w: Int, h: Int, seed: Int): Plane {
        var s = seed
        val out = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            s = s * 1103515245 + 12345
            val noise = ((s ushr 16) and 0x7FFF) % 15 - 7
            val base = 128.0 + 55 * Math.sin(x * 0.045 + y * 0.021) + 35 * Math.sin(y * 0.093 - x * 0.017)
            val edge = if (((x / 41) + (y / 23)) % 2 == 0) 30 else 0
            out[y * w + x] = Math.floor(base + edge + noise + 0.5).toInt().coerceIn(0, 255).toByte()
        }
        return Plane(w, h, out)
    }

    /** a 3 x 3 box blur with the edge pixels repeated, rounded half up (the reference's box3) */
    private fun box3(p: Plane): Plane {
        val out = ByteArray(p.w * p.h)
        for (y in 0 until p.h) for (x in 0 until p.w) {
            var sum = 0
            for (dy in -1..1) for (dx in -1..1) sum += p.at((x + dx).coerceIn(0, p.w - 1), (y + dy).coerceIn(0, p.h - 1))
            out[y * p.w + x] = ((sum + 4) / 9).toByte()
        }
        return Plane(p.w, p.h, out)
    }

    private fun flat(w: Int, h: Int, level: Int) = Plane(w, h, ByteArray(w * h) { level.toByte() })

    private fun assertPlane(expected: IntArray, got: Plane, tolerance: Int, what: String) {
        assertEquals(what + " size", expected.size, got.v.size)
        var worst = 0
        var sum = 0.0
        for (i in expected.indices) {
            val d = Math.abs(expected[i] - got.at(i % got.w, i / got.w))
            worst = maxOf(worst, d)
            sum += d
        }
        // PIL rounds to 8 bits between its two passes and the weights to 22 bits; the Kotlin keeps floats until the end: they may differ by a level now and then
        assertTrue("$what: the largest difference is $worst levels (allowed $tolerance)", worst <= tolerance)
        assertTrue("$what: the mean difference is ${sum / expected.size} levels", sum / expected.size < 0.7)
    }

    @Test fun luma_follows_bt709_with_whole_numbers() {
        val px = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFF808080.toInt())
        val p = PictureMetrics.lumaOf(px, 6, 1)
        assertEquals(0, p.at(0, 0))
        assertEquals(255, p.at(1, 0))
        assertEquals(54, p.at(2, 0))
        assertEquals(182, p.at(3, 0))
        assertEquals(19, p.at(4, 0))
        assertEquals(128, p.at(5, 0))
    }

    @Test fun lanczos_reduction_matches_pil() {
        val got = PictureMetrics.resize(synth(48, 36, 7), 20, 15)
        assertPlane(DOWN, got, 3, "48x36 to 20x15")
    }

    @Test fun lanczos_enlargement_matches_pil() {
        val got = PictureMetrics.resize(synth(20, 15, 3), 32, 24)
        assertPlane(UP, got, 3, "20x15 to 32x24")
    }

    @Test fun lanczos_reduction_by_four_matches_pil() {
        val got = PictureMetrics.resize(synth(160, 90, 11), 40, 22)
        assertPlane(DOWN4, got, 3, "160x90 to 40x22")
    }

    @Test fun a_flat_picture_stays_flat_whatever_the_size() {
        for ((w, h) in listOf(7 to 5, 40 to 30, 33 to 61, 100 to 100)) {
            val r = PictureMetrics.resize(flat(64, 48, 201), w, h)
            for (i in r.v.indices) assertEquals("at $i of ${w}x$h", 201, r.v[i].toInt() and 0xFF)
        }
    }

    @Test fun the_same_size_is_the_same_plane() {
        val p = synth(30, 20, 1)
        assertSame(p, PictureMetrics.resize(p, 30, 20))
    }

    @Test fun a_one_pixel_checker_shrunk_by_two_is_mid_grey_everywhere() {
        // the two taps either side of an output pixel carry equal weight only when the kernel is centred on the boundary between two inputs: a half pixel off shows as stripes
        val w = 64
        val h = 48
        val checker = Plane(w, h, ByteArray(w * h) { i -> if ((i % w + i / w) % 2 == 0) 255.toByte() else 0 })
        val r = PictureMetrics.resize(checker, 32, 24)
        for (y in 4 until 20) for (x in 4 until 28) assertTrue("($x,$y) is ${r.at(x, y)}", r.at(x, y) in 126..129)
    }

    @Test fun detail_ssim_and_psnr_match_numpy() {
        val big = synth(400, 300, 1)
        val soft = box3(big)
        val other = synth(400, 300, 99)
        assertEquals(5.0724397875828515, PictureMetrics.detail(big), 1e-3)
        assertEquals(4.160917679686106, PictureMetrics.detail(soft), 1e-3)
        assertEquals(0.8202990777479274, PictureMetrics.sharpness(soft, big), 1e-3)
        assertEquals(0.8802641848817789, PictureMetrics.ssim(big, soft), 1e-4)
        assertEquals(33.375676438931514, PictureMetrics.psnr(big, soft), 1e-3)
        assertEquals(0.8421394805063296, PictureMetrics.ssim(big, other), 1e-4)
        assertEquals(32.407664030528856, PictureMetrics.psnr(big, other), 1e-3)
    }

    @Test fun fine_texture_matches_numpy_and_a_blur_loses_most_of_it() {
        val big = synth(400, 300, 1)
        val soft = box3(big)
        assertEquals(18.250033725675358, PictureMetrics.fine(big), 1e-3)
        assertEquals(3.3260851236046003, PictureMetrics.fine(soft), 1e-3)
        assertEquals(0.18225090285314066, PictureMetrics.fineness(soft, big), 1e-4)
        // a plain picture and one too small for a neighbourhood have none, and the share of nothing is not a number
        assertEquals(0.0, PictureMetrics.fine(flat(20, 20, 90)), 0.0)
        assertEquals(0.0, PictureMetrics.fine(flat(2, 9, 90)), 0.0)
        assertTrue(PictureMetrics.fineness(big, flat(20, 20, 90)).isNaN())
        assertEquals(1.0, PictureMetrics.fineness(big, big), 1e-12)
        // measure() carries it
        assertEquals(PictureMetrics.fineness(soft, big), PictureMetrics.measure(soft, big).fineness, 1e-12)
    }

    @Test fun mean_colour_is_the_mean_of_each_channel_over_all_strips() {
        fun px(r: Int, g: Int, b: Int, a: Int = 255) = (a shl 24) or (r shl 16) or (g shl 8) or b
        val sums = LongArray(3)
        // two strips; only the first n pixels of each count, and the alpha byte is ignored
        PictureMetrics.addColour(intArrayOf(px(10, 20, 30), px(20, 40, 60), px(0, 0, 0)), 2, sums)
        PictureMetrics.addColour(intArrayOf(px(255, 0, 100, a = 128), px(1, 2, 3), px(9, 9, 9)), 2, sums)
        assertEquals(listOf(286L, 62L, 193L), sums.toList())
        val m = PictureMetrics.rgbOf(sums, 4)
        assertEquals(71.5, m.r, 1e-12)
        assertEquals(15.5, m.g, 1e-12)
        assertEquals(48.25, m.b, 1e-12)
        assertTrue(PictureMetrics.rgbOf(sums, 0).isNaN)
        // a difference of two of them, whatever its sign
        val d = Rgb(3.8, -4.7, 0.4) - Rgb(0.0, 0.0, 0.0)
        assertEquals(4.7, d.biggest, 1e-12)
        assertEquals(3.8, (Rgb(10.0, 20.0, 30.0) - Rgb(6.2, 20.0, 31.0)).r, 1e-12)
        assertFalse(d.isNaN)
        assertTrue(Rgb(1.0, Double.NaN, 1.0).isNaN)
    }

    @Test fun sums_that_do_not_fit_are_refused() {
        try { PictureMetrics.addColour(IntArray(2), 3, LongArray(3)); fail("expected an error") } catch (e: IllegalArgumentException) { assertTrue(e.message!!, e.message!!.contains("2 pixels for 3")) }
        try { PictureMetrics.addColour(IntArray(3), 3, LongArray(2)); fail("expected an error") } catch (e: IllegalArgumentException) { assertTrue(e.message!!, e.message!!.contains("2 sums")) }
    }

    @Test fun equal_pictures_are_as_sharp_and_as_near_as_can_be() {
        val p = synth(200, 120, 5)
        val m = PictureMetrics.measure(p, p)
        assertEquals(1.0, m.sharpness, 1e-12)
        assertEquals(1.0, m.ssim, 1e-12)
        assertEquals(PictureMetrics.PSNR_SAME, m.psnr, 0.0)
        assertEquals(0.0, PictureMetrics.meanAbsDiff(p, p), 0.0)
    }

    @Test fun blur_lowers_sharpness_and_likeness_and_more_blur_lowers_them_more() {
        val p = synth(400, 300, 2)
        val one = box3(p)
        val two = box3(one)
        val three = box3(two)
        val m1 = PictureMetrics.measure(one, p)
        val m2 = PictureMetrics.measure(two, p)
        val m3 = PictureMetrics.measure(three, p)
        assertTrue(m1.sharpness < 1.0 && m2.sharpness < m1.sharpness && m3.sharpness < m2.sharpness)
        assertTrue(m1.ssim < 1.0 && m2.ssim < m1.ssim && m3.ssim < m2.ssim)
        assertTrue(m1.psnr > m2.psnr && m2.psnr > m3.psnr)
    }

    @Test fun a_picture_with_no_edges_has_no_sharpness_ratio() {
        val f = flat(50, 40, 90)
        assertEquals(0.0, PictureMetrics.detail(f), 0.0)
        assertTrue(PictureMetrics.sharpness(synth(50, 40, 1), f).isNaN())
    }

    @Test fun the_reference_scaler_beats_nearest_and_the_two_tap_one_against_the_ideal_it_is() {
        // a picture of 4 times the size is the "source"; the reference is its Lanczos reduction. A nearest-neighbour reduction keeps the aliasing (more edge, less likeness),
        // a 2 x 2 average blurs (less edge): the report's reading of "sharper than the reference" rests on this
        val src = synth(640, 360, 4)
        val ideal = PictureMetrics.resize(src, 160, 90)
        val nearest = Plane(160, 90, ByteArray(160 * 90) { i -> src.v[(i / 160 * 4) * 640 + (i % 160) * 4] })
        val average = Plane(160, 90, ByteArray(160 * 90) { i ->
            val x = i % 160 * 4; val y = i / 160 * 4
            var s = 0
            for (dy in 0..1) for (dx in 0..1) s += src.at(x + dx, y + dy)
            ((s + 2) / 4).toByte()
        })
        val mn = PictureMetrics.measure(nearest, ideal)
        val ma = PictureMetrics.measure(average, ideal)
        assertTrue("nearest keeps more edge than the ideal: ${mn.sharpness}", mn.sharpness > 1.0)
        assertTrue("the average keeps less edge than the nearest: ${ma.sharpness} against ${mn.sharpness}", ma.sharpness < mn.sharpness)
        assertTrue("both are further from the ideal than the ideal is from itself", mn.ssim < 1.0 && ma.ssim < 1.0)
    }

    @Test fun the_same_moment_survives_a_resize_and_a_shift_but_not_another_picture() {
        val a = synth(640, 360, 5)
        assertTrue(PictureMetrics.sameMoment(a, PictureMetrics.resize(a, 854, 480)))
        assertTrue(PictureMetrics.sameMoment(a, PictureMetrics.resize(a, 320, 180)))
        // the same picture one pixel to the right
        val shifted = Plane(640, 360, ByteArray(640 * 360) { i -> a.v[i / 640 * 640 + maxOf(0, i % 640 - 1)] })
        assertTrue(PictureMetrics.sameMoment(a, shifted))
        // the same waves and blocks, but a quarter of the picture further on: another moment
        val moved = Plane(640, 360, ByteArray(640 * 360) { i -> a.v[i / 640 * 640 + (i % 640 + 170) % 640] })
        assertFalse("coarse ${PictureMetrics.coarseSsim(a, moved)}", PictureMetrics.sameMoment(a, moved))
    }

    @Test fun median_takes_the_middle_and_ignores_nan() {
        assertEquals(3.0, PictureMetrics.median(listOf(5.0, 1.0, 3.0)), 0.0)
        assertEquals(2.5, PictureMetrics.median(listOf(4.0, 1.0, Double.NaN, 2.0, 3.0)), 0.0)
        assertTrue(PictureMetrics.median(emptyList()).isNaN())
        assertTrue(PictureMetrics.median(listOf(Double.NaN)).isNaN())
    }

    @Test fun pictures_of_two_sizes_are_refused() {
        try {
            PictureMetrics.ssim(flat(16, 16, 1), flat(16, 17, 1))
            fail("expected an error")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("16x16"))
        }
    }

    private companion object {
        val DOWN = intArrayOf(
        162, 167, 173, 174, 181, 186, 188, 190, 193, 194, 195, 199, 198, 198, 195, 199, 194, 163, 157, 157, 171, 178, 180, 185, 191, 192, 198, 196, 199, 203,
        202, 206, 207, 202, 201, 200, 198, 169, 161, 157, 184, 186, 194, 198, 199, 203, 204, 209, 209, 210, 212, 215, 211, 210, 211, 206, 205, 176, 162, 161,
        194, 196, 204, 206, 207, 214, 216, 218, 223, 220, 220, 222, 220, 220, 219, 214, 210, 182, 175, 168, 201, 203, 207, 211, 217, 218, 226, 228, 231, 228,
        230, 229, 229, 228, 224, 221, 218, 191, 177, 172, 205, 212, 217, 218, 223, 226, 231, 233, 231, 234, 239, 240, 237, 234, 230, 227, 226, 191, 186, 182,
        209, 216, 223, 228, 231, 234, 237, 238, 239, 239, 244, 241, 242, 242, 234, 234, 231, 199, 190, 187, 213, 219, 224, 228, 232, 238, 240, 242, 241, 243,
        244, 248, 246, 242, 239, 239, 233, 202, 193, 188, 217, 223, 231, 232, 237, 244, 246, 246, 246, 249, 250, 249, 246, 250, 247, 239, 238, 204, 195, 191,
        200, 211, 215, 221, 222, 227, 231, 233, 233, 234, 236, 234, 236, 231, 230, 226, 224, 216, 210, 204, 182, 186, 191, 199, 200, 201, 206, 210, 214, 214,
        214, 214, 216, 210, 207, 206, 202, 228, 230, 223, 180, 183, 192, 197, 198, 203, 206, 211, 215, 212, 212, 213, 214, 212, 208, 205, 199, 224, 224, 219,
        173, 179, 185, 192, 194, 199, 199, 205, 207, 205, 207, 206, 209, 207, 201, 198, 195, 220, 220, 212, 169, 175, 181, 183, 192, 192, 194, 199, 196, 201,
        203, 199, 199, 200, 198, 191, 187, 213, 212, 208, 163, 171, 177, 178, 181, 187, 190, 188, 191, 195, 195, 192, 193, 191, 187, 186, 182, 206, 206, 199
        )
        val UP = intArrayOf(
        149, 159, 166, 158, 152, 157, 167, 169, 162, 160, 165, 167, 166, 166, 170, 175, 178, 175, 171, 173, 173, 174, 183, 190, 190, 181, 178, 189, 194, 189,
        191, 195, 159, 160, 161, 161, 160, 161, 166, 169, 167, 164, 165, 168, 172, 174, 175, 174, 175, 175, 175, 178, 178, 176, 180, 185, 185, 185, 187, 189,
        190, 189, 191, 194, 172, 163, 157, 167, 172, 167, 167, 170, 172, 168, 166, 171, 179, 182, 179, 174, 174, 178, 183, 187, 187, 183, 182, 182, 183, 192,
        196, 189, 184, 189, 192, 193, 169, 166, 164, 171, 173, 171, 173, 174, 171, 168, 169, 177, 179, 176, 175, 177, 182, 185, 188, 191, 194, 193, 193, 193,
        192, 194, 193, 187, 184, 186, 194, 198, 171, 171, 170, 170, 172, 176, 179, 178, 176, 175, 176, 178, 178, 176, 176, 181, 188, 190, 190, 192, 195, 197,
        195, 195, 196, 197, 194, 193, 193, 194, 199, 202, 179, 175, 170, 169, 174, 182, 182, 182, 186, 187, 183, 179, 181, 187, 186, 185, 188, 191, 192, 194,
        194, 193, 189, 188, 194, 201, 203, 203, 205, 206, 204, 203, 177, 172, 170, 176, 182, 182, 180, 182, 186, 186, 181, 182, 187, 192, 192, 189, 185, 189,
        195, 197, 194, 191, 191, 194, 198, 204, 208, 206, 204, 203, 203, 204, 174, 170, 171, 183, 186, 179, 181, 185, 185, 183, 183, 189, 194, 192, 193, 192,
        189, 194, 201, 201, 195, 190, 196, 205, 205, 205, 208, 207, 203, 201, 202, 202, 179, 175, 174, 184, 185, 179, 186, 192, 190, 189, 193, 197, 197, 194,
        192, 195, 200, 204, 205, 204, 197, 193, 201, 210, 208, 207, 209, 211, 212, 211, 204, 200, 180, 177, 176, 183, 185, 184, 190, 195, 193, 195, 199, 198,
        196, 195, 197, 199, 201, 200, 201, 203, 203, 203, 209, 212, 206, 207, 210, 212, 214, 217, 208, 202, 180, 180, 180, 183, 188, 193, 193, 194, 195, 198,
        199, 196, 194, 197, 202, 203, 197, 193, 197, 203, 208, 210, 212, 210, 206, 210, 213, 209, 210, 216, 211, 206, 188, 187, 187, 185, 190, 199, 199, 195,
        195, 199, 201, 198, 197, 201, 203, 203, 202, 203, 207, 208, 209, 207, 204, 206, 213, 218, 215, 208, 208, 214, 213, 210, 192, 193, 194, 191, 192, 197,
        202, 201, 198, 196, 199, 201, 205, 208, 204, 201, 204, 209, 212, 213, 210, 206, 205, 209, 214, 216, 214, 211, 209, 211, 215, 216, 191, 193, 196, 198,
        195, 193, 201, 206, 201, 195, 195, 203, 212, 213, 207, 201, 202, 206, 211, 215, 215, 213, 216, 216, 210, 209, 212, 217, 215, 211, 217, 222, 191, 190,
        193, 202, 203, 196, 197, 201, 199, 199, 201, 204, 209, 211, 206, 201, 203, 210, 215, 214, 216, 221, 217, 213, 214, 215, 215, 219, 219, 216, 218, 221,
        194, 190, 190, 200, 206, 203, 198, 197, 198, 202, 205, 207, 206, 206, 205, 206, 209, 215, 220, 218, 218, 221, 215, 214, 223, 224, 219, 221, 224, 223,
        221, 220, 199, 195, 193, 198, 204, 206, 206, 205, 203, 201, 202, 211, 211, 205, 209, 216, 218, 219, 222, 226, 222, 214, 217, 226, 228, 225, 222, 227,
        229, 227, 226, 225, 197, 198, 201, 204, 207, 210, 207, 205, 210, 210, 209, 213, 213, 212, 217, 223, 223, 222, 222, 223, 221, 216, 219, 224, 225, 222,
        222, 230, 231, 225, 225, 227, 194, 198, 206, 211, 213, 211, 204, 205, 215, 219, 216, 213, 214, 219, 220, 222, 224, 224, 222, 216, 218, 225, 224, 219,
        219, 219, 223, 229, 230, 225, 225, 226, 197, 196, 201, 212, 213, 205, 207, 215, 217, 213, 210, 217, 219, 217, 214, 217, 223, 227, 224, 217, 220, 229,
        232, 227, 220, 220, 226, 228, 232, 235, 231, 227, 198, 196, 200, 211, 211, 203, 212, 221, 217, 212, 211, 218, 222, 220, 214, 214, 220, 227, 227, 220,
        219, 225, 230, 230, 228, 226, 227, 229, 234, 238, 234, 230, 199, 200, 206, 211, 212, 210, 216, 219, 217, 220, 222, 219, 222, 228, 223, 217, 219, 224,
        228, 223, 220, 222, 223, 229, 237, 233, 229, 234, 238, 233, 234, 235, 209, 207, 207, 212, 216, 218, 220, 219, 216, 220, 226, 223, 223, 227, 228, 227,
        225, 222, 224, 229, 232, 230, 231, 234, 238, 236, 233, 239, 240, 234, 235, 236, 215, 211, 206, 212, 220, 222, 221, 219, 216, 219, 225, 227, 224, 223,
        229, 233, 230, 222, 220, 232, 240, 238, 239, 239, 237, 236, 237, 241, 241, 235, 235, 236
        )
        val DOWN4 = intArrayOf(
        167, 176, 182, 188, 193, 197, 198, 201, 199, 198, 169, 154, 148, 140, 131, 119, 107, 96, 87, 73, 80, 91, 79, 75, 69, 69, 68, 71, 73, 81, 79, 62, 73,
        85, 95, 108, 118, 130, 142, 149, 185, 193, 200, 204, 207, 211, 213, 214, 210, 210, 180, 163, 158, 146, 135, 124, 113, 100, 90, 75, 84, 93, 81, 78,
        73, 72, 70, 72, 74, 82, 80, 64, 75, 86, 96, 106, 115, 126, 135, 142, 201, 208, 216, 222, 224, 228, 226, 227, 224, 220, 192, 173, 168, 155, 143, 131,
        119, 106, 98, 84, 91, 99, 88, 84, 80, 78, 77, 80, 82, 88, 86, 70, 82, 89, 98, 111, 119, 126, 134, 141, 211, 219, 226, 230, 235, 238, 238, 238, 235,
        230, 202, 184, 176, 166, 153, 141, 129, 117, 107, 92, 99, 110, 99, 92, 89, 88, 89, 92, 94, 99, 98, 81, 94, 101, 108, 116, 126, 131, 138, 143, 219,
        227, 234, 241, 244, 248, 247, 246, 243, 240, 206, 189, 182, 169, 157, 144, 133, 123, 114, 99, 109, 122, 113, 108, 106, 106, 105, 107, 109, 118, 115,
        92, 102, 112, 121, 128, 133, 139, 144, 148, 204, 216, 223, 228, 233, 235, 238, 237, 233, 228, 215, 205, 198, 186, 175, 165, 152, 142, 134, 122, 119,
        115, 110, 109, 105, 106, 106, 109, 114, 121, 126, 126, 133, 141, 150, 156, 162, 166, 171, 172, 182, 191, 198, 206, 209, 213, 213, 211, 208, 201, 222,
        225, 215, 204, 196, 186, 174, 166, 156, 152, 125, 100, 99, 98, 97, 98, 99, 105, 113, 116, 133, 167, 171, 180, 187, 193, 197, 203, 206, 205, 179, 184,
        195, 200, 204, 206, 206, 204, 202, 195, 214, 214, 204, 196, 186, 178, 167, 160, 153, 148, 128, 107, 108, 107, 108, 110, 115, 121, 127, 132, 149, 182,
        187, 194, 202, 207, 210, 216, 216, 217, 167, 173, 183, 188, 192, 192, 193, 194, 192, 184, 201, 203, 193, 185, 178, 171, 161, 151, 148, 146, 124, 106,
        107, 109, 112, 119, 124, 129, 136, 143, 163, 196, 201, 208, 218, 221, 226, 230, 230, 230, 157, 164, 171, 177, 179, 180, 181, 178, 172, 168, 183, 186,
        179, 170, 161, 155, 149, 144, 139, 137, 118, 102, 107, 107, 112, 118, 124, 133, 143, 152, 169, 203, 209, 218, 227, 234, 237, 239, 241, 240, 147, 152,
        158, 162, 165, 164, 164, 160, 156, 146, 169, 172, 160, 155, 145, 139, 136, 133, 126, 126, 108, 90, 98, 102, 107, 115, 123, 131, 142, 153, 171, 209,
        218, 226, 233, 239, 243, 248, 248, 246, 165, 172, 176, 177, 178, 177, 174, 169, 165, 158, 139, 127, 118, 113, 106, 99, 93, 90, 88, 85, 96, 106, 111,
        115, 123, 131, 140, 153, 164, 175, 183, 181, 194, 202, 209, 217, 222, 224, 224, 224, 174, 177, 180, 181, 179, 177, 172, 166, 161, 154, 119, 101, 95,
        87, 79, 73, 70, 67, 62, 61, 81, 104, 106, 114, 120, 131, 142, 152, 165, 179, 182, 167, 180, 190, 196, 203, 209, 209, 210, 210, 175, 178, 179, 178,
        174, 172, 164, 156, 150, 142, 110, 91, 84, 75, 67, 61, 58, 54, 54, 53, 72, 89, 90, 101, 110, 122, 132, 144, 154, 168, 173, 164, 174, 183, 189, 195,
        200, 202, 203, 204, 186, 185, 184, 181, 175, 169, 162, 154, 146, 136, 102, 84, 76, 68, 58, 52, 48, 46, 43, 42, 62, 82, 84, 93, 103, 114, 124, 136,
        147, 161, 164, 152, 163, 171, 178, 184, 188, 190, 192, 189, 199, 196, 195, 188, 183, 176, 166, 159, 147, 137, 99, 80, 71, 63, 54, 47, 41, 39, 39, 35,
        57, 80, 82, 90, 99, 108, 119, 131, 143, 155, 158, 142, 152, 160, 165, 171, 175, 175, 175, 171, 205, 201, 200, 194, 185, 177, 167, 157, 145, 134, 106,
        88, 82, 69, 59, 53, 49, 44, 45, 44, 57, 73, 74, 82, 97, 102, 111, 124, 133, 144, 148, 143, 150, 156, 161, 166, 167, 167, 164, 162, 193, 192, 184,
        177, 172, 161, 151, 141, 128, 112, 125, 122, 109, 100, 92, 84, 80, 78, 76, 79, 62, 48, 57, 64, 71, 82, 92, 99, 109, 117, 134, 168, 171, 176, 181,
        182, 182, 181, 178, 174, 206, 203, 197, 188, 180, 170, 158, 148, 136, 123, 133, 132, 118, 111, 102, 94, 90, 84, 87, 90, 73, 59, 68, 76, 81, 89, 98,
        107, 117, 122, 138, 168, 171, 176, 180, 179, 177, 174, 169, 162, 214, 210, 205, 195, 186, 179, 167, 156, 144, 132, 143, 141, 130, 119, 112, 106, 101,
        99, 100, 103, 87, 74, 84, 89, 99, 103, 111, 121, 129, 132, 148, 177, 176, 179, 177, 177, 175, 169, 163, 157, 214, 213, 207, 200, 192, 181, 171, 161,
        150, 137, 149, 149, 138, 130, 124, 119, 114, 115, 114, 119, 103, 93, 101, 108, 114, 120, 130, 138, 143, 147, 161, 186, 188, 188, 184, 181, 179, 173,
        166, 157, 213, 210, 204, 199, 189, 179, 172, 162, 150, 140, 152, 153, 144, 136, 132, 130, 126, 126, 127, 132, 120, 108, 118, 124, 130, 137, 148, 154,
        160, 163, 174, 199, 198, 199, 196, 191, 186, 178, 170, 160
        )
    }
}
