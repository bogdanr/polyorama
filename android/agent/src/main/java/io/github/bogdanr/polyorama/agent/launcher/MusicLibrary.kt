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
        fun load(ctx: Context): MusicLibrary {
            val dir = MusicActivity.presetDir(ctx).apply { mkdirs() }
            val files = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".milk", ignoreCase = true) }
                .map { it.relativeTo(dir).path }.toList()
            val cat = File(dir, "catalog.tsv").takeIf { it.isFile }?.let { runCatching { MusicSync.parseCatalog(it.readText()) }.getOrNull() }
            return MusicLibrary(dir, MusicSync.visuals(files, cat.orEmpty()))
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
         */
        fun play(svc: AgentService, lib: MusicLibrary, file: String, group: String, change: String? = null): String? {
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
            svc.cluster.startScene(Scenes.MUSIC, p, seed)
            return null
        }
    }
}
