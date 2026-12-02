package app.ytlite.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The four services other people run (SponsorBlock, DeArrow, Return YouTube Dislike, LRCLIB), as far as they can be
 * checked without the network: what is sent (the hash prefix) and how each answer is read. Nothing here goes online.
 */
class IntegrationsTest {
    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

    // ---- the 4-character hash prefix is all SponsorBlock and DeArrow are told: it must be SHA-256's, exactly

    @Test fun sha256MatchesTheStandardVectors() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(sha256("abc".encodeToByteArray())))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(sha256(ByteArray(0))))
        // two blocks (56 bytes of input need padding into a second one)
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hex(sha256("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())))
    }

    @Test fun theVideoIdIsHashedBeforeItLeavesTheDevice() {
        assertEquals("5f6b", DeArrow.prefixOf("dQw4w9WgXcQ"))
        assertEquals("6745", DeArrow.prefixOf("jNQXAC9IVRw"))
        assertEquals(4, DeArrow.prefixOf("anything-else").length)
        // the prefix says nothing readable of the id
        assertFalse(DeArrow.prefixOf("dQw4w9WgXcQ").contains("dQw"))
    }

    // ---- DeArrow

    private fun brand(json: String) = DeArrow.pick(parse(json))

    @Test fun deArrowTakesTheVotedTitleAndThumbnail() {
        val b = brand("""{"titles":[{"title":"A calm title","original":false,"votes":3,"locked":false}],
            "thumbnails":[{"timestamp":12.5,"original":false,"votes":1,"locked":false}]}""")
        assertNotNull(b)
        assertEquals("A calm title", b!!.title)
        assertEquals(12.5, b.timeSec!!, 0.0)
    }

    @Test fun deArrowKeepsYouTubesOwnWhenTheOriginalWon() {
        assertNull(brand("""{"titles":[{"title":"Original","original":true,"votes":9}],"thumbnails":[{"original":true,"votes":9}]}"""))
        // a title nobody voted for (negative votes, not locked) is not used
        assertNull(brand("""{"titles":[{"title":"Spam","original":false,"votes":-2,"locked":false}],"thumbnails":[]}"""))
        // a locked one is, whatever the votes
        assertEquals("Fixed", brand("""{"titles":[{"title":"Fixed","original":false,"votes":-2,"locked":true}],"thumbnails":[]}""")!!.title)
        assertNull(DeArrow.pick(null))
        assertNull(brand("[]"))
    }

    @Test fun aThumbnailAloneIsEnoughAndTheTitleStaysYouTubes() {
        val b = brand("""{"titles":[],"thumbnails":[{"timestamp":3,"original":false,"votes":0}]}""")!!
        assertEquals("", b.title)
        assertEquals(3.0, b.timeSec!!, 0.0)
    }

    @Test fun deArrowsKeepMarkIsNotShown() {
        assertEquals("the iPhone", DeArrow.clean("the >iPhone"))
        assertEquals("iPhone vs Pixel", DeArrow.clean(">iPhone vs >Pixel"))
        assertEquals("a > b", DeArrow.clean("a > b"))
    }

    @Test fun theThumbnailAddressCarriesTheIdAndTheSecond() {
        assertEquals("https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=dQw4w9WgXcQ&time=12.5", DeArrow.thumbUrl("dQw4w9WgXcQ", 12.5))
        assertEquals("https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=dQw4w9WgXcQ&time=3.0", DeArrow.thumbUrl("dQw4w9WgXcQ", 3.0))
    }

    // ---- SponsorBlock: its answer covers every video under the prefix; only this one's parts are kept

    @Test fun sponsorBlockKeepsOnlyThisVideosParts() {
        val body = """[
          {"videoID":"other000000","segments":[{"category":"sponsor","actionType":"skip","segment":[1,2],"UUID":"x"}]},
          {"videoID":"dQw4w9WgXcQ","segments":[
            {"category":"intro","actionType":"skip","segment":[0,15.5],"UUID":"u2"},
            {"category":"sponsor","actionType":"skip","segment":[120.25,180],"UUID":"u1"},
            {"category":"poi_highlight","actionType":"poi","segment":[300,300],"UUID":"hl"}
          ]}]"""
        val parts = SponsorBlock.parseSegments(body, "dQw4w9WgXcQ")
        // in time order, in milliseconds
        assertEquals(listOf("u2", "u1", "hl"), parts.map { it.uuid })
        assertEquals(0L, parts[0].startMs); assertEquals(15_500L, parts[0].endMs)
        assertEquals(120_250L, parts[1].startMs); assertEquals(180_000L, parts[1].endMs)
        assertEquals(SponsorBlock.HIGHLIGHT, parts[2].category)
        assertEquals(parts[2].startMs, parts[2].endMs)
        assertTrue(SponsorBlock.parseSegments(body, "nothere0000").isEmpty())
    }

    @Test fun sponsorBlockIgnoresWhatItCannotSkipAndWhatIsBroken() {
        val body = """[{"videoID":"dQw4w9WgXcQ","segments":[
            {"category":"sponsor","actionType":"mute","segment":[1,2],"UUID":"m"},
            {"category":"sponsor","actionType":"poi","segment":[5,5],"UUID":"p"},
            {"category":"sponsor","actionType":"skip","segment":["x",9],"UUID":"b"},
            {"category":"sponsor","actionType":"skip","segment":[10,20]}
          ]}]"""
        val parts = SponsorBlock.parseSegments(body, "dQw4w9WgXcQ")
        // a mute is not a skip; a point only counts for the highlight; a time that isn't a number is dropped;
        // a part without an id is still skipped
        assertEquals(1, parts.size)
        assertEquals(10_000L, parts[0].startMs)
        assertTrue(SponsorBlock.parseSegments("not json at all", "dQw4w9WgXcQ").isEmpty())
        assertTrue(SponsorBlock.parseSegments("{}", "dQw4w9WgXcQ").isEmpty())
    }

    @Test fun sponsorBlockBoundsWhatTheServerSends() {
        val many = (0 until 1000).joinToString(",") { """{"category":"sponsor","actionType":"skip","segment":[$it,${it + 0.5}],"UUID":"u$it"}""" }
        val parts = SponsorBlock.parseSegments("""[{"videoID":"dQw4w9WgXcQ","segments":[$many]}]""", "dQw4w9WgXcQ")
        assertEquals(200, parts.size)
        assertEquals(0L, parts.first().startMs)
    }

    @Test fun everyPartKindHasAColourAndAnEnglishName() {
        for (c in SponsorBlock.CATS) { assertTrue(c.key, c.label.isNotEmpty()); assertTrue(c.key, c.color != 0L) }
        assertTrue(SponsorBlock.DEFAULT_AUTO.all { k -> SponsorBlock.cat(k) != null })
        assertEquals(SponsorBlock.CATS.size, SponsorBlock.CATS.map { it.key }.distinct().size)
    }

    // ---- Return YouTube Dislike

    @Test fun dislikeCountsAreRead() {
        val v = Dislikes.parseVotes("""{"id":"dQw4w9WgXcQ","likes":18000000,"dislikes":240000,"rating":4.9,"viewCount":1500000000}""")!!
        assertEquals(18_000_000L, v.likes)
        assertEquals(240_000L, v.dislikes)
        // no dislikes figure: nothing to show
        assertNull(Dislikes.parseVotes("""{"likes":5}"""))
        assertNull(Dislikes.parseVotes("nope"))
        // a missing likes figure is zero, the dislikes are still shown
        assertEquals(0L, Dislikes.parseVotes("""{"dislikes":7}""")!!.likes)
    }

    // ---- LRCLIB

    @Test fun timedLyricsAreReadInOrder() {
        val l = Lyrics.lrc("[00:12.50] second\n[00:01.00] first\nnot a line\n[01:02.345] [01:30.00] both times\n[00:00.00]")
        assertEquals(listOf(0L, 1_000L, 12_500L, 62_345L, 90_000L), l.map { it.ms })
        assertEquals("first", l[1].text)
        assertEquals("both times", l[3].text)
        assertEquals("both times", l[4].text)
        // a blank line stays as a pause
        assertEquals("", l[0].text)
    }

    @Test fun lyricSearchesUseTheSongNotTheVideosDecoration() {
        val q = Lyrics.queries("[MV] IU(아이유) _ Blueming(블루밍)", "이지금 [IU Official]")
        assertTrue(q.toString(), q.isNotEmpty() && q.size <= 5)
        assertTrue(q.toString(), q.any { it.contains("Blueming") })
        assertTrue(q.toString(), q.none { it.contains("[") || it.contains("MV") })
        val topic = Lyrics.queries("Blinding Lights", "The Weeknd - Topic")
        assertTrue(topic.toString(), topic.first().contains("Blinding Lights") && topic.first().contains("The Weeknd"))
        assertTrue(topic.toString(), topic.none { it.contains("Topic") })
        val dash = Lyrics.queries("Daft Punk - Get Lucky (Official Audio)", "Daft Punk")
        assertTrue(dash.toString(), dash.first().startsWith("Get Lucky"))
        assertTrue(Lyrics.queries("", "").isEmpty())
    }

    @Test fun theResultOfTheRightLengthIsChosenAndTimedLyricsWin() {
        val list = parse("""[
          {"trackName":"Song","duration":230,"instrumental":false,"plainLyrics":"words","syncedLyrics":null},
          {"trackName":"Song","duration":201.2,"instrumental":false,"plainLyrics":"words","syncedLyrics":"[00:01.00] words"},
          {"trackName":"Song","duration":200.0,"instrumental":true,"plainLyrics":"x","syncedLyrics":"[00:01.00] x"}]""").arr
        val pick = Lyrics.choose(list, 200)!!
        assertEquals("[00:01.00] words", pick.at("syncedLyrics").str)
        // none within 5 seconds of 120: nothing fits
        assertNull(Lyrics.choose(list, 120))
        // an unknown length takes the first that has words
        assertNotNull(Lyrics.choose(list, 0))
    }

    @Test fun aLooseMatchNeedsTheSongsNameInTheSearch() {
        val list = parse("""[{"trackName":"Blueming","duration":217,"instrumental":false,"plainLyrics":"words"},
                            {"trackName":"Other","duration":217,"instrumental":false,"plainLyrics":"more"}]""").arr
        assertEquals("Blueming", Lyrics.loose(list, "Blueming IU")!!.at("trackName").str)
        assertNull(Lyrics.loose(list, "Something else"))
    }
}
