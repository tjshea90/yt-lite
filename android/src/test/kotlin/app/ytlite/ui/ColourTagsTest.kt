package app.ytlite.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The words the picture test's report uses for what a stream and its decoder say about colour (ColourTags.kt). */
class ColourTagsTest {
    @Test fun a_file_without_tags_says_so() {
        assertEquals("no colour tags", ColourTags.file(null, null, null))
        // Media3 uses -1 (Format.NO_VALUE) for "the file did not say"
        assertEquals("no colour tags", ColourTags.file(-1, -1, -1))
    }

    @Test fun a_file_tagged_bt709_limited_sdr() {
        // C.COLOR_SPACE_BT709 = 1, C.COLOR_RANGE_LIMITED = 2, C.COLOR_TRANSFER_SDR = 3
        assertEquals("primaries BT.709, limited range, SDR", ColourTags.file(1, 2, 3))
        assertEquals("primaries BT.601, full range, sRGB curve", ColourTags.file(2, 1, 2))
        assertEquals("primaries BT.2020, limited range, PQ (HDR)", ColourTags.file(6, 2, 6))
    }

    @Test fun a_file_that_says_only_part_of_it_names_the_missing_part() {
        assertEquals("primaries BT.709, no range, no transfer", ColourTags.file(1, null, null))
        assertEquals("no primaries, limited range, SDR", ColourTags.file(null, 2, 3))
        assertEquals("primaries code 9, range 7, transfer 42", ColourTags.file(9, 7, 42))
    }

    @Test fun the_decoder_has_two_bt601_standards() {
        // MediaFormat.COLOR_STANDARD_BT709 = 1, _BT601_PAL = 2, _BT601_NTSC = 4, _BT2020 = 6; COLOR_RANGE_FULL = 1, _LIMITED = 2; COLOR_TRANSFER_SDR_VIDEO = 3
        assertEquals("BT.709, limited range, SDR", ColourTags.decoder(1, 2, 3))
        assertEquals("BT.601 (625 lines), limited range, SDR", ColourTags.decoder(2, 2, 3))
        assertEquals("BT.601 (525 lines), full range, SDR", ColourTags.decoder(4, 1, 3))
        assertEquals("none reported", ColourTags.decoder(null, null, null))
        assertEquals("BT.709, no range, no transfer", ColourTags.decoder(1, null, null))
        // a decoder that says 0 (unspecified) says nothing: the same words as no key at all
        assertEquals("none reported", ColourTags.decoder(0, 0, 0))
        assertEquals("no standard, limited range, SDR", ColourTags.decoder(0, 2, 3))
        assertEquals("standard 9, no range, no transfer", ColourTags.decoder(9, null, null))
    }

    @Test fun a_decoder_that_says_other_is_not_printed_as_a_bare_number() {
        // the MediaTek VP9 decoder of the 1.14.1 report: standard 131071 (0x1FFFF), range limited, transfer 65791 (0x100FF); the H.264 decoder said BT.709 / limited / SDR
        assertEquals("other (primaries and matrix both reported as 'other', 0x1FFFF), limited range, other transfer (0x100FF)", ColourTags.decoder(131071, 2, 65791))
        // any other vendor code keeps its number, in hex, with the word vendor
        assertEquals("vendor standard 0x10002, limited range, vendor transfer 0x10001", ColourTags.decoder(0x10002, 2, 0x10001))
        // the platform's own codes are as before
        assertEquals("BT.709, limited range, SDR", ColourTags.decoder(1, 2, 3))
        assertEquals("standard 9, no range, no transfer", ColourTags.decoder(9, null, null))
        assertEquals("BT.709, no range, transfer 42", ColourTags.decoder(1, null, 42))
    }

    @Test fun both_sides_go_on_one_line_and_a_side_not_heard_from_is_a_question_mark() {
        assertEquals("", ColourTags.both("", ""))
        assertEquals("file: primaries BT.709, limited range, SDR; decoder: none reported", ColourTags.both("primaries BT.709, limited range, SDR", "none reported"))
        assertEquals("file: no colour tags; decoder: ?", ColourTags.both("no colour tags", ""))
        assertEquals("file: ?; decoder: BT.601 (625 lines), limited range, SDR", ColourTags.both("", "BT.601 (625 lines), limited range, SDR"))
    }
}
