package io.github.bogdanr.polyorama.agent.vms

import android.content.Context
import android.os.SystemClock
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.scene.NetBack
import io.github.bogdanr.polyorama.core.mood.MiniJson
import io.github.bogdanr.polyorama.core.sampler.SamplerStore
import io.github.bogdanr.polyorama.core.vms.VmsSongs
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The ready songs and sampler kits of a new projector (owner 2026-12-24: an empty sampler on a gift): about 5 MB from the
 * bucket's `vms/` (tools/vms/publish.py), once. `files/vms/ready.txt` names what has been here, so a kit or a song
 * somebody threw away does not come back; what a home has already is left as it is.
 */
object VmsReady {
    private const val BASE = "https://polyorama.vpn.cafe/vms/"
    private const val AGAIN_MS = 24 * 3600_000L

    fun start(ctx: Context) {
        val c = ctx.applicationContext
        Thread({
            while (true) {
                val at = SystemClock.elapsedRealtime()
                val ok = try { bring(c); true } catch (e: InterruptedException) { return@Thread } catch (e: Exception) {
                    AgentLog.add("vms: ready songs not fetched: ${e.message ?: e.javaClass.simpleName}"); false
                }
                try { if (ok) Thread.sleep(AGAIN_MS) else NetBack.await(at) } catch (e: InterruptedException) { return@Thread }
            }
        }, "vms-ready").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    private fun bring(c: Context) {
        val mark = File(c.filesDir, "vms/ready.txt")
        val had = if (mark.isFile) mark.readLines().toMutableSet() else mutableSetOf()
        fun done(what: String) { if (had.add(what)) { mark.parentFile?.mkdirs(); mark.appendText(what + "\n") } }
        val o = MiniJson.obj(get(BASE + "catalog.json").toString(Charsets.UTF_8))
        val store = SamplerHost.open(c)
        var kits = 0
        for (k in list(o["kits"])) {
            val name = (k["name"] as? String)?.takeIf { SamplerStore.NAME.matches(it) && it != SamplerStore.HOME } ?: continue
            val text = k["text"] as? String ?: continue
            if ("kit $name" in had) continue
            if (name !in store.kits()) {
                for (id in store.takesOf(text)) if (store.file(id) == null)
                    require(store.take(id, get("${BASE}takes/$id.wav"))) { "$name: $id damaged in transit" }
                store.kit(name, text); store.lock(name, true); kits++
            }
            done("kit $name")
        }
        val songs = VmsSongsHost.open(c)
        // (asked before anything is taken: a song that makes room gets a new date)
        val untouched = songs?.find(songs.playing)?.let { it.modified == 0L && !it.locked } == true
        var n = 0
        for (s in list(o["songs"])) {
            val id = (s["id"] as? Number)?.toInt() ?: continue
            if ("song $id" in had) continue
            if (songs == null) break
            if (!songs.knows(id)) {
                val song = VmsSongs.Song(id, (s["place"] as Number).toInt(), s["name"] as String, (s["colour"] as Number).toInt(), true, (s["modified"] as Number).toLong(), 0)
                if (songs.take(song, s["text"] as String)) n++
            }
            done("song $id")
        }
        // opened before they were here: the empty song it began with (dated older than any) gives way to the first ready one
        val ready = list(o["songs"]).firstNotNullOfOrNull { (it["id"] as? Number)?.toInt()?.let { id -> songs?.find(id) } }
        if ("opened" !in had && songs != null && ready != null) {
            if (untouched) { if (VmsHost.active) VmsHost.vms.songLoad(ready.place) else songs.played(ready.id) }
            done("opened")
        }
        if (kits == 0 && n == 0) return
        AgentLog.add("vms: $kits ready kits and $n ready songs are here")
        val e = VmsHost.vms.sampler
        e.relist()
        // nothing of their own on the pads yet: the first ready kit, instead of sixteen empty ones
        val first = list(o["kits"]).firstOrNull()?.get("name") as? String
        if (first != null && first in store.kits() && e.kit == SamplerStore.HOME && e.pads.none { it.take != null }) e.openKit(first)
    }

    private fun list(v: Any?): List<Map<*, *>> = (v as? List<*>)?.filterIsInstance<Map<*, *>>() ?: emptyList()

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 60_000; c.useCaches = false
        c.setRequestProperty("User-Agent", "Polyorama")
        try {
            require(c.responseCode == 200) { "${url.substringAfterLast('/')}: HTTP ${c.responseCode}" }
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }
}
