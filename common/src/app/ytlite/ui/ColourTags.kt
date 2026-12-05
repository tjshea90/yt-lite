package app.ytlite.ui

/**
 * What a stream and its decoder say about the colours of the picture (which matrix turns the decoder's brightness and colour-difference values into red, green and blue,
 * which range they span, which transfer curve they follow), in words for the picture test's report. The two sides do not say the same thing: Media3 fills
 * [androidx.media3.common.ColorInfo.colorSpace] from the file's colour PRIMARIES (`ColorInfo.isoColorPrimariesToColorSpace`; the matrix coefficients of an H.264 or MP4 file are
 * skipped), so the file's line says "primaries"; the decoder's `color-standard` is a whole standard (primaries and matrix together, BT.601 has two). A picture decoded with the wrong matrix is a few levels off in red and
 * green without any other sign (1.14.0's report: the own picture at full screen with 720p H.264 was the TextureView's picture decoded with BT.601 instead of BT.709), so the
 * report says what each side was told.
 *
 * Two number conventions meet here and agree for the values that matter: Media3's [androidx.media3.common.ColorInfo] (C.COLOR_SPACE_*, C.COLOR_RANGE_*,
 * C.COLOR_TRANSFER_*; BT.601 is one value) and Android's MediaFormat keys color-standard / color-range / color-transfer (BT.601 is two: 625 and 525 lines).
 */
object ColourTags {
    private fun range(r: Int?): String = when (r) {
        1 -> "full range"
        2 -> "limited range"
        null -> "no range"
        else -> "range $r"
    }

    private fun transfer(t: Int?): String = when (t) {
        1 -> "linear"
        2 -> "sRGB curve"
        3 -> "SDR"
        6 -> "PQ (HDR)"
        7 -> "HLG (HDR)"
        10 -> "gamma 2.2"
        null -> "no transfer"
        else -> "transfer $t"
    }

    /** the container's tags (Media3's numbers; the colour space is the PRIMARIES, see above); null for each = the file did not say; all three null = "no colour tags" */
    fun file(space: Int?, range: Int?, transfer: Int?): String {
        // Media3 uses -1 (Format.NO_VALUE) for "not said"
        val sp = space?.takeIf { it > 0 }
        val ra = range?.takeIf { it > 0 }
        val tr = transfer?.takeIf { it > 0 }
        if (sp == null && ra == null && tr == null) return "no colour tags"
        val m = when (sp) {
            1 -> "primaries BT.709"
            2 -> "primaries BT.601"
            6 -> "primaries BT.2020"
            null -> "no primaries"
            else -> "primaries code $sp"
        }
        return "$m, ${range(ra)}, ${transfer(tr)}"
    }

    /** the decoder's output format (MediaFormat's numbers; 0 or missing = it did not say); nothing said at all = "none reported" */
    fun decoder(standard: Int?, range: Int?, transfer: Int?): String {
        val st = standard?.takeIf { it > 0 }
        val ra = range?.takeIf { it > 0 }
        val tr = transfer?.takeIf { it > 0 }
        if (st == null && ra == null && tr == null) return "none reported"
        val m = when (st) {
            1 -> "BT.709"
            2 -> "BT.601 (625 lines)"
            4 -> "BT.601 (525 lines)"
            6 -> "BT.2020"
            null -> "no standard"
            // the MediaTek VP9 decoder of the 1.14.1 report said 0x1FFFF: MediaFormat's COLOR_STANDARD_* are 1 to 6, and a vendor may put its own codes above 0xFFFF (the
            // Android header says so: a value of 0x10000 or more is a vendor extension). 0x1FFFF is what the platform's own "other" primaries and "other" matrix make
            // (0x10000 | other primaries 0xFF << 8 | other matrix 0xFF): the decoder says "not one of the listed standards" for both, and the picture is then converted by
            // whatever the graphics path assumes for it
            OTHER_STANDARD -> "other (primaries and matrix both reported as 'other', 0x1FFFF)"
            else -> if ((st ?: 0) >= VENDOR) "vendor standard 0x${Integer.toHexString(st ?: 0).uppercase()}" else "standard $st"
        }
        return "$m, ${range(ra)}, ${transferDecoder(tr)}"
    }

    /** the decoder's transfer: the platform's own numbers, and a vendor "other" (0x100FF) written out; the file's [transfer] has the same words for the shared ones */
    private fun transferDecoder(t: Int?): String = when {
        t == null -> "no transfer"
        t == OTHER_TRANSFER -> "other transfer (0x100FF)"
        t >= VENDOR -> "vendor transfer 0x${Integer.toHexString(t).uppercase()}"
        else -> transfer(t)
    }

    /** MediaFormat's vendor extension space (a standard or transfer of 0x10000 or more), and the two "other" codes the VP9 decoder of the 1.14.1 report used */
    private const val VENDOR = 0x10000
    private const val OTHER_STANDARD = 0x1FFFF
    private const val OTHER_TRANSFER = 0x100FF

    /** the line the picture test prints per stream; empty when neither side said anything yet */
    fun both(file: String, decoder: String): String =
        if (file.isEmpty() && decoder.isEmpty()) "" else "file: ${file.ifEmpty { "?" }}; decoder: ${decoder.ifEmpty { "?" }}"
}
