package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.agent.launcher.L10n
import io.github.bogdanr.polyorama.agent.launcher.Tiles
import io.github.bogdanr.polyorama.agent.launcher.WallNote
import io.github.bogdanr.polyorama.core.catalog.Catalog
import io.github.bogdanr.polyorama.core.catalog.Discover
import io.github.bogdanr.polyorama.core.catalog.HomeHas
import io.github.bogdanr.polyorama.core.photos.Gallery
import kotlin.concurrent.thread

/**
 * What this home can use, for its menu (owner 2026-12-24: "hide them in every home"). Out of the menu:
 *  - camera and headband items where no projector of the home ever had one ([HomeHas]); owned but not here, they
 *    stay, dimmed with the reason;
 *  - the entity until fono answers here ("disable The Entity for them until we figure out a good workflow");
 *    once it has, it stays for as long as this agent runs, so a short outage of fono changes nothing;
 *  - Constellation without the photo server its stories are made from;
 *  - what is out of season.
 * Learn stays: its first screen says how to add a child. What is left out is told in "More to discover" ([discover]), and
 * the first Kinect or headband of a home says on its wall what it brought ([tell]).
 */
class HomeFacts(private val svc: AgentService) {
    /** fono was reached since the agent started, or its address is set. */
    @Volatile var entity = false
        private set

    fun start() {
        thread(name = "home-facts", isDaemon = true) {
            Thread.sleep(START_MS) // fono is looked for off the boot path
            while (true) {
                runCatching { svc.keyShare.look() }.onFailure { AgentLog.add("key share: ${it.javaClass.simpleName}: ${it.message}") }
                runCatching { look() }.onFailure { AgentLog.add("home facts: ${it.javaClass.simpleName}: ${it.message}") }
                Thread.sleep(EVERY_MS)
            }
        }
    }

    private fun bandHere() = runCatching { svc.bluetooth.headbands().isNotEmpty() || svc.muse.demo }.getOrDefault(false)

    private fun look() {
        photos()
        if (!entity && svc.entity.link()?.listens == true) { entity = true; AgentLog.add("home facts: there is a voice to talk to (${svc.entity.link()?.where}), the entity is in the menu") }
        val now = System.currentTimeMillis()
        note(HomeHas.What.KINECT, svc.cluster.kinectSource(), now)
        note(HomeHas.What.HEADBAND, bandHere(), now)
        tell()
    }

    private fun note(w: HomeHas.What, here: Boolean, nowMs: Long) {
        if (!here) return
        val k = HomeHas.key(w, svc.store.unitId)
        HomeHas.renew(svc.store.doc.get(k), nowMs)?.let {
            if (w !in owned(nowMs)) news += w // before it is written: the home's first one, or the first in a long time
            svc.store.put(k, it, "this home has a ${w.id}")
        }
    }

    /** Accessories the home didn't have before, still to be told on this wall (this class's thread only). */
    private val news = LinkedHashSet<HomeHas.What>()

    /** Development builds: the message for [what] (a [HomeHas.What.id]) as if it had just been found here. */
    fun preview(what: String) { HomeHas.What.values().firstOrNull { it.id == what }?.let { say(it) } }

    /** Says what a new Kinect or headband added to the menu, once the lamp is on. */
    private fun tell() {
        val w = news.firstOrNull() ?: return
        if (!svc.lamp.lit) return
        news.remove(w)
        say(w)
    }

    private fun say(w: HomeHas.What) {
        val ctx = L10n.wrap(svc)
        val kinect = w == HomeHas.What.KINECT
        val items = Discover.groups(Catalog.off(!kinect, kinect), System.currentTimeMillis()).flatMap { it.items }
        WallNote.show(svc, ctx.getString(if (kinect) R.string.note_kinect_here else R.string.note_headband_here),
            ctx.getString(R.string.note_new_in_menu, items.joinToString(", ") { Tiles.name(ctx, it) }), Design.wall(svc.cluster.prefs.wall))
    }

    /** What the menu leaves out, by what would bring it. */
    fun discover(): List<Discover.Group> = Discover.groups(hidden(), System.currentTimeMillis())

    private fun owned(nowMs: Long): Set<HomeHas.What> = runCatching {
        HomeHas.owned(svc.store.doc.live(HomeHas.PREFIX).associate { it.key to it.value },
            svc.store.members().map { it.unitId }.toSet() + svc.store.unitId, nowMs)
    }.getOrDefault(emptySet())

    /** The photo collections are offered only where a photo server is set. */
    fun photos() {
        Gallery.hasPhotos = !svc.store.effectiveCluster(io.github.bogdanr.polyorama.agent.photos.ImmichService.SETTING).isNullOrBlank()
    }

    /** Menu items this home can't use now. Every wall reads the same document, so every wall has the same menu. */
    fun hidden(): Set<String> {
        val now = System.currentTimeMillis()
        val owned = owned(now)
        val kinect = HomeHas.What.KINECT in owned || svc.cluster.kinectSource() || svc.cluster.pongElsewhere()
        val band = HomeHas.What.HEADBAND in owned || bandHere()
        return Catalog.off(kinect, band) + Catalog.outOfSeason(now) + listOfNotNull(
            Catalog.ENTITY.takeIf { !entity },
            Catalog.CONSTELLATION.takeIf { !Gallery.hasPhotos },
        )
    }

    private companion object {
        const val START_MS = 15_000L
        const val EVERY_MS = 5_000L
    }
}
