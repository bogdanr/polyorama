package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.core.catalog.Catalog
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
 * Learn stays: its first screen says how to add a child.
 */
class HomeFacts(private val svc: AgentService) {
    /** fono was reached since the agent started, or its address is set. */
    @Volatile var entity = false
        private set

    fun start() {
        thread(name = "home-facts", isDaemon = true) {
            Thread.sleep(START_MS) // fono is looked for off the boot path
            while (true) {
                runCatching { look() }.onFailure { AgentLog.add("home facts: ${it.javaClass.simpleName}: ${it.message}") }
                Thread.sleep(if (entity) SLOW_MS else FAST_MS)
            }
        }
    }

    private fun bandHere() = runCatching { svc.bluetooth.headbands().isNotEmpty() || svc.muse.demo }.getOrDefault(false)

    private fun look() {
        photos()
        if (!entity && svc.entity.link() != null) { entity = true; AgentLog.add("home facts: fono is here, the entity is in the menu") }
        val now = System.currentTimeMillis()
        note(HomeHas.What.KINECT, svc.cluster.kinectSource(), now)
        note(HomeHas.What.HEADBAND, bandHere(), now)
    }

    private fun note(w: HomeHas.What, here: Boolean, nowMs: Long) {
        if (!here) return
        val k = HomeHas.key(w, svc.store.unitId)
        HomeHas.renew(svc.store.doc.get(k), nowMs)?.let { svc.store.put(k, it, "this home has a ${w.id}") }
    }

    /** The photo collections are offered only where a photo server is set. */
    fun photos() {
        Gallery.hasPhotos = !svc.store.effectiveCluster(io.github.bogdanr.polyorama.agent.photos.ImmichService.SETTING).isNullOrBlank()
    }

    /** Menu items this home can't use now. Every wall reads the same document, so every wall has the same menu. */
    fun hidden(): Set<String> {
        val now = System.currentTimeMillis()
        val owned = runCatching {
            HomeHas.owned(svc.store.doc.live(HomeHas.PREFIX).associate { it.key to it.value },
                svc.store.members().map { it.unitId }.toSet() + svc.store.unitId, now)
        }.getOrDefault(emptySet())
        val kinect = HomeHas.What.KINECT in owned || svc.cluster.kinectSource() || svc.cluster.pongElsewhere()
        val band = HomeHas.What.HEADBAND in owned || bandHere()
        return Catalog.off(kinect, band) + Catalog.outOfSeason(now) + listOfNotNull(
            Catalog.ENTITY.takeIf { !entity },
            Catalog.CONSTELLATION.takeIf { !Gallery.hasPhotos },
        )
    }

    private companion object {
        const val START_MS = 15_000L
        const val FAST_MS = 5_000L
        const val SLOW_MS = 60_000L
    }
}
