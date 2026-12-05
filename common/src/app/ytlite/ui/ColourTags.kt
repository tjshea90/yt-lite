package app.ytlite.ui

/**
 * What a stream and its decoder say about the colours of the picture (which matrix turns the decoder's brightness and colour-difference values into red, green and blue,
 * which range they span, which transfer curve they follow), in words for the picture test's report. A picture decoded with the wrong matrix is a few levels off in red and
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

    /** the container's tags (Media3's numbers); null for each = the file did not say; all three null = "no colour tags" */
    fun file(space: Int?, range: Int?, transfer: Int?): String {
        // Media3 uses -1 (Format.NO_VALUE) for "not said"
        val sp = space?.takeIf { it > 0 }
        val ra = range?.takeIf { it > 0 }
        val tr = transfer?.takeIf { it > 0 }
        if (sp == null && ra == null && tr == null) return "no colour tags"
        val m = when (sp) {
            1 -> "BT.709"
            2 -> "BT.601"
            6 -> "BT.2020"
            null -> "no matrix"
            else -> "matrix $sp"
        }
        return "$m, ${range(ra)}, ${transfer(tr)}"
    }

    /** the decoder's output format (MediaFormat's numbers); all three null = it reported none */
    fun decoder(standard: Int?, range: Int?, transfer: Int?): String {
        if (standard == null && range == null && transfer == null) return "none reported"
        val m = when (standard) {
            1 -> "BT.709"
            2 -> "BT.601 (625 lines)"
            4 -> "BT.601 (525 lines)"
            6 -> "BT.2020"
            null -> "no matrix"
            else -> "matrix $standard"
        }
        return "$m, ${range(range)}, ${transfer(transfer)}"
    }

    /** the line the picture test prints per stream; empty when neither side said anything yet */
    fun both(file: String, decoder: String): String =
        if (file.isEmpty() && decoder.isEmpty()) "" else "file: ${file.ifEmpty { "?" }}; decoder: ${decoder.ifEmpty { "?" }}"
}
