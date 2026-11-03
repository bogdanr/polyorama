package io.github.bogdanr.polyorama.agent.launcher

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.scene.ScenePrefs
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState
import io.github.bogdanr.polyorama.core.scene.MusicSync
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.io.File

/**
 * The unit's music visuals (plan kinect-instruments-v5 M1.3): the `.milk` files under
 * [MusicActivity.presetDir], their mood and title from `catalog.tsv` ([MusicSync.parseCatalog]) and
 * a thumbnail each in `thumbs/<file without .milk>.jpg` (made on the host). Favourites are the
 * cluster setting `music_favs`, so every wall and the web UI share them.
 *
 * Read again on every [load] (a few hundred names: cheap), so presets copied while the agent runs
 * show up the next time the picker or the web page opens.
 */
class MusicLibrary private constructor(val dir: File, val visuals: List<MusicSync.Visual>) {
    private val byFile = visuals.associateBy { it.file }

    fun visual(file: String): MusicSync.Visual? = byFile[file]

    fun thumb(file: String): File? = File(dir, "thumbs/" + file.substringBeforeLast('.') + ".jpg").takeIf { file in byFile && it.isFile }

    /** The files of [group] in the shared order. */
    fun groupFiles(group: String, favs: Set<String>): List<String> = MusicSync.groupFiles(visuals, group, favs)

    /** The visual the shared [state] shows at [nowMs], or null if music isn't running. */
    fun current(state: UiState, favs: Set<String>, nowMs: Long): String? {
        if (state.overlay != Overlay.SCENE || Scenes.byId(state.scene) != Scenes.MUSIC) return null
        val p = Scenes.MUSIC.normalize(state.params)
        val list = groupFiles(Scenes.MUSIC.option(p, "group"), favs)
        val i = MusicSync.index(state.seed, state.sceneT0, nowMs, MusicSync.periodMs(p), list.size)
        return list.getOrNull(i)
    }

    companion object {
        /** The starter set's version (assets/musicviz/VERSION): a new one is copied in once more. */
        private const val STARTER_MARK = ".starter"

        /**
         * The starter set shipped in the APK (`assets/musicviz`: presets, `catalog.tsv`, `thumbs/`),
         * so a new projector has music visuals: copied into [dir] once per starter version. Files
         * already there are kept (someone's own pack, or an edit), and the starter's catalogue lines
         * are added only for visuals the unit's catalogue doesn't list yet.
         */
        fun installStarter(ctx: Context, dir: File) {
            val am = ctx.assets
            val version = runCatching { am.open("musicviz/VERSION").bufferedReader().use { it.readText().trim() } }.getOrNull() ?: return
            val mark = File(dir, STARTER_MARK)
            if (mark.isFile && mark.readText().trim() == version) return
            fun copy(asset: String, rel: String) {
                val kids = am.list(asset).orEmpty()
                if (kids.isNotEmpty()) { kids.forEach { copy("$asset/$it", if (rel.isEmpty()) it else "$rel/$it") }; return }
                if (rel == "VERSION" || rel == "catalog.tsv" || rel.endsWith(".md")) return
                val out = File(dir, rel)
                if (out.isFile) return
                out.parentFile?.mkdirs()
                am.open(asset).use { i -> out.outputStream().use { i.copyTo(it) } }
            }
            runCatching {
                copy("musicviz", "")
                val starter = am.open("musicviz/catalog.tsv").bufferedReader().use { it.readText() }
                val cat = File(dir, "catalog.tsv")
                val have = cat.takeIf { it.isFile }?.readText().orEmpty()
                val known = MusicSync.parseCatalog(have).keys
                val add = starter.lines().filter { l -> l.isNotBlank() && !l.startsWith("#") && l.split('\t')[0].trim() !in known }
                if (add.isNotEmpty()) cat.writeText(have.trimEnd('\n').let { if (it.isEmpty()) "" else it + "\n" } + add.joinToString("\n") + "\n")
                mark.writeText(version)
            }.onFailure { io.github.bogdanr.polyorama.agent.AgentLog.add("music: starter set not installed: ${it.message}") }
        }

        /** Every file of the preset folder (presets, catalogue, thumbnails), relative paths. */
        fun files(dir: File): List<Pair<String, File>> = dir.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }
            .map { it.relativeTo(dir).path to it }.sortedBy { it.first }.toList()

        /** A file of the preset folder by its relative path, or null when the path isn't one we serve or take. */
        fun fileAt(dir: File, path: String?): File? {
            val rel = path?.trim()?.trimStart('/') ?: return null
            if (rel.isEmpty() || rel.length > 240 || rel.split('/').any { it.isEmpty() || it == ".." || it.startsWith(".") }) return null
            if (!(rel.endsWith(".milk", true) || rel == "catalog.tsv" || (rel.startsWith("thumbs/") && rel.endsWith(".jpg", true)))) return null
            val f = File(dir, rel)
            return f.takeIf { it.canonicalPath.startsWith(dir.canonicalPath + File.separator) }
        }

        /**
         * The library, scanned once and kept (snappy plan v1: the scan walks every visual and took
         * up to 1.4 s on the main thread each time Music opened). Writers call [invalidate].
         */
        @Volatile private var cached: MusicLibrary? = null

        fun invalidate() { cached = null }

        fun load(ctx: Context): MusicLibrary = cached ?: scan(ctx).also { cached = it }

        /** Scans in the background (the agent's boot), so the first Music open finds it ready. */
        fun warm(ctx: Context) {
            val app = ctx.applicationContext
            kotlin.concurrent.thread(name = "music-scan", isDaemon = true) { runCatching { load(app) } }
        }

        private fun scan(ctx: Context): MusicLibrary {
            val dir = MusicActivity.presetDir(ctx).apply { mkdirs() }
            installStarter(ctx, dir)
            val files = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".milk", ignoreCase = true) }
                .map { it.relativeTo(dir).path }.toList()
            val cat = File(dir, "catalog.tsv").takeIf { it.isFile }?.let { runCatching { MusicSync.parseCatalog(it.readText()) }.getOrNull() }
            return MusicLibrary(dir, MusicSync.visuals(files, cat.orEmpty()))
        }

        /**
         * Puts [file] in [mood] in this unit's catalogue and, with [everywhere], in every other wall's
         * (signed peer calls: the walls must agree, [MusicSync] shows the same visual by index).
         * The error, or null; [Moved.walls]: peer address -> HTTP code (-1: unreachable).
         */
        class Moved(val error: String?, val walls: Map<String, Int> = emptyMap())
        fun setMood(svc: AgentService, file: String, mood: String, everywhere: Boolean): Moved {
            val lib = load(svc)
            if (lib.visual(file) == null) return Moved("file: one of this unit's visuals")
            val cat = File(lib.dir, "catalog.tsv")
            val text = try { MusicSync.withMood(cat.takeIf { it.isFile }?.readText(), file, mood) }
                catch (e: IllegalArgumentException) { return Moved(e.message ?: "mood") }
            cat.writeText(text)
            invalidate()
            if (!everywhere) return Moved(null)
            val q = "/api/music/mood?file=" + java.net.URLEncoder.encode(file, "UTF-8") + "&mood=" + mood
            val out = java.util.concurrent.ConcurrentHashMap<String, Int>()
            svc.store.peerAddrs().map { a ->
                Thread { out[a] = Peers.request(a, "POST", q, 10_000, ByteArray(0), "application/x-www-form-urlencoded").code }.apply { isDaemon = true; start() }
            }.forEach { it.join(12_000) }
            return Moved(null, out)
        }

        fun favs(svc: AgentService): Set<String> = MusicSync.parseFavs(svc.settings.effective("music_favs"))

        /** Adds or removes [file] from the cluster's favourites; null or the error. */
        fun setFav(svc: AgentService, file: String, on: Boolean, who: String): String? {
            val f = favs(svc).toMutableSet()
            if (on) f += file else f -= file
            return svc.settings.set(mapOf("music_favs" to MusicSync.favsValue(f)), who).error
        }

        /**
         * Shows [file] on every wall, with [group] taking turns after it: (re)starts the shared scene
         * with the seed that puts [file] first ([MusicSync.seedFor]). `change` stays as it is (or the
         * remembered value if music isn't running). Null or the error.
         *
         * [quiet] (the phone and the web UI, phone-remote plan v2 S1.12): the walls crossfade and the
         * menu stays as it is. The wall's own music screen passes `false`, so its pick still closes
         * the menu behind it.
         */
        fun play(svc: AgentService, lib: MusicLibrary, file: String, group: String, change: String? = null,
                 quiet: Boolean = true): String? {
            if (lib.visual(file) == null) return "no such visual: $file"
            val g = group.takeIf { it in MusicSync.GROUPS } ?: return "group=${MusicSync.GROUPS.joinToString("|")}"
            val favs = favs(svc)
            // The chosen visual must be in the group's list: else it plays from "all".
            val list0 = lib.groupFiles(g, favs)
            val (grp, list) = if (file in list0) g to list0 else MusicSync.ALL to lib.groupFiles(MusicSync.ALL, favs)
            val seed = MusicSync.seedFor(list, file) ?: return "not in the list: $file"
            val st = svc.cluster.view().state
            val running = st.overlay == Overlay.SCENE && Scenes.byId(st.scene) == Scenes.MUSIC
            val p = (if (running) Scenes.MUSIC.normalize(st.params) else ScenePrefs(svc).params(Scenes.MUSIC)).toMutableList()
            p[Scenes.MUSIC.index("group")] = Scenes.MUSIC.settings[Scenes.MUSIC.index("group")].options.indexOf(grp)
            if (change != null) {
                val ci = Scenes.MUSIC.index("change")
                val o = Scenes.MUSIC.settings[ci].options.indexOf(change)
                if (o < 0) return "change=${Scenes.MUSIC.settings[ci].options.joinToString("|")}"
                p[ci] = o
            }
            ScenePrefs(svc).save(Scenes.MUSIC, p)
            if (quiet) svc.cluster.quietStart(Scenes.MUSIC, p, seed) else svc.cluster.startScene(Scenes.MUSIC, p, seed)
            return null
        }

        /**
         * The visual [dir] steps from the one showing now (the phone's Music tab: previous/next).
         * Restarts the shared scene on the seed that lands on the neighbour ([MusicSync.step]), so
         * every wall switches together and the carousel keeps turning from there. Null or the error.
         */
        fun step(svc: AgentService, lib: MusicLibrary, dir: Int): String? {
            val st = svc.cluster.view().state
            val running = st.overlay == Overlay.SCENE && Scenes.byId(st.scene) == Scenes.MUSIC
            val favs = favs(svc)
            val p = (if (running) Scenes.MUSIC.normalize(st.params) else ScenePrefs(svc).params(Scenes.MUSIC)).toMutableList()
            val list = lib.groupFiles(Scenes.MUSIC.option(p, "group"), favs)
            if (list.isEmpty()) return "no visuals on this unit"
            val seed = if (running) MusicSync.step(st.seed, st.sceneT0, svc.showMs(), MusicSync.periodMs(p), dir)
                else (if (dir >= 0) 0L else list.size - 1L)
            ScenePrefs(svc).save(Scenes.MUSIC, p)
            svc.cluster.quietStart(Scenes.MUSIC, p, seed)
            return null
        }
    }
}
