package io.github.bogdanr.polyorama.agent.journey

import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.agent.photos.ImmichService.Out
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.core.journey.CurveRecorder
import io.github.bogdanr.polyorama.core.journey.JourneySync
import io.github.bogdanr.polyorama.core.journey.LiveJourney
import io.github.bogdanr.polyorama.core.journey.SongLink
import io.github.bogdanr.polyorama.core.journey.Story
import io.github.bogdanr.polyorama.core.journey.StoryBook
import io.github.bogdanr.polyorama.core.photos.PhotoBook
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.scene.Scenes
import io.github.bogdanr.polyorama.core.sky.SkyLayout
import java.util.concurrent.LinkedBlockingQueue

/**
 * "Constelatia" on this unit (life journey plan v4, phase 2/3).
 *
 *  - Every wall: the story's photos ([feed], one per run) and the hero's last [JourneySync].
 *  - The hero unit (the middle wall): a [HeroRun] that opens the song in the music app, follows
 *    its media session, hears its loudness, runs the [LiveJourney] and tells the other walls where
 *    the song is (about once a second, and at once on every cue or pause).
 *
 * HTTP ([handle], routed from the ApiServer):
 *
 *   GET  /api/journey                  remembered stories, readiness, the hero, the run
 *   GET  /api/journey/ready[?song=]    this unit's readiness (media access, music app, Immich)
 *   POST /api/journey/play?people=<id>,...&song=<link>   remember the story, start it on every wall
 *   POST /api/journey/play?id=<story id>                 replay a remembered story
 *   POST /api/journey/forget?id=       drop a remembered story
 *   POST /api/journey/pause[?on=1|0]   pause / resume the song and every wall (relayed to the hero)
 *   POST /api/journey/sync             (members only, text body) the hero's [JourneySync]
 */
class JourneyService(private val svc: AgentService) {
    val song = SongController(svc)

    private fun ok(o: Any?) = Out(200, Json.write(o) + "\n")
    private fun err(code: Int, msg: String) = Out(code, Json.of("error" to msg))

    // ---- Every wall ------------------------------------------------------------------------------

    fun book(): StoryBook = StoryBook.decode(svc.store.doc.get(StoryBook.KEY)) ?: StoryBook()

    private fun saveBook(b: StoryBook, why: String) { svc.store.put(StoryBook.KEY, StoryBook.encode(b), why) }

    @Volatile private var lastSync: JourneySync? = null
    @Volatile private var lastSyncAt = 0L

    /** The hero's latest message for run [runT0], null if none. */
    fun syncFor(runT0: Long): JourneySync? = lastSync?.takeIf { it.runT0 == runT0 }

    /** Milliseconds since the last message from the hero for [runT0] (Long.MAX_VALUE = never). */
    fun syncAgeMs(runT0: Long): Long =
        if (lastSync?.runT0 == runT0) SystemClock.elapsedRealtime() - lastSyncAt else Long.MAX_VALUE

    private fun received(s: JourneySync) {
        val old = lastSync
        if (old != null && old.runT0 > s.runT0) return // a late message from an older run
        lastSync = s
        lastSyncAt = SystemClock.elapsedRealtime()
    }

    private var feed: JourneyFeed? = null
    private var feedKey = ""
    private var feedLookAt = 0L

    /**
     * The photos of run ([t0], [seed], [slot]) on this unit, one feed per run. Null while the story
     * is not known here yet (the cluster document may arrive a moment after the scene state).
     */
    @Synchronized
    fun feed(t0: Long, seed: Long, slot: String): JourneyFeed? {
        val key = "$t0|$seed|$slot"
        if (key == feedKey) return feed
        val now = SystemClock.elapsedRealtime()
        if (now - feedLookAt < 1000) return null
        feedLookAt = now
        val story = book().pick(seed, slot) ?: return null
        feed?.close()
        feedKey = key
        feed = JourneyFeed(svc.immich, story, seed, t0)
        AgentLog.add("journey: run $t0, story ${story.id} (${story.people.size} people, ${story.song.key()})")
        return feed
    }

    /** The scene's surface went (GL thread): free the run's photos if the run is over. */
    @Synchronized
    fun ended(t0: Long) {
        if (!feedKey.startsWith("$t0|")) return
        if (running(t0)) return // only the surface went (menu, the music app in front)
        feed?.close(); feed = null; feedKey = ""
    }

    private fun running(t0: Long): Boolean =
        svc.cluster.view().state.let { it.scene == Scenes.CONSTELLATION.id && it.sceneT0 == t0 }

    /** The member on the middle wall (SkyLayout's hero), or this unit when alone. */
    fun heroUnit(): String {
        val ms = svc.store.members().sortedBy { it.wall }
        if (ms.size <= 1) return svc.store.unitId
        return ms[SkyLayout.heroWall(ms.size)].unitId
    }

    fun isHero(): Boolean = heroUnit() == svc.store.unitId

    // ---- The hero: the song and the clock ---------------------------------------------------------

    @Volatile private var hero: HeroRun? = null
    @Volatile private var started = false
    private val outbox = LinkedBlockingQueue<JourneySync>()

    /** Called once by the AgentService (after the cluster is up). */
    fun start() {
        if (started) return
        started = true
        Thread({ watch() }, "journey-watch").apply { isDaemon = true; start() }
        Thread({ sendLoop() }, "journey-send").apply { isDaemon = true; start() }
    }

    /** Follows the scene state: the hero part runs on the middle wall while Constelatia shows. */
    private fun watch() {
        while (true) {
            try {
                val s = svc.cluster.view().state
                val on = s.overlay == Overlay.SCENE && s.scene == Scenes.CONSTELLATION.id
                val h = hero
                if (on && isHero()) {
                    if (h == null || h.t0 != s.sceneT0) {
                        h?.stop("new run")
                        val slot = Scenes.CONSTELLATION.option(s.params, "story")
                        hero = HeroRun(s.sceneT0, s.seed, slot).also { it.start() }
                    }
                } else if (h != null) {
                    h.stop(if (on) "no longer the middle wall" else "scene stopped")
                    hero = null
                }
            } catch (e: Exception) {
                AgentLog.add("journey: watch ${e.javaClass.simpleName}: ${e.message}")
            }
            // Under a film with no hero running: a Constelatia started from a phone gets its hero up to 2 s later.
            val quiet = hero == null && io.github.bogdanr.polyorama.agent.apps.FilmQuiet.on
            try { Thread.sleep(if (quiet) 2000 else 500) } catch (_: InterruptedException) {}
        }
    }

    /** This wall takes [s] at once; the other walls get it from the sender thread (latest wins). */
    private fun publish(s: JourneySync) {
        received(s)
        outbox.clear()
        outbox.offer(s)
    }

    private fun sendLoop() {
        while (true) {
            val s = try { outbox.take() } catch (_: InterruptedException) { continue }
            try {
                val body = s.encode().toByteArray()
                for (m in svc.store.others()) {
                    if (m.addr.isBlank()) continue
                    Peers.request(m.addr, "POST", "/api/journey/sync", timeoutMs = 1000, body = body, contentType = "text/plain", connectMs = 500)
                }
            } catch (e: Exception) {
                AgentLog.add("journey: send ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /**
     * One run on the hero unit. It waits until everything is ready (2.3: media access, a music
     * app, Immich, photos), then opens the song, brings the launcher back, and follows the song
     * until it ends (then pauses the music app so it doesn't run on into the next song) or the
     * scene stops (then pauses it too).
     */
    private inner class HeroRun(val t0: Long, val seed: Long, val slot: String) {
        @Volatile private var alive = true
        private val thread = Thread({ run() }, "journey-hero").apply { isDaemon = true }
        private val meter = LevelMeter()
        private val recorder = CurveRecorder()
        /** Set by the remote / phone: true = pause, false = play (handled on the run's thread). */
        @Volatile var want: Boolean? = null
        @Volatile var paused = false
            private set
        @Volatile var problem: String? = null
            private set
        @Volatile var title: String? = null
            private set

        fun start() = thread.start()

        fun stop(why: String) {
            alive = false
            thread.interrupt()
            AgentLog.add("journey: hero run $t0 stops ($why)")
        }

        private fun sleep(ms: Long) { try { Thread.sleep(ms) } catch (_: InterruptedException) {} }

        private fun run() {
            var pkg: String? = null
            var playing = false
            try {
                val (st, f, player) = ready() ?: return
                st.song.quietMs?.let { ms -> problem = null; quiet(st, f, ms); return }
                pkg = player!!.first
                problem = null
                if (!song.open(player.first, player.second)) {
                    while (alive) { publish(JourneySync(t0, st.id, problem = JourneySync.NO_APP)); sleep(2000) }
                    return
                }
                if (song.recordGranted()) meter.start()
                follow(st, f, player.first) { playing = it }
            } catch (e: Exception) {
                AgentLog.add("journey: hero ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                meter.stop()
                if (playing && pkg != null) song.pause(pkg)
            }
        }

        /** Waits for the story, the media access, a music app, Immich and the photos. */
        private fun ready(): Triple<Story, JourneyFeed, Pair<String, String>?>? {
            val since = SystemClock.elapsedRealtime()
            while (alive) {
                val st = book().pick(seed, slot)
                val silent = st?.song?.quietMs != null
                val player = st?.takeIf { !silent }?.let { song.player(it.song) }
                val f = if (st != null) feed(t0, seed, slot) else null
                val why = when {
                    st == null -> JourneySync.NO_STORY
                    !silent && !song.listenerEnabled() -> JourneySync.NO_LISTENER
                    !silent && player == null -> JourneySync.NO_APP
                    !svc.immich.client.configured -> JourneySync.NO_IMMICH
                    f == null -> ""
                    f.status == JourneyFeed.Status.READY -> null
                    f.status == JourneyFeed.Status.EMPTY -> JourneySync.NO_PHOTOS
                    f.status == JourneyFeed.Status.NOT_CONFIGURED -> JourneySync.NO_IMMICH
                    f.status == JourneyFeed.Status.OFFLINE && SystemClock.elapsedRealtime() - since > 20_000 -> JourneySync.NO_IMMICH
                    else -> "" // still loading
                }
                if (why == null) return Triple(st!!, f!!, player)
                problem = why.ifEmpty { null }
                publish(JourneySync(t0, st?.id ?: "", songMs = st?.songMs ?: 0, problem = problem, title = st?.title))
                sleep(if (why.isEmpty()) 500 else 2000)
            }
            return null
        }

        /**
         * Follows the music app's session every 100 ms: show time of song position 0 (sent when it
         * moves by more than [JITTER_MS]: seeks, buffering), pause, length, loudness, the live
         * cues. Sends at once on any change, else once a second.
         */
        private fun follow(st: Story, f: JourneyFeed, pkg: String, playingNow: (Boolean) -> Unit) {
            val opened = SystemClock.elapsedRealtime()
            var lenMs = st.songMs ?: 0L
            var songT0: Long? = null
            var pausedAt = 0L
            var played = false
            var learned = false
            var lastPos = 0L
            var lastSent = 0L
            var live: LiveJourney? = null
            var fronted = false
            fun sync() = JourneySync(t0, st.id, songMs = lenMs, songT0 = songT0, paused = paused, pausedAtMs = pausedAt,
                slots = live?.slots, title = title ?: st.title)
            while (alive) {
                val now = SystemClock.elapsedRealtime()
                want?.let { w -> want = null; if (w) song.pause(pkg) else song.play(pkg) }
                // Back in front even if the song is slow to start (Android's grace is ~10 s).
                if (!fronted && now - opened > FRONT_LATEST_MS) { song.front(); fronted = true }
                // The app may still report the song it played before ours for a moment.
                if (now - opened < SETTLE_MS) { sleep(100); continue }
                val s = song.state(pkg)
                var changed = false
                if (s == null) {
                    if (played) break // the music app closed: the story ends with it
                    if (now - opened > NO_SONG_MS) {
                        problem = JourneySync.NO_SONG
                        publish(sync().copy(problem = problem))
                        sleep(2000)
                        continue
                    }
                } else {
                    if (problem == JourneySync.NO_SONG) { problem = null; changed = true }
                    if (s.durationMs > 0 && s.durationMs != lenMs && !played) {
                        lenMs = s.durationMs; f.song(lenMs); live = null; changed = true
                    }
                    val pos = s.posNow(now)
                    if (s.playing) {
                        if (!played) {
                            played = true
                            title = s.title
                            AgentLog.add("journey: song playing in $pkg (${lenMs / 1000} s)")
                        }
                        if (!fronted && now - opened > FRONT_AFTER_MS) { song.front(); fronted = true }
                        val t = svc.showMs() - pos
                        val old = songT0
                        if (old == null || paused || Math.abs(t - old) > JITTER_MS) { songT0 = t; changed = true }
                        if (paused) { paused = false; changed = true }
                        meter.level()?.let { lv -> recorder.add(pos, lv); live?.level(pos, lv) }
                    } else if (played && !paused && !s.ended) {
                        paused = true; pausedAt = pos; changed = true
                    }
                    playingNow(s.playing)
                    // The end: the session stops, the song reaches its end, or the app jumps to another song.
                    val atEnd = lenMs > 0 && pos >= lenMs - END_MARGIN_MS
                    val jumped = played && lastPos > 10_000 && pos + 5_000 < lastPos
                    if (played && (s.ended || atEnd || jumped)) {
                        song.pause(pkg); playingNow(false)
                        break
                    }
                    lastPos = pos
                    if (played && !learned && lenMs > 0) { learned = true; learn(st, lenMs, null) }
                    if (live == null) {
                        val b = f.built
                        if (b != null && b.songMs == lenMs) { live = LiveJourney(b.plan, b.fixedBig); changed = true }
                    }
                    val l = live
                    if (l != null && played && s.playing && l.step(pos).isNotEmpty()) changed = true
                }
                if (changed || now - lastSent >= 1000) { publish(sync().copy(problem = problem)); lastSent = now }
                sleep(100)
            }
            if (!alive) return
            // The song is over: the walls pull back (S6); what we heard is remembered for next time.
            val end = sync().copy(ended = true)
            publish(end)
            learn(st, lenMs, recorder.takeIf { it.coverage(lenMs) >= CURVE_COVERAGE }?.curve(lenMs))
            AgentLog.add("journey: song over")
            while (alive) { sleep(2000); publish(end) }
        }

        /**
         * A story without a song: our own silent clock of [lenMs] drives the walls, with the same
         * pause/resume and the same pull-back at the end. It starts once the plan is built, so
         * every wall opens the first photo on time.
         */
        private fun quiet(st: Story, f: JourneyFeed, lenMs: Long) {
            f.song(lenMs)
            var live: LiveJourney? = null
            var songT0: Long? = null
            var pausedAt = 0L
            var lastSent = 0L
            fun pos(): Long = if (paused) pausedAt else songT0?.let { svc.showMs() - it } ?: 0L
            fun sync() = JourneySync(t0, st.id, songMs = lenMs, songT0 = songT0, paused = paused, pausedAtMs = pausedAt,
                slots = live?.slots, title = st.title)
            AgentLog.add("journey: silent story ${lenMs / 1000} s")
            while (alive) {
                var changed = false
                if (live == null) {
                    val b = f.built
                    if (b != null && b.songMs == lenMs) {
                        live = LiveJourney(b.plan, b.fixedBig)
                        // A short lead so the walls get the clock before the first photo opens.
                        songT0 = svc.showMs() + QUIET_LEAD_MS
                        changed = true
                    }
                } else {
                    want?.let { w ->
                        want = null
                        if (w && !paused) { pausedAt = pos(); paused = true; changed = true }
                        if (!w && paused) { songT0 = svc.showMs() - pausedAt; paused = false; changed = true }
                    }
                    val p = pos()
                    if (!paused && p >= 0 && live.step(p).isNotEmpty()) changed = true
                    if (p >= lenMs) break
                }
                val now = SystemClock.elapsedRealtime()
                if (changed || now - lastSent >= 1000) { publish(sync()); lastSent = now }
                sleep(100)
            }
            if (!alive) return
            val end = sync().copy(ended = true)
            publish(end)
            AgentLog.add("journey: silent story over")
            while (alive) { sleep(2000); publish(end) }
        }

        /** Length, title and (after a full listen) loudness go into the story book (cluster doc). */
        private fun learn(st: Story, lenMs: Long, curve: io.github.bogdanr.polyorama.core.journey.LoudnessCurve?) {
            try {
                val ms = lenMs.takeIf { it in StoryBook.SONG_RANGE }
                saveBook(book().learn(st.song, ms, title?.take(StoryBook.TITLE_MAX), curve), "journey learned ${st.song.key()}")
            } catch (e: Exception) {
                AgentLog.add("journey: learn ${e.message}")
            }
        }
    }

    companion object {
        /** Song position changes smaller than this are clock noise, not seeks. */
        const val JITTER_MS = 60L
        /** No media session this long after opening the link: the walls say so. */
        const val NO_SONG_MS = 25_000L
        /** The launcher comes back once the song plays, but not before this (after opening the link)... */
        const val FRONT_AFTER_MS = 1_200L
        /** ...and at the latest after this, playing or not. */
        const val FRONT_LATEST_MS = 6_000L
        /** Session states this soon after opening the link are ignored (the previous song). */
        const val SETTLE_MS = 1_500L
        /** Stop the music app this close to the end (it would run on into the next song). */
        const val END_MARGIN_MS = 300L
        /** A silent story starts this long after its plan is ready (the clock reaches every wall). */
        const val QUIET_LEAD_MS = 1_500L
        /** Length of a story played without a link, when the phone doesn't say. */
        const val QUIET_DEFAULT_S = 180L
        /** A loudness curve is only kept if this much of the song was heard. */
        const val CURVE_COVERAGE = 0.8f
    }

    // ---- HTTP -------------------------------------------------------------------------------------

    /** Null if [path] is not ours. POSTs arrive with a caller (the ApiServer refuses them otherwise). */
    fun handle(method: String, path: String, q: Map<String, String>, caller: String?, body: ByteArray): Out? {
        if (path != "/api/journey" && !path.startsWith("/api/journey/")) return null
        return try {
            when {
                method == "GET" && path == "/api/journey" -> ok(overview())
                method == "GET" && path == "/api/journey/ready" -> ok(readyJson(SongLink.parse(q["song"]), q["song"]))
                method == "POST" && path == "/api/journey/sync" -> {
                    val s = JourneySync.decode(String(body, Charsets.UTF_8)) ?: return err(400, "body: a JourneySync")
                    received(s)
                    ok(Json.obj("ok" to true))
                }
                method == "POST" && path == "/api/journey/play" -> play(q, caller ?: "?")
                method == "POST" && path == "/api/journey/forget" -> {
                    val id = q["id"] ?: return err(400, "id=")
                    val b = book()
                    if (b.byId(id) == null) return err(404, "no story $id")
                    saveBook(b.forget(id), "journey forget by $caller")
                    ok(overview())
                }
                method == "POST" && path == "/api/journey/pause" -> pause(q["on"]?.let { it == "1" })
                method == "POST" && path == "/api/journey/fix" -> fix(q["what"].orEmpty())
                else -> err(404, "unknown journey call")
            }
        } catch (e: Exception) {
            AgentLog.add("journey: $method $path ${e.javaClass.simpleName}: ${e.message}")
            err(500, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun storyJson(s: Story, i: Int) = Json.obj(
        "id" to s.id,
        "slot" to StoryBook.SLOTS.getOrNull(i),
        "people" to s.people,
        "song" to s.song.key(),
        "link" to s.song.appUrl(),
        "title" to s.title,
        "song_ms" to s.songMs,
        "loudness" to (s.loudness != null),
        "played_ms" to s.lastPlayedMs.takeIf { it > 0 },
    )

    private fun overview(): Json.Obj {
        val st = svc.cluster.view().state
        val on = st.overlay == Overlay.SCENE && st.scene == Scenes.CONSTELLATION.id
        val y = if (on) syncFor(st.sceneT0) else null
        val f = synchronized(this) { if (on && feedKey.startsWith("${st.sceneT0}|")) feed else null }
        val h = hero
        return Json.obj(
            "stories" to book().stories.mapIndexed { i, s -> storyJson(s, i) },
            "hero_unit" to heroUnit(),
            "unit" to svc.store.unitId,
            "ready" to readyJson(null),
            "run" to if (!on) null else Json.obj(
                "t0_ms" to st.sceneT0,
                "story" to (y?.story ?: f?.story?.id),
                "problem" to (y?.problem ?: h?.problem),
                "paused" to y?.paused,
                "ended" to y?.ended,
                "song_ms" to y?.songMs,
                "pos_ms" to y?.songPos(svc.showMs()),
                "title" to y?.title,
                "sync_age_ms" to syncAgeMs(st.sceneT0).takeIf { it != Long.MAX_VALUE },
                "photos" to f?.photos?.size,
                "photos_status" to f?.status?.name?.lowercase(),
                "planned" to f?.built?.plan?.slots?.size,
                "live" to (y?.slots != null),
            ),
        )
    }

    /**
     * What this unit needs to tell a story (2.3). Only the hero's answer matters for the song (the
     * phone asks the hero through `/api/u/<hero>/api/journey/ready`); every wall needs Immich.
     */
    fun readyJson(link: SongLink?, raw: String? = null): Json.Obj {
        val asked = !raw.isNullOrBlank()
        val l = link ?: if (asked) null else book().stories.firstOrNull()?.song
        val silent = l?.quietMs != null
        val player = l?.takeIf { !silent }?.let { song.player(it) }
        val listener = song.listenerEnabled()
        val anyApp = song.installed(SongLink.YT_MUSIC) || SongController.YT_APPS.any { song.installed(it) } || song.installed(SongLink.SPOTIFY)
        val immich = svc.immich.client.configured
        val app = if (l != null) player != null else anyApp
        return Json.obj(
            // A silent story needs only Immich.
            "ok" to (immich && (silent || (listener && app && (!asked || link != null)))),
            "silent" to silent,
            "listener" to listener,
            "app" to app,
            "player" to player?.first,
            "yt_music" to song.installed(SongLink.YT_MUSIC),
            "spotify" to song.installed(SongLink.SPOTIFY),
            "immich" to immich,
            "loudness" to song.recordGranted(),
            "front" to song.overlayGranted(),
            "hero" to isHero(),
            // a link was typed but isn't a YouTube / YouTube Music / Spotify song
            "link_ok" to (!asked || link != null),
        )
    }

    private fun play(q: Map<String, String>, caller: String): Out {
        val b = book()
        val now = System.currentTimeMillis()
        val id = q["id"]
        val nb: StoryBook
        val sid: String
        if (id != null) {
            if (b.byId(id) == null) return err(404, "no story $id")
            nb = b.played(id, now); sid = id
        } else {
            // No link = no song (owner 2026-10-18): a silent clock of quiet=<seconds> (default 3 min).
            val raw = q["song"]?.trim().orEmpty()
            val link = if (raw.isEmpty()) {
                val sec = q["quiet"]?.toLongOrNull() ?: QUIET_DEFAULT_S
                SongLink.quiet(sec * 1000) ?: return err(400, "quiet=30..1200 (seconds)")
            } else SongLink.parse(raw) ?: return err(400, "song=<a YouTube, YouTube Music or Spotify link>, or no song")
            val s = Story(PhotoBook.ids(q["people"]), link, songMs = link.quietMs, lastPlayedMs = now)
            StoryBook.check(s)?.let { return err(400, it) }
            nb = b.remember(s); sid = s.id
        }
        saveBook(nb, "journey play by $caller")
        val d = Scenes.CONSTELLATION
        val params = ScenePrefs(svc).params(d).toMutableList()
        params[d.index("story")] = nb.stories.indexOfFirst { it.id == sid }.coerceAtLeast(0)
        svc.cluster.startScene(d, params, Story.seedOf(sid))
        AgentLog.add("journey: play $sid by $caller")
        return ok(Json.obj("ok" to true, "story" to sid, "hero_unit" to heroUnit()))
    }

    /** Pause / resume ([on] null = toggle) on the hero, relayed there from any wall. */
    private fun pause(on: Boolean?): Out {
        hero?.let { h ->
            val w = on ?: !h.paused
            h.want = w
            return ok(Json.obj("ok" to true, "paused" to w))
        }
        val hu = heroUnit()
        if (hu == svc.store.unitId) return err(409, "no story running")
        val addr = svc.store.member(hu)?.addr?.takeIf { it.isNotBlank() } ?: return err(503, "middle wall unknown")
        val r = Peers.request(addr, "POST", "/api/journey/pause" + (on?.let { "?on=" + (if (it) "1" else "0") } ?: ""), body = ByteArray(0))
        return if (r.code < 0) err(503, "middle wall not answering") else Out(r.code, r.body)
    }

    /** Opens the Android screen that grants [what] on this unit's wall (the owner uses the remote). */
    private fun fix(what: String): Out {
        val pkgUri = android.net.Uri.parse("package:" + svc.packageName)
        val i = when (what) {
            "listener" -> android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "front" -> android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            "loudness" -> android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
            else -> return err(400, "what=listener|front|loudness")
        }
        return try {
            svc.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            ok(Json.obj("ok" to true, "opened" to what))
        } catch (e: Exception) {
            err(501, "this firmware has no such screen: ${e.message}")
        }
    }
}
