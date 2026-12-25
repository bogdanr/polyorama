package io.github.bogdanr.polyorama.agent.launcher

import android.content.Intent
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.HomeActivity
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.core.adult.AdultLabels
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Need
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.util.Random

/**
 * One way to start anything the catalogue holds (phone-remote plan v2, S1.1): the wall's tiles,
 * the phone, the web UI and Home Assistant all come here. A start is a **quiet command**
 * ([Cluster.quietStart]): the walls crossfade to the new content, the menu never opens and the
 * target wall doesn't move.
 *
 * Apps are the exception: they are projector content, so [launchApp] opens one on this unit only
 * and the room content keeps running on the other walls ([Overlay.EXTERNAL] is written only by
 * the active wall, see [io.github.bogdanr.polyorama.core.remote.RemoteNode.setOverlay]).
 */
class CatalogRunner(private val svc: AgentService) {
    /** [started] is the catalogue id; [wall] the projector an item ran on elsewhere (Pong). */
    class Result(val ok: Boolean, val error: String? = null, val started: String? = null, val wall: Int? = null)

    companion object {
        /**
         * The app in front of this wall's launcher, or empty. The room rail reports it per wall so
         * the phone can say "Plex on projector 2" instead of only "not the launcher". Set at once
         * for an app opened here, and kept true by [io.github.bogdanr.polyorama.agent.apps.AppFronts]
         * for any app, whoever opened it (a tile, the phone); empty again when a screen of ours is in front.
         */
        /** [Result.started] when the Kinect calibrates first and the item starts after it. */
        const val CALIBRATE = "calibrate"

        @Volatile var lastApp: String = ""
        @Volatile var lastAppLabel: String = ""

        fun clearApp() { lastApp = ""; lastAppLabel = "" }
    }

    /**
     * A catalogue id ([Catalog.AMBIENT], [Catalog.PONG] or a scene id, which includes the music
     * visuals and Constellation). [settings] overrides the remembered settings by option key.
     *
     * [quiet] is the phone's way in: the room changes and the target wall stays put. Both ways
     * close a menu left open, which would hide what was just started.
     */
    fun start(id: String, settings: Map<String, String> = emptyMap(), who: String = "api", quiet: Boolean = true): Result =
        calibrateFirst(id, settings, who, quiet) ?: run(id, settings, who, quiet)

    /**
     * An item that can't run without the Kinect ([Need.REQUIRED]) on the wall with the camera, while its
     * calibration is missing, off or in doubt ([io.github.bogdanr.polyorama.agent.kinect.KinectFx.calibrationNeeded]):
     * the calibration runs first and the item starts after it (owner 2026-12-12). Not Pong: it measures
     * the floor from the mount height and uses no calibration; nor the basketball coach, who only watches the player. Null = start now.
     */
    private fun calibrateFirst(id: String, settings: Map<String, String>, who: String, quiet: Boolean): Result? {
        if (id == Catalog.PONG || id == Catalog.HOOPS || Catalog.face(id)?.kinect != Need.REQUIRED) return null
        if (!runCatching { svc.cluster.kinectSource() }.getOrDefault(false)) return null
        val fx = svc.kinectFx
        val why = fx.calibrationNeeded() ?: return null
        val err = fx.calibrateThen(id) { run(id, settings, "$who after calibrating", quiet) }
        if (err != null) return Result(false, "$id needs the Kinect calibrated ($why), and it can't start: $err")
        AgentLog.add("catalog: $id by $who waits for the Kinect calibration ($why)")
        return Result(true, started = CALIBRATE)
    }

    private fun run(id: String, settings: Map<String, String>, who: String, quiet: Boolean): Result {
        if (id != Catalog.INSTRUMENT) svc.instrumentIfBuilt?.closeRoom()
        return when (id) {
        Catalog.AMBIENT -> {
            if (quiet) svc.cluster.quietAmbient() else svc.cluster.setOverlay(Overlay.AMBIENT)
            svc.appFronts.stopped()
            AgentLog.add("catalog: ambient by $who")
            Result(true, started = id)
        }
        Catalog.PONG -> pong(who)
        Catalog.FIGHT -> fight(who)
        Catalog.MUSE -> {
            MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
            launch(Intent(svc, MuseActivity::class.java))
            AgentLog.add("catalog: muse by $who")
            Result(true, started = id)
        }
        Catalog.RELAX -> {
            MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
            launch(Intent(svc, RelaxActivity::class.java).also { i -> settings["profile"]?.let { i.putExtra(RelaxActivity.EXTRA_PROFILE, it) } })
            AgentLog.add("catalog: relax by $who")
            Result(true, started = id)
        }
        Catalog.MUSE_LAB -> {
            MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
            launch(Intent(svc, MuseLabActivity::class.java).also { i ->
                settings["profile"]?.let { i.putExtra(MuseLabActivity.EXTRA_PROFILE, it) }
                settings["part"]?.let { i.putExtra(MuseLabActivity.EXTRA_PART, it) }
            })
            AgentLog.add("catalog: muse lab by $who")
            Result(true, started = id)
        }
        Catalog.PAINT -> paint(who)
        Catalog.DUCK -> {
            if (!svc.duck.hasCamera()) Result(false, "no camera on this wall")
            else { openDuck(); AgentLog.add("catalog: duck by $who"); Result(true, started = id) }
        }
        Catalog.HOOPS -> {
            if (!svc.hoops.hasCamera()) Result(false, "no camera on this wall")
            else { openHoops(); AgentLog.add("catalog: hoops by $who"); Result(true, started = id) }
        }
        // Învățăm (plan learn-v1): on this wall, "Who is learning now?" first; [settings] child= picks one.
        Catalog.LEARN -> {
            openLearn(settings["child"])
            AgentLog.add("catalog: learn by $who")
            Result(true, started = id)
        }
        // Tastez (plan typing-v1): on this wall, "Cine tastează?" first; [settings] who= picks a child or a guest.
        Catalog.TYPING -> {
            openTyping(settings["who"])
            AgentLog.add("catalog: typing by $who")
            Result(true, started = id)
        }
        // Sport (plan sport-v1): on the wall with the camera, "Who trains?" first; [settings] who= picks one.
        Catalog.SPORT -> {
            if (!svc.sport.hasCamera()) Result(false, "no camera on this wall")
            else {
                openSport(settings["who"])
                AgentLog.add("catalog: sport by $who")
                Result(true, started = id)
            }
        }
        // Not a scene: it comes over whatever runs (plan entity-v1), on this wall only.
        Catalog.ENTITY -> {
            // which one comes may be chosen per summon (the phone's picker); else the room's setting
            val ok = svc.entity.start(by = who, avatar = settings["avatar"]?.let { io.github.bogdanr.polyorama.core.entity.EntityAvatar.of(it) })
            Result(ok, if (ok) null else "the entity is already here", started = id)
        }
        Catalog.INSTRUMENT -> {
            svc.cluster.quietAmbient()
            MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
            svc.instrument.open()
            Result(true, started = id)
        }
        else -> scene(id, settings, who, quiet)
        }
    }

    /** The next/previous item of the running carousel, started quietly. */
    fun step(d: Int, who: String = "api"): Result {
        val id = svc.cluster.quietStep(d) ?: return Result(false, "nothing is running")
        return start(id, emptyMap(), who)
    }

    /** The ambient field on every wall (the phone's "Stop"). */
    fun stop(who: String = "api") {
        svc.instrumentIfBuilt?.closeRoom()
        svc.cluster.quietAmbient()
        svc.appFronts.stopped() // an app on a wall is that wall's content: Stop ends it too
        AgentLog.add("catalog: stop by $who")
    }

    private fun scene(id: String, settings: Map<String, String>, who: String, quiet: Boolean): Result {
        val d = Scenes.byId(id) ?: return Result(false, "no such item: $id")
        // Adult plan v2, 1.4 / lock plan v3: 18+ content is refused while locked, every way in.
        val open = svc.adultOrNull?.unlocked == true
        if (d.r18 && !open) return Result(false, "adult locked")
        val prefs = ScenePrefs(svc)
        val params = prefs.params(d).toMutableList()
        for ((k, v) in settings) {
            if (d.dropped(k)) continue
            val i = d.index(k)
            if (i < 0) return Result(false, "$k: settings are ${d.settings.joinToString(",") { it.key }}")
            val opts = d.settings[i].options
            params[i] = opts.indexOf(v).takeIf { it >= 0 } ?: v.toIntOrNull()?.takeIf { it in opts.indices }
                ?: return Result(false, "$k=${opts.joinToString("|")}")
        }
        if (!open && Scenes.hiddenNow(d, params)) return Result(false, "adult locked")
        prefs.save(d, params)
        // An 18+ item is never the one that comes back at power-on.
        if (!d.r18 && Scenes.gallerySlot(d, params)?.let { AdultLabels.labelled(AdultLabels.gallery(it)) } != true) prefs.last = d.id
        val seed = Random().nextLong() and 0xFFFF_FFFFL
        val started = if (quiet) svc.cluster.quietStart(d, params, seed) else svc.cluster.startScene(d, params, seed)
        if (!started) return Result(false, "adult locked")
        AgentLog.add("catalog: $id by $who")
        return Result(true, started = id)
    }

    /** Pong opens on the wall that has the camera: here, or a peer's (plan kinect-pong-game v4). */
    private fun pong(who: String): Result {
        if (svc.pong.hasCamera()) {
            openPong()
            AgentLog.add("catalog: pong here by $who")
            return Result(true, started = Catalog.PONG)
        }
        val wall = svc.pong.openElsewhere()
        if (wall == null) return Result(false, "no camera in the room")
        AgentLog.add("catalog: pong on wall ${wall + 1} by $who")
        return Result(true, started = Catalog.PONG, wall = wall)
    }

    /** The game screen in front of the launcher, on this wall (also `POST /api/games/pong?action=open`). */
    fun openPong() {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        launch(Intent(svc, PongActivity::class.java))
    }

    /** Stick Fight opens on this wall only when it has the camera (plan kinect-stick-fight v4, 4.1). */
    private fun fight(who: String): Result {
        if (!svc.fight.hasCamera()) return Result(false, "no camera on this wall")
        openFight()
        AgentLog.add("catalog: fight by $who")
        return Result(true, started = Catalog.FIGHT)
    }

    /** The duck's pond in front of the launcher; [preview] = without a Kinect. */
    fun openDuck(preview: Boolean = false) {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        launch(Intent(svc, DuckActivity::class.java).putExtra(DuckActivity.EXTRA_PREVIEW, preview))
    }

    /** The basketball coach in front of the launcher; [preview] = without a Kinect. */
    fun openHoops(preview: Boolean = false) {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        launch(Intent(svc, HoopsActivity::class.java).putExtra(HoopsActivity.EXTRA_PREVIEW, preview))
    }

    /** The fight screen in front of the launcher (also `POST /api/games/fight?action=open`). */
    fun openFight() {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        launch(Intent(svc, FightActivity::class.java))
    }

    /** Light painting opens on this wall only when it has the camera (plan light-painting v1). */
    private fun paint(who: String): Result {
        if (!svc.paint.hasCamera()) return Result(false, "no camera on this wall")
        openPaint()
        AgentLog.add("catalog: paint by $who")
        return Result(true, started = Catalog.PAINT)
    }

    /** The painting screen in front of the launcher (also `POST /api/games/paint?action=open`). */
    fun openPaint() {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        if (PaintActivity.current == null) galleryElsewhere()
        launch(Intent(svc, PaintActivity::class.java))
    }

    /**
     * Învățăm in front of the launcher, for [child] if given (plan learn-v1; the menu's Learn card and the parent page),
     * straight into a round of [skill] (an adult test profile trying something new, learn-v2).
     */
    fun openLearn(child: String?, skill: String? = null) {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        val i = Intent(svc, io.github.bogdanr.polyorama.agent.learn.LearnActivity::class.java)
        if (child != null) i.putExtra(io.github.bogdanr.polyorama.agent.learn.LearnActivity.EXTRA_CHILD, child)
        if (skill != null) i.putExtra(io.github.bogdanr.polyorama.agent.learn.LearnActivity.EXTRA_SKILL, skill)
        launch(i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** Tastez in front of the launcher (plan typing-v1), for [who] (a child or a guest) if given, straight into [game] (a test profile). */
    fun openTyping(who: String?, game: String? = null) {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        val i = Intent(svc, io.github.bogdanr.polyorama.agent.learn.TypingActivity::class.java)
        if (who != null) i.putExtra(io.github.bogdanr.polyorama.agent.learn.TypingActivity.EXTRA_WHO, who)
        if (game != null) i.putExtra(io.github.bogdanr.polyorama.agent.learn.TypingActivity.EXTRA_GAME, game)
        launch(i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /** Sport in front of the launcher (plan sport-v1), for [who] (an adult or a child) if given. */
    fun openSport(who: String?) {
        MusicActivity.current?.let { if (!it.isFinishing) it.finish() }
        val i = Intent(svc, io.github.bogdanr.polyorama.agent.sport.SportActivity::class.java)
        if (who != null) i.putExtra(io.github.bogdanr.polyorama.agent.sport.SportActivity.EXTRA_WHO, who)
        launch(i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    /**
     * While someone paints, the other walls hang what was painted before (owner 2026-11-03): the
     * gallery with the light paintings' collection ([io.github.bogdanr.polyorama.agent.kinect.PaintGallery]),
     * started quietly and without touching the gallery's saved settings. Nothing when there is no
     * other wall or nothing was saved yet.
     */
    private fun galleryElsewhere() {
        try {
            val slot = svc.art.slotOf(io.github.bogdanr.polyorama.agent.kinect.PaintGallery.ID) ?: return
            if (svc.store.peerAddrs().isEmpty()) return
            val d = Scenes.GALLERY
            val i = d.index("collection")
            val opt = d.settings[i].options.indexOf(slot).takeIf { it >= 0 } ?: return
            val params = ScenePrefs(svc).params(d).toMutableList().also { it[i] = opt }
            if (svc.cluster.quietStart(d, params, Random().nextLong() and 0xFFFF_FFFFL)) AgentLog.add("paint: the other walls hang the light paintings ($slot)")
        } catch (e: Exception) {
            io.github.bogdanr.polyorama.agent.CrashLog.caught("paint gallery elsewhere", e)
        }
    }

    /**
     * Open [pkg] in front of this wall's launcher; the other walls keep the room content. [url]: on
     * that link (an app moved here from another projector, [io.github.bogdanr.polyorama.core.apps.AppMove]);
     * a link the app does not take just opens the app.
     */
    fun launchApp(pkg: String, who: String = "api", url: String? = null, atMs: Long = 0, lenMs: Long = 0): Result {
        val plain = Apps.launchIntent(svc.packageManager, pkg) ?: return Result(false, "not installed: $pkg")
        val linked = url?.takeIf { io.github.bogdanr.polyorama.core.apps.AppMove.accepts(pkg, it) }?.let { u ->
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u)).setPackage(pkg)
                .takeIf { svc.packageManager.queryIntentActivities(it, 0).isNotEmpty() }
        }
        if (!launch(linked ?: plain)) return Result(false, "cannot open $pkg")
        // [atMs] in, of a video [lenMs] long: the app starts it over, so we seek once it plays.
        if (linked != null && atMs > 0) svc.appFronts.resumeAt(pkg, atMs, lenMs)
        svc.appFronts.came = if (linked == null) null else io.github.bogdanr.polyorama.core.apps.AppMove.youtubeId(listOf(url))?.let {
            io.github.bogdanr.polyorama.agent.apps.AppFronts.Came(pkg, io.github.bogdanr.polyorama.core.apps.AppMove.Found(it, lenMs), atMs)
        }
        lastApp = pkg
        lastAppLabel = Apps.label(svc.packageManager, pkg) ?: pkg
        // Only the active wall writes the state; on the others this is a no-op (the room runs on).
        svc.cluster.setOverlay(Overlay.EXTERNAL)
        AgentLog.add("catalog: app $pkg by $who${if (linked != null) " on $url" else ""}")
        return Result(true, started = "app:$pkg")
    }

    /** Bring this wall's launcher back in front: the room content again. */
    fun closeApp(who: String = "api"): Result {
        val i = Intent(svc, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (!launch(i)) return Result(false, "cannot bring the launcher back")
        clearApp()
        AgentLog.add("catalog: close app by $who")
        return Result(true)
    }

    private fun launch(i: Intent): Boolean = try {
        io.github.bogdanr.polyorama.agent.Perf.add("launch", i.component?.shortClassName?.substringAfterLast('.') ?: i.`package` ?: "?")
        svc.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        AgentLog.add("catalog: ${e.javaClass.simpleName}: ${e.message}")
        false
    }
}
