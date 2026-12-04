package app.ytlite.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings file outlives the app version that wrote it: renamed keys must not break it, and a changed default must reach every install. */
class SettingsTest {
    @Test fun an_old_file_with_the_retired_lightSurface_key_still_loads_and_gets_the_new_default() {
        // 1.1.x wrote "lightSurface" (true = a SurfaceView below Android 14); M5 made the SurfaceView the default and replaced the key
        val s = storeJson.decodeFromString(Settings.serializer(), """{"lightSurface":true,"longBuffer":true}""")
        assertTrue("other keys are kept", s.longBuffer)
        assertTrue("since 1.8.0 the video is on the sharper TextureView unless the switch says otherwise", s.textureSurface)
    }

    @Test fun the_sharper_picture_is_on_by_default_also_for_a_file_that_never_stored_it() {
        // 1.2.0 to 1.7.0 had the default off and (encodeDefaults = false) never wrote `false`, so an older file has no key: it gets the new default
        assertTrue(Settings().textureSurface)
        assertTrue(storeJson.decodeFromString(Settings.serializer(), """{"longBuffer":true}""").textureSurface)
    }

    @Test fun the_sharper_picture_switch_round_trips_and_an_explicit_off_is_kept() {
        // off is not the default any more, so it is written (a later start must not turn it back on)
        val off = Settings().copy(textureSurface = false)
        val text = storeJson.encodeToString(Settings.serializer(), off)
        assertTrue(text, text.contains("\"textureSurface\":false"))
        assertFalse(storeJson.decodeFromString(Settings.serializer(), text).textureSurface)
        // and on is the default: not written, still on
        assertEquals("{}", storeJson.encodeToString(Settings.serializer(), Settings().copy(textureSurface = true)))
    }

    @Test fun the_smoother_decoding_switch_is_off_until_asked_for_and_round_trips() {
        // experimental on a decoder path nobody has run on the tablet yet: never on by itself, also not for a file written before the key existed
        assertFalse(Settings().asyncDecode)
        assertFalse(storeJson.decodeFromString(Settings.serializer(), """{"textureSurface":true}""").asyncDecode)
        val text = storeJson.encodeToString(Settings.serializer(), Settings().copy(asyncDecode = true))
        assertTrue(text, text.contains("\"asyncDecode\":true"))
        assertTrue(storeJson.decodeFromString(Settings.serializer(), text).asyncDecode)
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

    @Test fun theFasterDecoderFor60FpsIsOnUnlessTheFileSaysOtherwise() {
        assertTrue(Settings().fastDecoder60)
        // a file from before 1.10.0 has no key: it gets the default
        assertTrue(storeJson.decodeFromString(Settings.serializer(), """{"codec":"vp9"}""").fastDecoder60)
        assertEquals(false, storeJson.decodeFromString(Settings.serializer(), """{"fastDecoder60":false}""").fastDecoder60)
    }

    @Test fun theOwnSharpPictureIsOffUntilTheFileSaysOnAndTheChoiceRoundTrips() {
        // experimental (1.11.0): a file from before has no key and must not turn it on; the app switches it off itself after a crash by writing false, which is the default and so leaves the file
        assertEquals(false, Settings().glPicture)
        assertEquals(false, storeJson.decodeFromString(Settings.serializer(), """{"codec":"vp9"}""").glPicture)
        val on = storeJson.encodeToString(Settings.serializer(), Settings().copy(glPicture = true))
        assertTrue(on, on.contains("\"glPicture\":true"))
        assertEquals(true, storeJson.decodeFromString(Settings.serializer(), on).glPicture)
        assertEquals(false, storeJson.decodeFromString(Settings.serializer(), storeJson.encodeToString(Settings.serializer(), Settings().copy(glPicture = true).copy(glPicture = false))).glPicture)
    }
}
