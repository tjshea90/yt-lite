package app.ytlite.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Default video quality: the size asked for, else the next best; at that size the most bits; only what the device decodes. */
class QualityTest {
    private fun f(
        h: Int, kbps: Int, codec: String = "avc1.640028", w: Int = h * 16 / 9, fps: Int = 30, label: String = "${h}p", index: Boolean = true,
    ) = Format(
        itag = h * 10 + fps / 30, url = "https://example.invalid/$h/$kbps", mime = if (codec.startsWith("avc")) "video/mp4" else "video/webm",
        codecs = codec, width = w, height = h, fps = fps, bitrate = kbps * 1000, qualityLabel = label,
        initRange = if (index) 0L..99L else null, indexRange = if (index) 100L..199L else null,
    )

    private val ladder = listOf(f(144, 100), f(240, 250), f(360, 600), f(480, 1100), f(720, 2200), f(1080, 4000))

    @Test fun theChosenSizeWhenTheVideoHasIt() {
        assertEquals(720, Quality.plan(ladder, listOf("h264"), 720)!!.format.height)
        assertEquals(144, Quality.plan(ladder, listOf("h264"), 144)!!.format.height)
        assertEquals(1080, Quality.plan(ladder, listOf("h264"), 1080)!!.format.height)
    }

    @Test fun theMostBitsAtThatSize() {
        val two = ladder + f(720, 3400, fps = 60, label = "720p60")
        val p = Quality.plan(two, listOf("h264"), 720)!!
        assertEquals(720, p.format.height)
        assertEquals(60, p.format.fps)
    }

    @Test fun theNextBestBelowWhenTheSizeIsMissing() {
        val small = listOf(f(144, 100), f(240, 250), f(360, 600), f(480, 1100))
        assertEquals(480, Quality.plan(small, listOf("h264"), 720)!!.format.height)
        // 1080 asked, 720 and 360 there: 720, not 360
        assertEquals(720, Quality.plan(listOf(f(360, 600), f(720, 2200)), listOf("h264"), 1080)!!.format.height)
    }

    @Test fun theLowestAboveOnlyWhenNothingIsBelow() {
        val big = listOf(f(1080, 4000), f(1440, 9000, "vp09.00.40.08"), f(2160, 16000, "vp09.00.50.08"))
        assertEquals(1080, Quality.plan(big, listOf("h264", "vp9"), 720)!!.format.height)
    }

    @Test fun bestAvailableIsTheLargestThatFitsTheScreen() {
        val fitsPanel = { x: Format -> minOf(x.width, x.height) <= 800 }
        assertEquals(720, Quality.plan(ladder, listOf("h264"), 0, fits = fitsPanel)!!.format.height)
        // a screen too small for everything still gets the smallest picture
        assertEquals(144, Quality.plan(ladder, listOf("h264"), 0, fits = { false })!!.format.height)
        // no screen limit: the top
        assertEquals(1080, Quality.plan(ladder, listOf("h264"), 0)!!.format.height)
    }

    @Test fun aSixHundredPixelPanelGets720pNot480p() {
        // the tablet: 600 x 973 (short side 600). 720p is 20 % over and is still sharper scaled down than 480p stretched up; 1080p is 80 % over
        val panel = { x: Format -> Quality.fitsPanel(x, 600) }
        assertEquals(720, Quality.plan(ladder, listOf("h264"), 0, fits = panel)!!.format.height)
        assertEquals(true, Quality.fitsPanel(f(720, 2200), 600))
        assertEquals(false, Quality.fitsPanel(f(1080, 4000), 600))
        // exactly a quarter over still counts, one pixel more does not; an unknown panel takes everything
        assertEquals(true, Quality.fitsPanel(f(750, 1, w = 1333), 600))
        assertEquals(false, Quality.fitsPanel(f(751, 1, w = 1335), 600))
        assertEquals(true, Quality.fitsPanel(f(2160, 16000), 0))
    }

    @Test fun aPickedSizeIsNotHeldBackByTheScreen() {
        // 1080p on an 800-pixel screen: asked for by hand, so it plays (the hardware check is what decides)
        val fitsPanel = { x: Format -> minOf(x.width, x.height) <= 800 }
        assertEquals(1080, Quality.plan(ladder, listOf("h264"), 1080, fits = fitsPanel)!!.format.height)
    }

    @Test fun premiumsMoreBitsWinAtTheSameSize() {
        val vp9 = listOf(f(720, 1500, "vp09.00.31.08"), f(1080, 2000, "vp09.00.40.08"), f(1080, 3600, "vp09.00.40.08", label = "1080p Premium"))
        val p = Quality.plan(vp9, listOf("vp9"), 1080)!!
        assertEquals("1080p Premium", p.format.qualityLabel)
        // and with the default 720 the Premium stream is not what plays
        assertEquals(720, Quality.plan(vp9, listOf("vp9"), 720)!!.format.height)
    }

    @Test fun premiumLeadsAtItsSizeWhateverTheCodecOrder() {
        val both = listOf(f(1080, 4200), f(1080, 3000, "vp09.00.40.08", label = "1080p Premium"), f(720, 2200))
        // H.264 first in the order, yet the Premium (VP9) stream is the one: it is the enhanced one
        val p = Quality.plan(both, listOf("h264", "vp9"), 1080)!!
        assertEquals("vp9", p.family)
        assertEquals("1080p Premium", p.format.qualityLabel)
        // a codec picked by hand in Settings keeps it out
        assertEquals("h264", Quality.plan(both, listOf("h264", "vp9"), 1080, preferPremium = false)!!.family)
        // and at 720 nothing Premium is in play: H.264's 720
        assertEquals("h264", Quality.plan(both, listOf("h264", "vp9"), 720)!!.family)
    }

    @Test fun premiumCountsAsFittingTheScreenWhenBestIsAsked() {
        val vp9 = listOf(f(720, 1500, "vp09.00.31.08"), f(1080, 3600, "vp09.00.40.08", label = "1080p Premium"))
        val fitsPanel = { x: Format -> minOf(x.width, x.height) <= 800 }
        assertEquals("1080p Premium", Quality.plan(vp9, listOf("vp9"), 0, fits = fitsPanel)!!.format.qualityLabel)
    }

    @Test fun onlyWhatTheHardwareTakes() {
        val mixed = ladder + f(1080, 2500, "vp09.00.40.08") + f(1440, 9000, "vp09.00.50.08")
        val hw = { x: Format -> x.codecFamily == "h264" }
        // VP9 reaches 1440 but is software only here: H.264's 1080 is what 1440 gets
        assertEquals("h264", Quality.plan(mixed, listOf("vp9", "h264"), 1440, plays = hw)!!.family)
        assertEquals(1080, Quality.plan(mixed, listOf("vp9", "h264"), 1440, plays = hw)!!.format.height)
        // everything allowed and VP9 first: VP9
        assertEquals("vp9", Quality.plan(mixed, listOf("vp9", "h264"), 1440)!!.family)
    }

    @Test fun theFirstCodecThatHasTheSizeWins() {
        val h264Short = listOf(f(360, 600), f(480, 1100))
        val vp9 = listOf(f(480, 700, "vp09.00.30.08"), f(720, 1500, "vp09.00.31.08"))
        // H.264 is preferred but stops at 480: the size asked for (720) only VP9 has
        val p = Quality.plan(h264Short + vp9, listOf("h264", "vp9"), 720)!!
        assertEquals("vp9", p.family)
        assertEquals(720, p.format.height)
        // at 480 both have it and the order decides
        assertEquals("h264", Quality.plan(h264Short + vp9, listOf("h264", "vp9"), 480)!!.family)
    }

    @Test fun aTallVideoIsNamedByItsLabelNotItsHeight() {
        // vertical: 720x1280 is "720p", 1080x1920 is "1080p"
        val tall = listOf(f(1280, 1800, w = 720, label = "720p"), f(1920, 3600, w = 1080, label = "1080p"), f(640, 700, w = 360, label = "360p"))
        assertEquals(1280, Quality.plan(tall, listOf("h264"), 720)!!.format.height)
        assertEquals(720, Quality.tier(tall[0]))
    }

    @Test fun withoutALabelTheShortSideNamesIt() {
        assertEquals(720, Quality.tier(f(720, 100, label = "")))
        assertEquals(360, Quality.tier(f(640, 100, w = 360, label = "")))
        assertEquals(0, Quality.tier(Format(1, "u", "video/mp4", "avc1")))
    }

    @Test fun nothingTheHardwareTakesLeavesTheSmallestPicture() {
        val p = Quality.plan(ladder, listOf("h264"), 720, plays = { false })!!
        assertEquals(144, p.format.height)
    }

    @Test fun formatsWithoutAnIndexCantBePlayed() {
        assertNull(Quality.plan(listOf(f(720, 2200, index = false)), listOf("h264"), 720))
        // the playable one is taken even when a better one has no index
        val p = Quality.plan(listOf(f(1080, 4000, index = false), f(720, 2200)), listOf("h264"), 1080)
        assertNotNull(p)
        assertEquals(720, p!!.format.height)
    }

    @Test fun choicesStartWithBestAndDefaultIsBest() {
        assertEquals(0, Quality.CHOICES.first())
        assertEquals(0, Quality.DEFAULT)
        assertEquals(Quality.CHOICES.drop(1).sortedDescending(), Quality.CHOICES.drop(1))
        assertEquals("Best for this device", Quality.label(0))
        assertEquals("720p", Quality.label(720))
    }

    @Test fun bestForThisDeviceIsWhatTheDecodersTakeNotWhatTheScreenShows() {
        // the tablet: hardware to 1080p30. With no screen limit "best" is 1080p, where it used to be 720p
        val hw = { x: Format -> x.height <= 1080 }
        val big = listOf(f(720, 2200), f(1080, 4500), f(1440, 9000, "vp09.00.40.08"))
        assertEquals(1080, Quality.plan(big, listOf("h264", "vp9"), 0, plays = hw)!!.format.height)
    }

    @Test fun aFrameRateLimitHoldsOnlyWhileSomethingIsWithinIt() {
        val sixty = listOf(f(720, 2200, fps = 30), f(1080, 6000, fps = 60), f(720, 3500, fps = 60))
        assertEquals(720, Quality.plan(sixty, listOf("h264"), 0, maxFps = 30)!!.format.height)
        assertEquals(1080, Quality.plan(sixty, listOf("h264"), 0, maxFps = 60)!!.format.height)
        // nothing at 30: the limit is dropped rather than leave no picture
        val only60 = listOf(f(720, 3500, fps = 60))
        assertEquals(60, Quality.plan(only60, listOf("h264"), 0, maxFps = 30)!!.format.fps)
    }

    @Test fun theCodecByWorthPicksTheSharperPictureNotTheFirstFamily() {
        // 1080p: H.264 4000, VP9 3500 (x1.3 = 4550): VP9 leads by worth; by the order alone H.264 would
        val two = listOf(f(1080, 4000), f(1080, 3500, "vp09.00.40.08"))
        assertEquals("vp9", Quality.plan(two, listOf("h264", "vp9"), 0, byWorth = true)!!.family)
        assertEquals("h264", Quality.plan(two, listOf("h264", "vp9"), 0, byWorth = false)!!.family)
        // VP9 with fewer bits than H.264 / 1.3 does not
        val thin = listOf(f(1080, 4000), f(1080, 2500, "vp09.00.40.08"))
        assertEquals("h264", Quality.plan(thin, listOf("vp9", "h264"), 0, byWorth = true)!!.family)
    }
}
