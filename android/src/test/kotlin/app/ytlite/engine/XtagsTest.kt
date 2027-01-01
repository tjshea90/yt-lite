package app.ytlite.engine

import org.junit.Assert.assertEquals
import org.junit.Test

/** A format's "xtags" come from the server: a wrong length must end the reading, not loop. */
class XtagsTest {
    private fun b64(b: ByteArray) = java.util.Base64.getUrlEncoder().encodeToString(b)
    private fun field(no: Int, data: ByteArray) = byteArrayOf((no shl 3 or 2).toByte(), data.size.toByte()) + data
    private fun pair(k: String, v: String) = field(1, field(1, k.toByteArray()) + field(2, v.toByteArray()))
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test(timeout = 2000) fun aNegativeLengthEnds() {
        assertEquals(null, YouTube.xtags(b64(bytes(0x0A, 0xFA, 0xFF, 0xFF, 0xFF, 0x0F))))
        // the same inside an entry
        assertEquals(null, YouTube.xtags(b64(bytes(0x0A, 0x06, 0x0A, 0xFA, 0xFF, 0xFF, 0xFF, 0x0F))))
        // what was read before the bad part is kept
        assertEquals("acont=original", YouTube.xtags(b64(pair("acont", "original") + bytes(0x0A, 0xFA, 0xFF, 0xFF, 0xFF, 0x0F))))
    }

    @Test(timeout = 2000) fun lengthsPastTheEndAndCutBytesEnd() {
        assertEquals(null, YouTube.xtags(b64(bytes(0x0A, 0x7F, 0x0A))))
        assertEquals(null, YouTube.xtags(b64(bytes(0x0A, 0xFF, 0xFF))))
    }

    @Test fun anOrdinaryLabel() {
        assertEquals("acont=original:lang=en-US", YouTube.xtags(b64(pair("acont", "original") + pair("lang", "en-US"))))
    }
}
