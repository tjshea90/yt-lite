package app.ytlite.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings file outlives the app version that wrote it: renamed keys must not break it, and a changed default must reach every install. */
class SettingsTest {
    @Test fun an_old_file_with_retired_keys_still_loads_and_other_keys_are_kept() {
        // 1.1.x wrote "lightSurface"; 1.8.0 to 1.14.2 wrote "textureSurface", "halfRate", "evenTiming", "fastDecoder60" and "asyncDecode": all gone since 1.15.0, ignored when read
        val s = storeJson.decodeFromString(Settings.serializer(), """{"lightSurface":true,"textureSurface":false,"halfRate":"on","evenTiming":false,"fastDecoder60":false,"asyncDecode":true,"longBuffer":true}""")
        assertTrue("other keys are kept", s.longBuffer)
        assertTrue("the sharp picture is on whatever the retired keys said", s.glPicture)
    }

    @Test fun the_scroll_boost_is_automatic_until_the_person_chooses_and_the_choice_round_trips() {
        // null = automatic (on for a low-RAM device, see ScrollGate.boostWanted): an old file without the key gets it, and a choice, either way, is kept
        assertEquals(null, Settings().scrollBoost)
        assertEquals(null, storeJson.decodeFromString(Settings.serializer(), """{"longBuffer":true}""").scrollBoost)
        for (b in listOf(true, false)) {
            val text = storeJson.encodeToString(Settings.serializer(), Settings().copy(scrollBoost = b))
            assertTrue(text, text.contains("\"scrollBoost\":$b"))
            assertEquals(b, storeJson.decodeFromString(Settings.serializer(), text).scrollBoost)
        }
    }

    @Test fun the_default_file_does_not_mention_the_switch() {
        // encodeDefaults = false: a default value is not written, so a later change of the default reaches this install too
        assertEquals("{}", storeJson.encodeToString(Settings.serializer(), Settings()))
    }

    @Test fun theSharpVideoPictureIsOnUnlessTheFileSaysOffAndTheChoiceRoundTrips() {
        // on by default since 1.15.0 (1.11.0 to 1.14.2: off, "experimental"): a file that never stored it gets it on; an explicit off (also the one the app writes after a crash) is kept
        assertEquals(true, Settings().glPicture)
        assertEquals(true, storeJson.decodeFromString(Settings.serializer(), """{"codec":"vp9"}""").glPicture)
        val off = storeJson.encodeToString(Settings.serializer(), Settings().copy(glPicture = false))
        assertTrue(off, off.contains("\"glPicture\":false"))
        assertEquals(false, storeJson.decodeFromString(Settings.serializer(), off).glPicture)
        // on is the default: not written, still on
        assertEquals("{}", storeJson.encodeToString(Settings.serializer(), Settings().copy(glPicture = true)))
    }

    @Test fun theDefaultQualityIs720pAndTheCodecIsAutomatic() {
        // the picture reports' balance on the 1024x600 tablet: 720p keeps 97 % of the 1080p frame's edge at half the data, H.264 first on a low-RAM device (automatic)
        assertEquals(720, Settings().quality)
        assertEquals("", Settings().codec)
    }
}
