package app.ytlite.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlin.concurrent.Volatile

/** Everything the app asks YouTube, straight from this device. */
object YouTube {

    enum class Filter(val params: String?) {
        ALL(null),
        VIDEOS("EgIQAQ%3D%3D"),
        CHANNELS("EgIQAg%3D%3D"),
        PLAYLISTS("EgIQAw%3D%3D"),
        SHORT("EgIYAQ%3D%3D"),          // videos under 4 minutes (used for Shorts)
    }

    enum class Tab(val params: String) {
        VIDEOS("EgZ2aWRlb3PyBgQKAjoA"),
        SHORTS("EgZzaG9ydHPyBgUKA5oBAA%3D%3D"),
        LIVE("EgdzdHJlYW1z8gYECgJ6AA%3D%3D"),
        PLAYLISTS("EglwbGF5bGlzdHPyBgQKAkIA"),
    }

    private fun enc(s: String) = urlEncode(s)

    // ------------------------------------------------------------------ search
    // The functions below read an answer of several hundred KB of JSON after it arrives (the walk is the slow part on four small cores).
    // The screens ask from the main thread, so all of it runs on Default: a video opening or a list scrolling in no longer waits for it.
    suspend fun search(query: String, filter: Filter = Filter.ALL): Page<Item> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("search", mapOf("query" to query, "params" to filter.params?.let { urlDecode(it) }))
        val root = d.at("contents")
        Page(parseItems(root), continuationOf(root))
    }

    /** a search with YouTube's filters (upload date, length, live, order) */
    suspend fun search(query: String, o: SearchOptions): Page<Item> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("search", mapOf("query" to query, "params" to o.params()))
        val root = d.at("contents")
        Page(parseItems(root), continuationOf(root))
    }

    suspend fun searchMore(token: String): Page<Item> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("search", mapOf("continuation" to token))
        val root = d.at("onResponseReceivedCommands")
        Page(parseItems(root), continuationOf(root))
    }

    suspend fun suggestions(q: String): List<String> {
        if (q.isBlank()) return emptyList()
        val t = Net.get("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=${InnerTube.hl}&q=${enc(q)}")
        return parse(t).at("1").arr.mapNotNull { it.str }
    }

    // ------------------------------------------------------------------ player
    /**
     * The way to play videos picked in the player (Settings → Playback method): "" the usual order, else one of
     * [methods]. A picked one is asked straight from this device, nothing else tried, so a video it can't play says so.
     */
    @Volatile var force: String = ""

    /** Settings → Play with the account: "auto" (the account's own player first once Premium's formats were seen), "always", "off" */
    @Volatile var accountMode = "auto"
    private fun accountOn() = accountMode != "off" && Account.isSignedIn
    private fun accountFirst() = accountOn() && Cipher.available && (accountMode == "always" || Account.premium)

    /** M28: the player clients [stream] can ask, by the names a [Stream.client] carries */
    fun clientNames(): Set<String> = (Clients.PLAYERS.map { it.name } + Clients.KIDS.name + (if (Cipher.available) listOf(Clients.TV.name) else emptyList())).toSet()

    /** the ways this device can play a video, for the player's menu */
    val methods: List<String> get() = listOfNotNull("VISIONOS", "IOS_PRODUCER", "ANDROID_VR", "KIDS", if (Cipher.available) "TV" else null)

    /**
     * [avoid]: player clients whose links YouTube just refused for this video (M28): the player's recovery asks
     * the others first, so a client whose links keep failing is not asked again and again behind a spinner.
     * When every other client fails too, the usual order is tried once more.
     */
    suspend fun stream(id: String, avoid: Set<String> = emptySet()): Stream {
        when (force) {
            "VISIONOS" -> return player(id, Clients.VISIONOS)
            "IOS_PRODUCER" -> return player(id, Clients.IOS_PRODUCER)
            "ANDROID_VR" -> return player(id, Clients.ANDROID_VR)
            "KIDS" -> return player(id, Clients.KIDS)
            "TV" -> if (Cipher.available) return tv(id)
        }
        if (avoid.isNotEmpty()) {
            try { return liveOr(id, device(id, avoid)) } catch (e: YtError) { if (e.kind == YtError.Kind.NETWORK) throw e }
        }
        return liveOr(id, device(id))
    }

    /** From this device. Tries each player client until one gives playable URLs. */
    private suspend fun device(id: String, avoid: Set<String> = emptySet()): Stream {
        val tvOk = Clients.TV.name !in avoid
        // signed in with Premium (or "always"): the account's own player first, the TV client with its token: no start ad, and
        // the formats Premium gets. Any trouble and the usual clients below take over.
        // asked off the caller's thread: the player asks from the main thread, and the first answer reads the vault (the Keystore)
        val viaAccount = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { accountFirst() }
        if (viaAccount && tvOk) {
            // not waiting long for the solver: cold, it is read in the background and this video goes the usual way (see Cipher.readyWithin)
            try { return tv(id, patient = false) } catch (e: YtError) { if (e.kind == YtError.Kind.NETWORK) throw e } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
        }
        var first: YtError? = null
        for (attempt in 0..1) {
            var walled = true
            // Android VR's streams stop about a minute in: it waits until Kids and the TV client have had their turn
            val (cutShort, whole) = Clients.PLAYERS.partition { it.name == "ANDROID_VR" }
            for (c in whole) {
                if (c.name in avoid) continue
                try {
                    return player(id, c)
                } catch (e: YtError) {
                    if (first == null || first.kind == YtError.Kind.LOGIN) first = e
                    if (e.kind == YtError.Kind.NETWORK) throw e
                    if (e.kind != YtError.Kind.LOGIN) walled = false
                }
            }
            // the token-free clients said "not available" (made for kids, some labels) or are walled:
            // YouTube Kids serves the ones made for kids as they are, the TV client (links unlocked) the rest
            if (attempt == 0 && first?.kind != YtError.Kind.AGE && Clients.KIDS.name !in avoid) {
                try { return player(id, Clients.KIDS) } catch (e: YtError) { if (e.kind == YtError.Kind.NETWORK) throw e }
            }
            if (attempt == 0 && tvOk && (first?.kind != YtError.Kind.AGE || accountOn()) && Cipher.available) {
                try { return tv(id) } catch (e: YtError) { if (e.kind == YtError.Kind.NETWORK) throw e } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
            }
            for (c in cutShort) {
                if (c.name in avoid) continue
                try { return player(id, c) } catch (e: YtError) {
                    if (first == null || first.kind == YtError.Kind.LOGIN) first = e
                    if (e.kind == YtError.Kind.NETWORK) throw e
                    if (e.kind != YtError.Kind.LOGIN) walled = false
                }
            }
            // every client asked to sign in: the wall is on this visitor identity, so try a new one
            if (!walled || attempt == 1 || !InnerTube.reroll()) break
            first = null
        }
        throw first ?: YtError("This video can't be played")
    }

    /** how long a video that could go the usual way waits for the account's solver to be ready */
    private const val SOLVER_PATIENCE_MS = 8_000L

    /**
     * The TV client's answer, its locked links opened by [Cipher]; [patient]: nothing else can play this video, so wait for the solver as long as it takes.
     * M37: when the solver works with a player kept from before and YouTube doesn't take that any more, once more with its newest one (reading that
     * takes half a minute, so not for a video that can go the usual way: [Cipher] reads it soon, in the background).
     */
    private suspend fun tv(id: String, patient: Boolean = true): Stream {
        var with: String? = null
        val (s, open) = try {
            tvOnce(id, patient) { with = it }
        } catch (e: YtError) {
            // (a demand to sign in or a refused question is about this address or client, whatever the player)
            if (!patient || e.kind != YtError.Kind.UNAVAILABLE || !Cipher.renewed(with)) throw e
            return tvOnce(id, patient).first
        }
        // (a player known to be YouTube's own was right: what doesn't open yet is the ad's doing; and no answer at all is the connection's)
        if (open || Cipher.sureOf(with) || opens(s) != false) return s
        if (!patient) throw YtError("The links don't open", YtError.Kind.UNAVAILABLE)
        return if (Cipher.renewed(with)) tvOnce(id, patient).first else s
    }

    /** a TV answer, and when it came: the wait behind its start ad is counted from there */
    private class TvAnswer(val d: JsonElement, val at: Long)

    private suspend fun askTv(id: String, sts: Int): TvAnswer {
        val ctx = kotlinx.serialization.json.buildJsonObject {
            put("contentPlaybackContext", kotlinx.serialization.json.buildJsonObject { put("signatureTimestamp", kotlinx.serialization.json.JsonPrimitive(sts)) })
        }
        val signed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Account.isSignedIn }
        val d = InnerTube.call("player", mapOf("videoId" to id, "contentCheckOk" to true, "racyCheckOk" to true, "playbackContext" to ctx), Clients.TV, authenticated = accountMode != "off" && signed)
        val at = Sys.nowMs()
        if (signed && d.at("streamingData.adaptiveFormats").arr.any { (it.at("qualityLabel").str ?: "").contains("Premium", true) }) Account.sawPremium()
        return TvAnswer(d, at)
    }

    /** the stream, and whether its links were seen to open; [with] is told the player the solver worked with */
    private suspend fun tvOnce(id: String, patient: Boolean, with: (String?) -> Unit = {}): Pair<Stream, Boolean> {
        val answer = if (!patient) {
            val sts = Cipher.readyWithin(SOLVER_PATIENCE_MS) ?: throw YtError("No player script", YtError.Kind.UNAVAILABLE)
            with(Cipher.loaded)
            askTv(id, sts)
        } else kotlinx.coroutines.coroutineScope {
            // M37: a cold solver reads its script for seconds (half a minute when it is new): YouTube is asked meanwhile, and the wait behind the start ad runs too
            var early: Pair<Int, kotlinx.coroutines.Deferred<Result<TvAnswer>>>? = null
            val sts = Cipher.ready { t -> early?.second?.cancel(); early = t to async { runCatching { askTv(id, t) } } }
            val asked = early
            if (sts == null) { asked?.second?.cancel(); throw YtError("No player script", YtError.Kind.UNAVAILABLE) }
            with(Cipher.loaded)
            if (asked == null || asked.first != sts) { asked?.second?.cancel(); askTv(id, sts) }
            else {
                val lost = asked.second.isCompleted     // (a connection that was gone for a moment while the script was read must not cost the video)
                asked.second.await().getOrElse { e -> if (lost && (e as? YtError)?.kind == YtError.Kind.NETWORK) askTv(id, sts) else throw e }
            }
        }
        val d = answer.d
        // M28: off the caller's thread (the player asks from the main thread): the answer is hundreds of kilobytes
        val s = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val urls = Cipher.urls(d.at("streamingData.adaptiveFormats").arr)
            parse(id, d, Clients.TV) { i -> urls[i] }
        }
        if (s.video.isEmpty() || s.audio.isEmpty()) throw YtError("No playable streams", YtError.Kind.UNAVAILABLE)
        // YouTube holds the links back behind the start ad it placed (up to 0.8 of its skip offset), but they
        // often open sooner: ask for one byte every half second instead of waiting it all out
        val until = answer.at + Cipher.prerollMs(d)
        while (Sys.nowMs() < until) {
            if (opens(s) == true) return s to true
            kotlinx.coroutines.delay(500)
        }
        return s to false
    }

    /** one byte of the picture and one of the sound (the player needs both, and one open does not always mean the other is): false when YouTube turns one away, null when no answer comes */
    private suspend fun opens(s: Stream): Boolean? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        for (probe in listOf(s.video.first().url, s.audio.first().url)) {
            val open = runCatching {
                Net.client.newCall(okhttp3.Request.Builder().url("$probe&range=0-0").build()).execute().use { it.isSuccessful }
            }.getOrNull()
            if (open != true) return@withContext open
        }
        true
    }

    /** a live playlist is served on this device with hours more of the stream in front, to go back as on YouTube */
    private suspend fun liveOr(id: String, s: Stream): Stream {
        if (s.live && s.hls != null) return LiveDvr.master(s.hls)?.let { s.copy(hls = it) } ?: s
        return s
    }
    /** one client's answer for a video, as it is: for the engine check and repair tools (the app goes through [stream]) */
    suspend fun playerWith(id: String, c: Client): Stream = player(id, c)

    private suspend fun player(id: String, c: Client): Stream {
        val d = InnerTube.call("player", mapOf("videoId" to id, "contentCheckOk" to true, "racyCheckOk" to true), c)
        return withContext(Dispatchers.Default) { parse(id, d, c) { null } }
    }

    /** a player answer as a Stream; [unlocked] gives a format's URL by its index when it came locked */
    private fun parse(id: String, d: JsonElement, c: Client, unlocked: (Int) -> String?): Stream {
        val ps = d.at("playabilityStatus")
        val status = ps.at("status").str ?: "ERROR"
        if (status != "OK") {
            val reason = ps.at("reason").str ?: ps.at("errorScreen")?.findFirst("reason").text ?: "This video is unavailable"
            val kind = when {
                status == "LOGIN_REQUIRED" && reason.contains("age", true) -> YtError.Kind.AGE
                status == "LOGIN_REQUIRED" -> YtError.Kind.LOGIN
                else -> YtError.Kind.UNAVAILABLE
            }
            throw YtError(reason, kind)
        }
        val vd = d.at("videoDetails")
        val sd = d.at("streamingData")
        val formats = sd.at("adaptiveFormats").arr.mapIndexedNotNull { i, f -> format(f, unlocked(i)) }.filter { !it.drc }
        val hls = sd.at("hlsManifestUrl").str
        if (formats.isEmpty() && hls == null) throw YtError("No playable streams", YtError.Kind.UNAVAILABLE)
        val caps = d.at("captions.playerCaptionsTracklistRenderer.captionTracks").arr.mapNotNull { t ->
            val url = t.at("baseUrl").str ?: return@mapNotNull null
            Caption(t.at("languageCode").str ?: "", t.at("name").text ?: "", url, t.at("kind").str == "asr")
        }
        return Stream(
            id = id,
            title = vd.at("title").str ?: "",
            author = vd.at("author").str ?: "",
            channelId = vd.at("channelId").str ?: "",
            lengthSec = vd.at("lengthSeconds").int ?: 0,
            views = vd.at("viewCount").long ?: 0,
            description = vd.at("shortDescription").str ?: "",
            keywords = vd.at("keywords").arr.mapNotNull { it.str },
            live = vd.at("isLive").bool,
            hls = hls,
            video = formats.filter { it.isVideo },
            audio = originalFirst(formats.filter { !it.isVideo }),
            captions = caps,
            expiresAt = Sys.nowMs() / 1000 + (sd.at("expiresInSeconds").long ?: 18000),
            client = c.name,
            storyboard = d.at("storyboards.playerStoryboardSpecRenderer.spec").str,
            latency = latencyClass(vd.at("latencyClass").str),
            loudnessDb = loudnessIn(d),
        )
    }

    private fun range(e: JsonElement?): LongRange? {
        val s = e.at("start").long ?: return null
        val t = e.at("end").long ?: return null
        return s..t
    }

    private fun format(f: JsonElement, unlocked: String? = null): Format? {
        val url = unlocked ?: f.at("url").str ?: return null     // a locked one only when Cipher opened it
        val mimeFull = f.at("mimeType").str ?: return null
        val mime = mimeFull.substringBefore(';').trim()
        val codecs = mimeFull.substringAfter("codecs=\"", "").substringBefore('"')
        return Format(
            itag = f.at("itag").int ?: 0,
            url = url,
            mime = mime,
            codecs = codecs,
            width = f.at("width").int ?: 0,
            height = f.at("height").int ?: 0,
            fps = f.at("fps").int ?: 0,
            bitrate = f.at("bitrate").int ?: 0,
            contentLength = f.at("contentLength").long ?: 0,
            initRange = range(f.at("initRange")),
            indexRange = range(f.at("indexRange")),
            qualityLabel = f.at("qualityLabel").str ?: "",
            sampleRate = f.at("audioSampleRate").int ?: 0,
            channels = f.at("audioChannels").int ?: 2,
            audioTrack = f.at("audioTrack.id").str,
            audioTrackName = f.at("audioTrack.displayName").str,
            audioDefault = f.at("audioTrack.audioIsDefault").str?.let { it == "true" } ?: true,
            drc = f.at("isDrc").bool,
            xtags = f.at("xtags").str?.let(::xtags),
            durationMs = f.at("approxDurationMs").long ?: 0,
        )
    }

    /** the format's "xtags" (url-safe base64 of key/value pairs) as "acont=original:lang=en-US"; null when unreadable */
    internal fun xtags(b64: String): String? = runCatching {
        val b = java.util.Base64.getUrlDecoder().decode(b64.trimEnd('='))
        var i = 0
        fun varint(): Int { var r = 0; var sh = 0; while (true) { val x = b[i++].toInt() and 0xff; r = r or ((x and 0x7f) shl sh); if (x < 0x80) return r; sh += 7 } }
        fun str(end: Int): Map<Int, String> {
            val m = HashMap<Int, String>()
            while (i < end) { val tag = varint(); if (tag and 7 != 2) return m; val n = varint(); if (n < 0 || n > end - i) return m; m[tag shr 3] = String(b, i, n, Charsets.UTF_8); i += n }
            return m
        }
        val out = ArrayList<String>()
        while (i < b.size) {
            val tag = varint(); if (tag and 7 != 2) break
            // a length comes from the server: one that is negative or past the end would move [i] back, and the loop would never end
            val n = varint(); if (n < 0 || n > b.size - i) break
            val end = i + n
            val kv = str(end); i = end
            if (tag shr 3 == 1 && kv[1] != null) out += kv[1] + "=" + (kv[2] ?: "")
        }
        out.joinToString(":").ifEmpty { null }
    }.getOrNull()

    // ------------------------------------------------------------------ watch page
    suspend fun details(id: String): Details = withContext(Dispatchers.Default) {
        val d = InnerTube.call("next", mapOf("videoId" to id))
        val watch = d.at("contents.twoColumnWatchNextResults")
        val primary = watch?.findFirst("videoPrimaryInfoRenderer")
        val owner = watch?.findFirst("videoOwnerRenderer")
        val like = watch?.findFirst("segmentedLikeDislikeButtonViewModel")
        val related = watch.at("secondaryResults.secondaryResults")
        val panels = d.at("engagementPanels").arr.map { it.at("engagementPanelSectionListRenderer") }
        val comments = panels.firstOrNull { it.at("panelIdentifier").str == "engagement-panel-comments-section" }
        val commentsToken = comments.at("content")?.findFirst("token").str
            ?: watch?.findAll("itemSectionRenderer")?.firstOrNull { it.at("sectionIdentifier").str == "comment-item-section" }
                ?.findFirst("token").str
        Details(
            title = primary.at("title").text ?: "",
            author = owner.at("title").text ?: "",
            channelId = owner.at("navigationEndpoint.browseEndpoint.browseId").str ?: "",
            likesText = like.at("likeButtonViewModel.likeButtonViewModel.toggleButtonViewModel.toggleButtonViewModel.defaultButtonViewModel.buttonViewModel.title").str ?: "",
            subsText = owner.at("subscriberCountText").text ?: "",
            avatar = bestImage(owner.at("thumbnail")).ifEmpty { bestImage(watch?.findFirst("decoratedAvatarViewModel")) },
            publishedText = primary.at("relativeDateText").text ?: primary.at("dateText").text ?: "",
            viewsText = primary.at("viewCount.videoViewCountRenderer.viewCount").text ?: "",
            related = parseItems(related),
            relatedNext = continuationOf(related),
            commentsToken = commentsToken,
            // "Top" / "Newest" sit in the comments panel's header
            commentSorts = comments.at("header")?.findFirst("sortFilterSubMenuRenderer", emptySet()).at("subMenuItems").arr.mapNotNull { m ->
                val t = m.findFirst("token", emptySet()).str ?: return@mapNotNull null
                (m.at("title").str ?: return@mapNotNull null) to t
            },
            commentsCount = comments.at("header")?.findFirst("contextualInfo").text ?: "",
            // the chapters the seek bar shows (the video's own, or YouTube's automatic ones)
            chapters = d.at("playerOverlays.playerOverlayRenderer.decoratedPlayerBarRenderer.decoratedPlayerBarRenderer.playerBar.multiMarkersPlayerBarRenderer.markersMap").arr
                .firstOrNull { (it.at("key").str ?: "").contains("CHAPTERS") }?.at("value.chapters").arr.mapNotNull { c ->
                    val r = c.at("chapterRenderer") ?: return@mapNotNull null
                    Chapter(r.at("title").text ?: "", r.at("timeRangeStartMillis").long ?: return@mapNotNull null, bestImage(r.at("thumbnail")))
                },
            heat = heatOf(d),
        )
    }

    suspend fun relatedMore(token: String): Page<Item> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("next", mapOf("continuation" to token))
        val root = d.at("onResponseReceivedEndpoints")
        Page(parseItems(root), continuationOf(root))
    }

    /**
     * The Shorts YouTube's own app plays after [seed], 8 to a page ([cont] for the next page), from its
     * Shorts-only list (reel_watch_sequence). They come as ids only: the title arrives with each one's stream.
     * The list's key is what the Shorts page itself carries, {1: id, 5: {3: 12}}, made here from the id.
     */
    suspend fun shortsAfter(seed: String, cont: String? = null): Page<Video> {
        val key = cont ?: run {
            val id = seed.encodeToByteArray()
            val b = byteArrayOf(0x0a, id.size.toByte()) + id + byteArrayOf(0x2a, 2, 0x18, 12)
            @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
            urlEncode(kotlin.io.encoding.Base64.encode(b))      // as the page has it: "...GAw%3D"
        }
        val d = InnerTube.call("reel/reel_watch_sequence", mapOf("sequenceParams" to key), Clients.VISIONOS)
        val ids = d.at("entries").arr.mapNotNull { it.at("command.reelWatchEndpoint.videoId").str }
            .filter { it != seed && Regex("[\\w-]{11}").matches(it) }.distinct()
        return Page(ids.map { Video(it, "", short = true) }, d.at("continuation").str ?: d.at("continuationEndpoint.continuationCommand.token").str)
    }

    /** One page of comments, or of replies when [token] is a thread's replies token. */
    suspend fun comments(token: String): Page<Comment> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("next", mapOf("continuation" to token))
        val payloads = HashMap<String, JsonElement>()
        for (m in d.at("frameworkUpdates.entityBatchUpdate.mutations").arr) {
            val p = m.at("payload.commentEntityPayload") ?: continue
            p.at("properties.commentId").str?.let { payloads[it] = p }
        }
        val endpoints = d.at("onResponseReceivedEndpoints").arr
        // the items of this page: the last list in the response (the first one is the header on page 1)
        val items = endpoints.flatMap {
            (it.at("reloadContinuationItemsCommand.continuationItems") ?: it.at("appendContinuationItemsAction.continuationItems")).arr
        }
        val out = ArrayList<Comment>()
        for (it in items) {
            val thread = it.at("commentThreadRenderer")
            val vm = (thread?.at("commentViewModel.commentViewModel") ?: it.at("commentViewModel")) ?: continue
            val cid = vm.at("commentId").str ?: continue
            val p = payloads[cid] ?: continue
            val token2 = thread?.at("replies")?.findFirst("token").str
            out += Comment(
                id = cid,
                author = p.at("author.displayName").str ?: "",
                avatar = https(p.at("author.avatarThumbnailUrl").str),
                text = p.at("properties.content.content").str ?: "",
                likes = p.at("toolbar.likeCountNotliked").str?.trim() ?: "",
                replies = countOf(p.at("toolbar.replyCount").str).toInt(),
                published = p.at("properties.publishedTime").str ?: "",
                channelId = p.at("author.channelId").str ?: "",
                repliesToken = token2,
                byCreator = p.at("author.isCreator").bool,
                pinned = vm.at("pinnedText") != null,
            )
        }
        val next = items.lastOrNull()?.let { last ->
            (last.at("continuationItemRenderer") ?: return@let null).let { cr ->
                cr.findFirst("token").str
            }
        }
        Page(out, next)
    }

    // ------------------------------------------------------------------ channels and playlists
    /** the search box inside a channel */
    private const val CHANNEL_SEARCH = "EgZzZWFyY2jyBgQKAloA"

    suspend fun channel(id: String, tab: Tab = Tab.VIDEOS): ChannelPage = channel(id, tab.params)

    /** The tab [params] stands for (one of [ChannelPage.tabs]); null is the channel's first tab, Home. */
    suspend fun channel(id: String, params: String?): ChannelPage = withContext(Dispatchers.Default) {
        val d = InnerTube.call("browse", mapOf("browseId" to id, "params" to params?.let(::urlDecode)))
        val tabs = d.at("contents.twoColumnBrowseResultsRenderer.tabs").arr
        val sel = selectedTab(d)
        val sections = sel.at("sectionListRenderer.contents").arr
        val player = sections.firstNotNullOfOrNull { it.at("itemSectionRenderer.contents.0.channelVideoPlayerRenderer") }
        val head = d.at("header")?.findFirst("pageHeaderViewModel")
        val attr = head.at("attribution.attributionViewModel")
        val rows = head.at("metadata.contentMetadataViewModel.metadataRows").arr.map { r ->
            r.at("metadataParts").arr.mapNotNull { it.at("text").text }
        }.flatten()
        val stats = rows.filter { !it.startsWith("@") && it.any(Char::isDigit) }   // [subscribers, videos]
        val old = d.at("header.c4TabbedHeaderRenderer")
        val meta = d.at("metadata.channelMetadataRenderer")
        val preview = head?.findFirst("descriptionPreviewViewModel")
        ChannelPage(
            id = id,
            name = head.at("title").text ?: old.at("title").str ?: meta.at("title").str ?: "",
            avatar = bestImage(head.at("image") ?: old.at("avatar") ?: meta.at("avatar")),
            banner = bestImage(head.at("banner") ?: old.at("banner")),
            handle = rows.firstOrNull { it.startsWith("@") } ?: "",
            subsText = stats.getOrNull(0) ?: old.at("subscriberCountText").text ?: "",
            videoCountText = stats.getOrNull(1) ?: "",
            items = Page(parseItems(sel), continuationOf(sel)),
            description = preview.at("description.content").str ?: meta.at("description").str ?: "",
            // "...more" opens a panel that is loaded with this token
            aboutToken = (preview ?: head)?.findFirst("continuationCommand").at("token").str,
            tabs = tabs.mapNotNull { t ->
                val r = t.at("tabRenderer") ?: return@mapNotNull null
                val p = r.at("endpoint.browseEndpoint.params").str ?: return@mapNotNull null
                val kind = r.at("endpoint.commandMetadata.webCommandMetadata.url").str?.substringAfterLast('/') ?: ""
                ChannelTab(r.at("title").str ?: kind, p, kind)
            },
            searchable = tabs.any { it.at("expandableTabRenderer") != null },
            linkText = attr.at("text.content").str?.trim() ?: "",
            linkMore = attr.at("suffix.content").str?.trim() ?: "",
            featured = player?.at("videoId").str?.let { v ->
                val views = player.at("viewCountText").text ?: ""
                Video(v, player.at("title").text ?: "", author = head.at("title").text ?: "", channelId = id,
                    viewsText = views, views = countOf(views), publishedText = player.at("publishedTimeText").text ?: "")
            },
            featuredText = player.at("description").text ?: "",
            shelves = Page(parseShelves(sections, id), continuationOf(sel)),
            posts = Page(parsePosts(sel), continuationOf(sel)),
            popular = popularToken(sel),
        )
    }

    /** the content of the tab a browse response opened */
    private fun selectedTab(d: JsonElement): JsonElement? {
        val tabs = d.at("contents.twoColumnBrowseResultsRenderer.tabs").arr
        val t = tabs.firstOrNull { it.at("tabRenderer.selected").bool || it.at("expandableTabRenderer.selected").bool } ?: tabs.firstOrNull()
        return (t.at("tabRenderer") ?: t.at("expandableTabRenderer")).at("content")
    }

    /** more rows of a channel's Home tab */
    suspend fun shelvesMore(token: String, channelId: String): Page<Shelf> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("browse", mapOf("continuation" to token))
        val root = d.at("onResponseReceivedActions") ?: d.at("onResponseReceivedEndpoints")
        val sections = root.arr.flatMap { it.at("appendContinuationItemsAction.continuationItems").arr }
        Page(parseShelves(sections, channelId), continuationOf(root))
    }

    /** more of a channel's posts */
    suspend fun postsMore(token: String): Page<Post> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("browse", mapOf("continuation" to token))
        val root = d.at("onResponseReceivedActions") ?: d.at("onResponseReceivedEndpoints")
        Page(parsePosts(root), continuationOf(root))
    }

    /** the search inside a channel (more pages come from [browseMore]) */
    suspend fun channelSearch(id: String, query: String): Page<Item> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("browse", mapOf("browseId" to id, "params" to urlDecode(CHANNEL_SEARCH), "query" to query))
        val sel = selectedTab(d)
        Page(parseItems(sel), continuationOf(sel))
    }

    /** what "...more" on a channel shows: the whole description, links, country, joined date, views */
    suspend fun channelAbout(token: String): ChannelAbout = withContext(Dispatchers.Default) {
        val d = InnerTube.call("browse", mapOf("continuation" to token))
        val a = d.findFirst("aboutChannelViewModel") ?: throw YtError("This channel has no details", YtError.Kind.UNAVAILABLE)
        ChannelAbout(
            description = a.at("description").str ?: "",
            links = a.at("links").arr.mapNotNull { l ->
                val m = l.at("channelExternalLinkViewModel") ?: return@mapNotNull null
                val text = m.at("link.content").str ?: return@mapNotNull null
                // YouTube's redirect page carries the real address in q=
                val redirect = m.findFirst("urlEndpoint").at("url").str ?: ""
                val url = Regex("[?&]q=([^&]+)").find(redirect)?.groupValues?.get(1)?.let(::urlDecode)
                    ?: if (text.startsWith("http")) text else "https://$text"
                ChannelLink(m.at("title.content").str ?: text, text, url, m.at("favicon.sources").arr.lastOrNull().at("url").str ?: "")
            },
            url = a.at("displayCanonicalChannelUrl").str ?: a.at("canonicalChannelUrl").str ?: "",
            country = a.at("country").str ?: "",
            joinedText = a.at("joinedDateText.content").str ?: a.at("joinedDateText").text ?: "",
            viewsText = a.at("viewCountText").str ?: a.at("viewCountText").text ?: "",
            subsText = a.at("subscriberCountText").str ?: a.at("subscriberCountText").text ?: "",
            videoCountText = a.at("videoCountText").str ?: a.at("videoCountText").text ?: "",
        )
    }

    suspend fun browseMore(token: String): Page<Item> = withContext(Dispatchers.Default) {
        val d = InnerTube.call("browse", mapOf("continuation" to token))
        val root = d.at("onResponseReceivedActions") ?: d.at("onResponseReceivedEndpoints")
        Page(parseItems(root), continuationOf(root))
    }

    suspend fun playlist(id: String): PlaylistPage = withContext(Dispatchers.Default) {
        val d = InnerTube.call("browse", mapOf("browseId" to if (id.startsWith("VL")) id else "VL$id"))
        val head = d.at("header")?.findFirst("pageHeaderViewModel")
        val rows = head.at("metadata.contentMetadataViewModel.metadataRows").arr.map { r ->
            r.at("metadataParts").arr.mapNotNull { it.at("text").text }
        }
        val content = d.at("contents")
        PlaylistPage(
            id = id,
            title = head.at("title").text ?: d.at("metadata.playlistMetadataRenderer.title").str ?: "",
            author = rows.firstOrNull()?.firstOrNull() ?: "",
            countText = rows.flatten().firstOrNull { it.any(Char::isDigit) } ?: "",
            items = Page(parseItems(content).filterIsInstance<Video>(), playlistContinuationOf(content)),
        )
    }

    /** youtube.com/@handle, /c/name, /watch?v=, youtu.be/... -> what it points to */
    suspend fun resolve(url: String): Pair<String, String>? {
        Regex("(?:v=|youtu\\.be/|shorts/|live/|embed/)([\\w-]{11})").find(url)?.let { return "video" to it.groupValues[1] }
        Regex("list=([\\w-]+)").find(url)?.let { return "playlist" to it.groupValues[1] }
        Regex("channel/(UC[\\w-]{22})").find(url)?.let { return "channel" to it.groupValues[1] }
        val full = if (url.startsWith("@")) "https://www.youtube.com/$url" else url
        val d = InnerTube.call("navigation/resolve_url", mapOf("url" to full))
        d.at("endpoint.browseEndpoint.browseId").str?.let { return "channel" to it }
        d.at("endpoint.watchEndpoint.videoId").str?.let { return "video" to it }
        return null
    }

    // ------------------------------------------------------------------ feeds
    /** A channel's latest 15 uploads from its public RSS feed (cheap: one small request). */
    /** RSS failed lately, again and again (YouTube takes it down for hours now and then): go straight to the channel page */
    @Volatile private var rssDownUntil = 0L
    /** feeds that failed since the last one that worked */
    @Volatile private var rssFailed = 0

    /**
     * A channel's latest uploads: its RSS feed (exact times, one small request), or when that
     * fails its Videos tab, with the times worked out from "3 days ago".
     */
    suspend fun feed(channelId: String): List<Video> {
        if (Sys.nowMs() > rssDownUntil) {
            try {
                return rss(channelId).also { rssFailed = 0 }
            } catch (e: okio.IOException) {
                if (e is HttpError && e.code !in 500..599 && e.code != 404) throw e
                // This channel goes to its page. The feed is given up for an hour only when it keeps failing: one deleted channel (404)
                // or one dropped connection used to send EVERY channel to its page (a big answer each, 8 at once, on a 128 MB heap)
                if (++rssFailed >= RSS_GIVE_UP) rssDownUntil = Sys.nowMs() + 3_600_000
            }
        }
        val c = channel(channelId, Tab.VIDEOS)
        val now = Sys.nowMs() / 1000
        // the channel's Videos tab (when the RSS feed is down) also lists members-only videos, which won't play here
        return c.items.items.filterIsInstance<Video>().filter { !it.members }.map { v ->
            v.copy(author = v.author.ifEmpty { c.name }, channelId = channelId, publishedAt = ago(v.publishedText)?.let { now - it } ?: 0)
        }
    }

    private val AGO = Regex("(\\d+)\\s*(second|minute|hour|day|week|month|year|초|분|시간|일|주|개월|달|년)", RegexOption.IGNORE_CASE)

    /** "3 days ago" / "3일 전" → seconds; null when it can't be read */
    fun ago(text: String): Long? {
        val m = AGO.find(text) ?: return null
        val n = m.groupValues[1].toLong()
        val unit = when (m.groupValues[2].lowercase()) {
            "second", "초" -> 1L
            "minute", "분" -> 60L
            "hour", "시간" -> 3600L
            "day", "일" -> 86400L
            "week", "주" -> 7 * 86400L
            "month", "개월", "달" -> 30 * 86400L
            else -> 365 * 86400L
        }
        return n * unit
    }

    /** this many channels' feeds failing in a row means the feed itself is down */
    private const val RSS_GIVE_UP = 3

    // compiled once: rss() runs for every channel of a refresh, and used to compile four of these for every entry of every feed
    private val RSS_AUTHOR = Regex("<author>\\s*<name>([^<]*)</name>")
    private val RSS_ENTRY = Regex("<entry>(.*?)</entry>", RegexOption.DOT_MATCHES_ALL)
    private val RSS_ID = Regex("<yt:videoId>([\\w-]{11})</yt:videoId>")
    private val RSS_TITLE = Regex("<title>([^<]*)</title>")
    private val RSS_PUBLISHED = Regex("<published>([^<]+)</published>")
    private val RSS_VIEWS = Regex("views=\"(\\d+)\"")

    private suspend fun rss(channelId: String): List<Video> {
        val xml = Net.get("https://www.youtube.com/feeds/videos.xml?channel_id=$channelId")
        val author = RSS_AUTHOR.find(xml)?.groupValues?.get(1)?.let(::unxml) ?: ""
        return RSS_ENTRY.findAll(xml).mapNotNull { m ->
            val e = m.groupValues[1]
            val id = RSS_ID.find(e)?.groupValues?.get(1) ?: return@mapNotNull null
            val title = RSS_TITLE.find(e)?.groupValues?.get(1)?.let(::unxml) ?: ""
            val pub = RSS_PUBLISHED.find(e)?.groupValues?.get(1)
            val views = RSS_VIEWS.find(e)?.groupValues?.get(1)?.toLongOrNull() ?: 0
            val short = e.contains("/shorts/")
            Video(
                id, title, author, channelId,
                views = views,
                publishedAt = pub?.let { Sys.isoSeconds(it) } ?: 0,
                short = short,
            )
        }.toList()
    }

    private fun unxml(s: String) = s.replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&")

    /** WebVTT text of a caption track, optionally machine-translated to [to]. */
    fun captionUrl(c: Caption, to: String? = null): String =
        if (c.url.startsWith("file:")) c.url        // saved with a download: as it is
        else c.url + "&fmt=vtt" + (to?.takeIf { it != c.lang.substringBefore('-') }?.let { "&tlang=$it" } ?: "")
}
