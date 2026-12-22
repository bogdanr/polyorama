package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.core.archeology.Artefacts
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.scene.Cemetery
import io.github.bogdanr.polyorama.core.scene.SceneDef
import io.github.bogdanr.polyorama.core.scene.Scenes

/** Localized texts of the scene catalogue (core holds only keys); an installed mood brings its own. */
object SceneText {
    /** The wall's language (`ro`, `en`…), for the texts a mood pack carries. */
    fun lang(ctx: Context): String = ctx.resources.configuration.locales[0]?.language ?: "en"

    private fun mood(id: String) = io.github.bogdanr.polyorama.core.mood.MoodRegistry.get(id)?.manifest

    fun title(ctx: Context, d: SceneDef): String = mood(d.id)?.title(lang(ctx)) ?: when (d.id) {
        "travellers" -> ctx.getString(R.string.scene_travellers)
        "vms" -> ctx.getString(R.string.scene_vms)
        "sampler" -> ctx.getString(R.string.scene_sampler)
        "stereo" -> ctx.getString(R.string.scene_stereo)
        "solids" -> ctx.getString(R.string.scene_solids)
        "chroma" -> ctx.getString(R.string.scene_chroma)
        "prism" -> ctx.getString(R.string.scene_prism)
        "timemachine" -> ctx.getString(R.string.scene_timemachine)
        "ghosts" -> ctx.getString(R.string.scene_ghosts)
        "cemetery" -> ctx.getString(R.string.scene_cemetery)
        "sun" -> ctx.getString(R.string.scene_sun)
        "moon" -> ctx.getString(R.string.scene_moon)
        "gallery" -> ctx.getString(R.string.scene_gallery)
        "constellation" -> ctx.getString(R.string.scene_constellation)
        "embers" -> ctx.getString(R.string.scene_embers)
        "skin" -> ctx.getString(R.string.scene_skin)
        "crescendo" -> ctx.getString(R.string.scene_crescendo)
        "jungle" -> ctx.getString(R.string.scene_jungle)
        "varmints" -> ctx.getString(R.string.scene_varmints)
        "archeology" -> ctx.getString(R.string.scene_archeology)
        "snowglobe" -> ctx.getString(R.string.scene_snowglobe)
        "windows" -> ctx.getString(R.string.scene_windows)
        else -> d.id
    }

    fun setting(ctx: Context, d: SceneDef, key: String): String =
        mood(d.id)?.settings?.firstOrNull { it.key == key }?.title(lang(ctx)) ?: when ("${d.id}.$key") {
        "travellers.count" -> ctx.getString(R.string.set_travellers_count)
        "travellers.speed" -> ctx.getString(R.string.set_travellers_speed)
        "travellers.trail" -> ctx.getString(R.string.set_travellers_trail)
        "travellers.colour" -> ctx.getString(R.string.set_travellers_colour)
        "travellers.meet" -> ctx.getString(R.string.set_travellers_meet)
        "travellers.racers" -> ctx.getString(R.string.set_travellers_racers)
        "ghosts.style" -> ctx.getString(R.string.set_ghosts_style)
        "ghosts.count" -> ctx.getString(R.string.set_ghosts_count)
        "ghosts.boldness" -> ctx.getString(R.string.set_ghosts_boldness)
        "ghosts.passes" -> ctx.getString(R.string.set_ghosts_passes)
        "ghosts.brightness" -> ctx.getString(R.string.set_ghosts_brightness)
        "cemetery.graves" -> ctx.getString(R.string.set_cemetery_graves)
        "cemetery.fog" -> ctx.getString(R.string.set_cemetery_fog)
        "cemetery.haunting" -> ctx.getString(R.string.set_cemetery_haunting)
        "cemetery.lantern" -> ctx.getString(R.string.set_cemetery_lantern)
        "cemetery.look" -> ctx.getString(R.string.set_cemetery_look)
        "sun.style" -> ctx.getString(R.string.set_sun_style)
        "sun.size" -> ctx.getString(R.string.set_sun_size)
        "sun.activity" -> ctx.getString(R.string.set_sun_activity)
        "sun.rotation" -> ctx.getString(R.string.set_sun_rotation)
        "sun.eruptions" -> ctx.getString(R.string.set_sun_eruptions)
        "moon.phase" -> ctx.getString(R.string.set_moon_phase)
        "moon.size" -> ctx.getString(R.string.set_moon_size)
        "moon.planets" -> ctx.getString(R.string.set_moon_planets)
        "moon.stars" -> ctx.getString(R.string.set_moon_stars)
        "moon.motion" -> ctx.getString(R.string.set_moon_motion)
        "cemetery.wind" -> ctx.getString(R.string.set_cemetery_wind)
        "cemetery.sound", "ghosts.sound" -> ctx.getString(R.string.set_cemetery_sound)
        "gallery.collection" -> ctx.getString(R.string.set_gallery_collection)
        "gallery.frame" -> ctx.getString(R.string.set_gallery_frame)
        "gallery.pace" -> ctx.getString(R.string.set_gallery_pace)
        "gallery.lang" -> ctx.getString(R.string.set_gallery_lang)
        "gallery.frames" -> ctx.getString(R.string.set_gallery_frames)
        "gallery.brightness" -> ctx.getString(R.string.set_ghosts_brightness)
        "gallery.size" -> ctx.getString(R.string.set_gallery_size)
        "music.change" -> ctx.getString(R.string.set_music_change)
        "music.group" -> ctx.getString(R.string.set_music_group)
        "constellation.story" -> ctx.getString(R.string.set_constellation_story)
        "constellation.sides" -> ctx.getString(R.string.set_constellation_sides)
        "constellation.brightness" -> ctx.getString(R.string.set_ghosts_brightness)
        "snowglobe.occasion" -> ctx.getString(R.string.set_snowglobe_occasion)
        "snowglobe.snow" -> ctx.getString(R.string.set_snowglobe_snow)
        "snowglobe.moments" -> ctx.getString(R.string.set_snowglobe_moments)
        "snowglobe.sound" -> ctx.getString(R.string.set_cemetery_sound)
        "windows.sound" -> ctx.getString(R.string.set_cemetery_sound)
        "jungle.mix" -> ctx.getString(R.string.set_jungle_mix)
        "jungle.density" -> ctx.getString(R.string.set_jungle_density)
        "jungle.wind" -> ctx.getString(R.string.set_cemetery_wind)
        "jungle.light" -> ctx.getString(R.string.set_jungle_light)
        "jungle.glow" -> ctx.getString(R.string.set_jungle_glow)
        "varmints.density" -> ctx.getString(R.string.set_varmints_density)
        "varmints.creep" -> ctx.getString(R.string.set_varmints_creep)
        "varmints.spiders" -> ctx.getString(R.string.set_varmints_spiders)
        "varmints.size" -> ctx.getString(R.string.set_varmints_size)
        "varmints.brightness" -> ctx.getString(R.string.set_ghosts_brightness)
        "solids.shape" -> ctx.getString(R.string.set_solids_shape)
        "solids.depth" -> ctx.getString(R.string.set_solids_depth)
        "prism.shape" -> ctx.getString(R.string.set_solids_shape)
        "timemachine.destination" -> ctx.getString(R.string.set_timemachine_destination)
        "timemachine.journey" -> ctx.getString(R.string.set_timemachine_journey)
        "timemachine.mechanism" -> ctx.getString(R.string.set_timemachine_mechanism)
        "timemachine.subwoofer" -> ctx.getString(R.string.set_timemachine_subwoofer)
        "timemachine.lang" -> ctx.getString(R.string.set_gallery_lang)
        "timemachine.brightness" -> ctx.getString(R.string.set_ghosts_brightness)
        "chroma.page" -> ctx.getString(R.string.set_stereo_page)
        "chroma.left" -> ctx.getString(R.string.set_chroma_left)
        "chroma.red_light" -> ctx.getString(R.string.set_chroma_red_light)
        "chroma.green_light" -> ctx.getString(R.string.set_chroma_green_light)
        "chroma.blue_light" -> ctx.getString(R.string.set_chroma_blue_light)
        "chroma.right" -> ctx.getString(R.string.set_chroma_right)
        "chroma.green" -> ctx.getString(R.string.set_chroma_green)
        "stereo.page" -> ctx.getString(R.string.set_stereo_page)
        "stereo.eyes" -> ctx.getString(R.string.set_stereo_eyes)
        "stereo.colour" -> ctx.getString(R.string.set_stereo_colour)
        "stereo.red" -> ctx.getString(R.string.set_stereo_red)
        "stereo.other" -> ctx.getString(R.string.set_stereo_other)
        "stereo.line" -> ctx.getString(R.string.set_stereo_line)
        "stereo.reach" -> ctx.getString(R.string.set_stereo_reach)
        "archeology.collection" -> ctx.getString(R.string.set_gallery_collection)
        "archeology.item" -> ctx.getString(R.string.set_archeology_item)
        "archeology.size" -> ctx.getString(R.string.set_gallery_size)
        "archeology.light" -> ctx.getString(R.string.set_jungle_light)
        "archeology.turn" -> ctx.getString(R.string.set_archeology_turn)
        else -> if (d.adult) adultSetting(ctx, key) else key
    }

    /** The adult scenes share their setting names (adult plan v2). */
    private fun adultSetting(ctx: Context, key: String): String = when (key) {
        "palette" -> ctx.getString(R.string.set_adult_palette)
        "intensity" -> ctx.getString(R.string.set_adult_intensity)
        "brightness" -> ctx.getString(R.string.set_ghosts_brightness)
        "thread" -> ctx.getString(R.string.set_adult_thread)
        "marks" -> ctx.getString(R.string.set_adult_marks)
        "crescendo" -> ctx.getString(R.string.scene_crescendo)
        "sound" -> ctx.getString(R.string.set_cemetery_sound)
        "lace" -> ctx.getString(R.string.set_adult_lace)
        "sheen" -> ctx.getString(R.string.set_adult_sheen)
        "arc" -> ctx.getString(R.string.set_adult_arc)
        else -> key
    }

    private fun adultOption(ctx: Context, o: String): String? = when (o) {
        "ember" -> ctx.getString(R.string.opt_adult_ember)
        "rose" -> ctx.getString(R.string.opt_adult_rose)
        "violet" -> ctx.getString(R.string.opt_adult_violet)
        "gold" -> ctx.getString(R.string.opt_frame_gold)
        "candle" -> ctx.getString(R.string.opt_adult_candle)
        "gentle" -> ctx.getString(R.string.opt_adult_gentle)
        "hot" -> ctx.getString(R.string.opt_adult_hot)
        "wild" -> ctx.getString(R.string.opt_adult_wild)
        "short" -> ctx.getString(R.string.opt_adult_short)
        "night" -> ctx.getString(R.string.opt_adult_night)
        "lace" -> ctx.getString(R.string.set_adult_lace)
        "net" -> ctx.getString(R.string.opt_adult_net)
        "soft" -> ctx.getString(R.string.opt_adult_soft)
        "wet" -> ctx.getString(R.string.opt_adult_wet)
        "room" -> ctx.getString(R.string.opt_adult_room)
        "20", "40", "60" -> ctx.getString(R.string.opt_adult_minutes, o.toInt())
        "music" -> ctx.getString(R.string.item_music)
        else -> null
    }

    /** An option's label; [d] picks a scene's own wording where the shared one doesn't fit. */
    fun option(ctx: Context, d: SceneDef, o: String): String = mood(d.id)?.let { m ->
        m.settings.firstNotNullOfOrNull { s -> s.options.indexOf(o).takeIf { it >= 0 }?.let { s.optionTitle(lang(ctx), it) } }
    } ?: when ("${d.id}.$o") {
        "chroma.pairs" -> ctx.getString(R.string.opt_chroma_pairs)
        "chroma.bright" -> ctx.getString(R.string.opt_chroma_bright)
        "chroma.edges" -> ctx.getString(R.string.opt_chroma_edges)
        "chroma.mix" -> ctx.getString(R.string.opt_chroma_mix)
        "chroma.light" -> ctx.getString(R.string.opt_chroma_light)
        "chroma.left" -> ctx.getString(R.string.opt_red_left)
        "chroma.right" -> ctx.getString(R.string.opt_red_right)
        "chroma.green" -> ctx.getString(R.string.opt_green)
        "timemachine.dinosaurs" -> ctx.getString(R.string.opt_tm_dinosaurs)
        "timemachine.ice" -> ctx.getString(R.string.opt_tm_ice)
        "timemachine.stone" -> ctx.getString(R.string.opt_tm_stone)
        "timemachine.egypt" -> ctx.getString(R.string.opt_tm_egypt)
        "timemachine.castle" -> ctx.getString(R.string.opt_tm_castle)
        "timemachine.interwar" -> ctx.getString(R.string.opt_tm_interwar)
        "timemachine.home" -> ctx.getString(R.string.opt_tm_home)
        "timemachine.future" -> ctx.getString(R.string.opt_tm_future)
        "timemachine.lab" -> ctx.getString(R.string.opt_tm_lab)
        "timemachine.clock" -> ctx.getString(R.string.opt_tm_clock)
        "timemachine.power" -> ctx.getString(R.string.opt_tm_power)
        "timemachine.atomic" -> ctx.getString(R.string.opt_tm_atomic)
        "timemachine.dating" -> ctx.getString(R.string.opt_tm_dating)
        "timemachine.gyro" -> ctx.getString(R.string.opt_tm_gyro)
        "timemachine.short" -> ctx.getString(R.string.opt_tm_short)
        "timemachine.long" -> ctx.getString(R.string.opt_tm_long)
        "timemachine.detect" -> ctx.getString(R.string.opt_tm_detect)
        "timemachine.with" -> ctx.getString(R.string.opt_tm_with)
        "timemachine.without" -> ctx.getString(R.string.opt_tm_without)
        "snowglobe.auto" -> ctx.getString(R.string.opt_by_date)
        "snowglobe.light" -> ctx.getString(R.string.opt_snow_light)
        "snowglobe.full" -> ctx.getString(R.string.opt_sound_full)
        "snowglobe.ambience" -> ctx.getString(R.string.opt_ambience)
        "cemetery.low" -> ctx.getString(R.string.opt_fog_low)
        "cemetery.normal" -> ctx.getString(R.string.opt_graves_normal)
        "gallery.all" -> ctx.getString(R.string.opt_gallery_all)
        "gallery.black" -> ctx.getString(R.string.opt_frame_black)
        "gallery.oak" -> ctx.getString(R.string.opt_frame_oak)
        "gallery.white" -> ctx.getString(R.string.opt_frame_white)
        "gallery.gold" -> ctx.getString(R.string.opt_frame_gold)
        "gallery.fit" -> ctx.getString(R.string.opt_size_fit)
        "gallery.real" -> ctx.getString(R.string.opt_size_real)
        "archeology.real" -> ctx.getString(R.string.opt_arch_real)
        "archeology.fit" -> ctx.getString(R.string.opt_arch_fit)
        "archeology.all" -> ctx.getString(R.string.opt_arch_all)
        "archeology.museum" -> ctx.getString(R.string.opt_arch_museum)
        "archeology.raking" -> ctx.getString(R.string.opt_arch_raking)
        "archeology.bright" -> ctx.getString(R.string.opt_arch_bright)
        "music.all" -> ctx.getString(R.string.music_group_all)
        "music.favs" -> ctx.getString(R.string.music_group_favs)
        "music.calm" -> ctx.getString(R.string.music_group_calm)
        "music.flow" -> ctx.getString(R.string.music_group_flow)
        "music.energetic" -> ctx.getString(R.string.music_group_energetic)
        else -> when {
            d.id == "gallery" && o.matches(Regex("c[1-8]")) -> collectionLabel(ctx, o)
            d.id == "gallery" && io.github.bogdanr.polyorama.core.gallery.ArtShelf.isSlot(o) -> artLabel(ctx, o)
            d.id == "constellation" && o.matches(Regex("s[1-8]")) -> storyLabel(ctx, o)
            d.id == "archeology" && Artefacts.itemOf(o) != null -> Artefacts.itemOf(o)!!.title(lang(ctx))
            d.id == "archeology" && o.startsWith(Artefacts.COLLECTION_PREFIX) ->
                Artefacts.catalog.collectionBySlot[o.drop(1).toIntOrNull()]?.title?.let {
                    io.github.bogdanr.polyorama.core.archeology.ArchCatalog.pick(it, lang(ctx)) } ?: o
            d.adult -> adultOption(ctx, o) ?: option(ctx, o)
            else -> option(ctx, o)
        }
    }

    /** A story slot by its people and song title, or "Story 3" while it is empty. */
    private fun storyLabel(ctx: Context, slot: String): String {
        val n = slot.drop(1).toInt()
        val title = try {
            io.github.bogdanr.polyorama.agent.AgentService.instance?.journey?.book()?.stories?.getOrNull(n - 1)?.title
        } catch (e: Exception) { null }
        return title?.takeIf { it.isNotBlank() }?.take(40) ?: ctx.getString(R.string.opt_story_slot, n)
    }

    /** An art collection slot by the collection's title ("Portrete celebre"), or the slot while empty. */
    private fun artLabel(ctx: Context, slot: String): String = try {
        io.github.bogdanr.polyorama.agent.AgentService.instance?.art?.bySlot(slot)?.title(lang(ctx))
    } catch (e: Exception) { null } ?: slot

    /** A collection slot by its saved name ("Copiii"), or "Collection 3" while it is empty. */
    private fun collectionLabel(ctx: Context, slot: String): String {
        val name = try {
            io.github.bogdanr.polyorama.agent.AgentService.instance?.immich?.book()?.slot(slot)?.name
        } catch (e: Exception) { null }
        return name?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.opt_gallery_slot, slot.drop(1).toInt())
    }

    fun option(ctx: Context, o: String): String = when (o) {
        "cute" -> ctx.getString(R.string.opt_cute)
        "scary" -> ctx.getString(R.string.opt_scary)
        "shy" -> ctx.getString(R.string.opt_shy)
        "curious" -> ctx.getString(R.string.opt_curious)
        "never" -> ctx.getString(R.string.opt_never)
        "rare" -> ctx.getString(R.string.opt_rare)
        "often" -> ctx.getString(R.string.opt_often)
        "low" -> ctx.getString(R.string.opt_low)
        "normal" -> ctx.getString(R.string.opt_normal)
        "high" -> ctx.getString(R.string.opt_high)
        "few" -> ctx.getString(R.string.opt_few)
        "many" -> ctx.getString(R.string.opt_many)
        "off" -> ctx.getString(R.string.opt_off)
        "on" -> ctx.getString(R.string.opt_on)
        "dense" -> ctx.getString(R.string.opt_dense)
        "full" -> ctx.getString(R.string.opt_full)
        "crescent" -> ctx.getString(R.string.opt_crescent)
        "h_alpha" -> ctx.getString(R.string.opt_h_alpha)
        "visible" -> ctx.getString(R.string.opt_visible)
        "eclipse" -> ctx.getString(R.string.opt_eclipse)
        "fill" -> ctx.getString(R.string.opt_fill)
        "large" -> ctx.getString(R.string.opt_large)
        "medium" -> ctx.getString(R.string.opt_medium)
        "calm" -> ctx.getString(R.string.opt_calm)
        "dark" -> ctx.getString(R.string.opt_dark)
        "strobe" -> ctx.getString(R.string.opt_strobe)
        "active" -> ctx.getString(R.string.opt_active)
        "slow" -> ctx.getString(R.string.opt_slow)
        "show" -> ctx.getString(R.string.opt_show)
        "today" -> ctx.getString(R.string.opt_today)
        "gibbous" -> ctx.getString(R.string.opt_gibbous)
        "half" -> ctx.getString(R.string.opt_half)
        "still" -> ctx.getString(R.string.opt_still)
        "drift" -> ctx.getString(R.string.opt_drift)
        "breeze" -> ctx.getString(R.string.opt_breeze)
        "gusty" -> ctx.getString(R.string.opt_gusty)
        "quiet" -> ctx.getString(R.string.opt_quiet)
        "loud" -> ctx.getString(R.string.opt_loud)
        // Newer options (Jungle: mixes, light, species; Varmints: density/creep/size) by name:
        // opt_<option>.
        else -> ctx.resources.getIdentifier("opt_$o", "string", ctx.packageName).takeIf { it != 0 }?.let { ctx.getString(it) } ?: o
    }
}

/**
 * The last settings of every scene (art plan v3: "remembered"), kept on every unit. Stored by
 * name (`style=scary,count=3`), so adding or reordering settings keeps the others; unknown keys
 * and options fall back to the defaults.
 */
class ScenePrefs(private val ctx: Context) {
    private val p = ctx.getSharedPreferences("scenes", Context.MODE_PRIVATE)

    /**
     * The gallery's remembered photo collection on a unit with no photo server key: forgotten, so
     * the gallery opens on an exhibition, not on "the photo server is not set up" (owner
     * 2026-11-27; the old default was `c1`, and every unit that ran the gallery once remembers it).
     */
    private fun stale(d: SceneDef, s: io.github.bogdanr.polyorama.core.scene.Setting, v: String?) =
        d.id == io.github.bogdanr.polyorama.core.scene.Scenes.GALLERY.id && v != null && v in s.last &&
            !io.github.bogdanr.polyorama.agent.photos.ImmichKey(ctx).isSet

    fun params(d: SceneDef): List<Int> {
        val saved = p.getString("settings_${d.id}", "")!!.split(',').mapNotNull { kv ->
            kv.split('=').takeIf { it.size == 2 }?.let { it[0] to it[1] }
        }.toMap()
        val remembered = d.settings.map { s ->
            val v = (saved[s.key] ?: d.oldKey(s.key)?.let { saved[it] }).takeIf { !stale(d, s, it) }
            s.options.indexOf(v).takeIf { it >= 0 } ?: s.default
        }
        // A calibration of 3D glasses starts from what the room knows (plan 3d-glasses v1), not
        // from what this unit's strip showed last: the room's settings are the truth.
        val settings = io.github.bogdanr.polyorama.agent.AgentService.instance?.settings ?: return remembered
        return io.github.bogdanr.polyorama.core.stereo.Glasses.seeded(d, remembered) { settings.effective(it) }
    }

    fun save(d: SceneDef, params: List<Int>) {
        val n = d.normalize(params)
        val s = d.settings.mapIndexed { i, st -> "${st.key}=${st.options[n[i]]}" }.joinToString(",")
        if (p.getString("settings_${d.id}", null) != s) p.edit().putString("settings_${d.id}", s).remove("params_${d.id}").apply()
    }

    /**
     * [seed] for starting [d] on every wall: the Cimitir's passing ghosts take this unit's Fantome
     * style (plan cemetery v3), carried in the seed so every wall agrees. Other scenes: unchanged.
     */
    fun seedFor(d: SceneDef, seed: Long): Long =
        if (d.id != Scenes.CEMETERY.id) seed
        else Cemetery.withStyle(seed, Scenes.GHOSTS.option(params(Scenes.GHOSTS), "style") == "scary")

    /** The scene the Scene card starts: the last one started (switching included). */
    var last: String
        get() = p.getString("last", "") ?: ""
        set(v) = p.edit().putString("last", v).apply()
}

/**
 * The settings strip (art plan v3, "where they are changed"): a dim band at the bottom of the
 * active wall while a scene runs. Left/Right pick a setting, Up/Down change it, OK/Back close.
 * Closed, it shows a short hint for a few seconds after a scene starts.
 *
 * It lives in a small panel window over the bottom [HEIGHT] design pixels of the wall (the scene
 * surface covers the launcher window), present only while it draws something.
 */
class SceneStripView(ctx: Context) : View(ctx) {
    var def: SceneDef? = null
    var params: List<Int> = emptyList()
    var selected = -1
    var accent = Design.accent(0)
    /** Walls in the room: with more than one, Left/Right hand the remote to the neighbour (the start hint says so). */
    var walls = 1
    /**
     * Set while a scene for ChromaDepth glasses plays ([Scenes.FOR_CHROMADEPTH]): no white or grey,
     * white looks doubled through the glasses (owner 2026-12-04). Every text is red, the names a
     * dimmer red (owner the same day: "Let's make the text in te menu red"; red is the nearest
     * colour through the glasses, so the menu floats in front of the scene). Red and yellow
     * letters on dark blue, at the glasses' light caps, had been tried first: "impossible to read
     * ... seriously uggly".
     */
    var noWhite = false
    private var hintUntil = 0L

    private val GLASSES_RED = Color.rgb(255, 40, 30)

    /** [Design.TEXT], or red when there must be no white. */
    private val text get() = if (noWhite) GLASSES_RED else Design.TEXT
    /** [Design.DIM], or a dimmer red. */
    private val dimText get() = if (noWhite) dimmed(GLASSES_RED) else Design.DIM
    private fun dimmed(c: Int) = Color.rgb(Color.red(c) * 11 / 20, Color.green(c) * 11 / 20, Color.blue(c) * 11 / 20)

    private fun paint(size: Float, color: Int, face: String = "sans-serif", align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; this.color = color; textAlign = align; typeface = Typeface.create(face, Typeface.NORMAL) }

    private val pBand = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 0, 0, 0) }
    private val pTitle = paint(30f, Design.TEXT, "sans-serif-medium")
    private val pHint = paint(24f, Design.DIM, align = Paint.Align.RIGHT)
    private val pHintC = paint(26f, Design.DIM, align = Paint.Align.CENTER)
    private val pLabel = paint(24f, Design.DIM, align = Paint.Align.CENTER)
    private val pValue = paint(36f, Design.TEXT, "sans-serif-light", Paint.Align.CENTER)
    private val pMark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val band = RectF()

    fun hint(ms: Long = 5000) {
        hintUntil = SystemClock.uptimeMillis() + ms
        invalidate()
        postInvalidateDelayed(ms + 50)
    }

    fun hinting() = SystemClock.uptimeMillis() < hintUntil

    /** [text] cut to [maxW] with an ellipsis, so a long option never runs into its neighbour. */
    private fun fit(text: String, p: Paint, maxW: Float): String {
        if (p.measureText(text) <= maxW) return text
        val ell = "…"
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (p.measureText(text.substring(0, mid) + ell) <= maxW) lo = mid else hi = mid - 1
        }
        return if (lo <= 0) ell else text.substring(0, lo).trimEnd() + ell
    }

    /** Something to draw: the open strip or the start hint. */
    fun wanted() = (def?.settings?.indices?.contains(selected) ?: false) || hinting()

    companion object {
        /** Design pixels covered from the bottom: the band (540..696) and the hint line. */
        const val HEIGHT = 200f
        /** Space between two strip columns' texts (design px). */
        private const val COL_PAD = 36f
    }

    override fun onDraw(c: Canvas) {
        val d = def ?: return
        c.save()
        // Design coordinates of the full wall; this window shows only its bottom.
        val k = width / Design.W
        c.translate(0f, height - Design.H * k)
        c.scale(k, k)
        if (selected !in d.settings.indices) {
            if (hinting()) {
                pHintC.color = dimText
                // Up/Down are the scene's (owner 2026-12-04): no hint names them. Archaeology and VMS-1 keep Left/Right too.
                val side = walls > 1 && d.id != Scenes.ARCHEOLOGY.id && !Scenes.isVms(d.id)
                val shape = d.id in Scenes.UP_DOWN_SHAPE
                val keys = context.getString(when {
                    side && shape -> R.string.scene_start_hint_walls_shape
                    shape -> R.string.scene_start_hint_shape
                    side -> R.string.scene_start_hint_walls
                    else -> R.string.scene_start_hint
                })
                c.drawText("${SceneText.title(context, d)}  ·  $keys", Design.W / 2, Design.H - 52f, pHintC)
            }
            c.restore()
            return
        }
        band.set(Design.SAFE - 16f, 540f, Design.W - Design.SAFE + 16f, Design.H - 24f)
        c.drawRoundRect(band, 22f, 22f, pBand)
        pTitle.color = if (noWhite) GLASSES_RED else accent
        c.drawText(SceneText.title(context, d), Design.SAFE + 8f, 584f, pTitle)
        pHint.color = dimText
        c.drawText(context.getString(R.string.scene_strip_hint), Design.W - Design.SAFE - 8f, 584f, pHint)
        val p = d.normalize(params)
        val cols = columns(d, p)
        var left = Design.SAFE
        d.settings.forEachIndexed { i, s ->
            val colW = cols[i]
            val maxW = colW - 10f
            val x = left + colW / 2
            left += colW
            val sel = i == selected
            pLabel.color = if (sel) text else dimText
            c.drawText(fit(SceneText.setting(context, d, s.key), pLabel, maxW), x, 628f, pLabel)
            val v = s.options[p[i]]
            pValue.color = if (sel && !noWhite) accent else text
            c.drawText(if (s.numeric) v else fit(SceneText.option(context, d, v), pValue, maxW), x, 674f, pValue)
            if (sel) {
                pMark.color = if (noWhite) GLASSES_RED else accent
                c.drawRoundRect(x - 54f, 684f, x + 54f, 689f, 3f, 3f, pMark)
            }
        }
        c.restore()
    }

    /**
     * Column widths by what they hold (owner 2026-11-06: an artefact's name was cut while "Fit" and
     * "On" sat in columns as wide): each column as wide as its name and its longest option, the
     * room left shared out evenly; short of room, only the widest columns give some up. Sized by
     * every option, not the one shown, so the columns stay put while a value changes.
     */
    private fun columns(d: SceneDef, p: List<Int>): FloatArray {
        val total = Design.W - 2 * Design.SAFE
        val need = FloatArray(d.settings.size) { i ->
            val s = d.settings[i]
            val opts = if (s.numeric) s.options.asSequence().map { pValue.measureText(it) }
                else s.options.asSequence().filter { !Scenes.skipOption(d, s.key, it, p) }
                    .map { pValue.measureText(SceneText.option(context, d, it)) }
            maxOf(pLabel.measureText(SceneText.setting(context, d, s.key)), opts.maxOrNull() ?: 0f) + COL_PAD
        }
        val sum = need.sum()
        if (sum <= total) return FloatArray(need.size) { need[it] + (total - sum) / need.size }
        // The cap that makes them fit: columns under it keep their width.
        val sorted = need.sorted()
        var rest = total
        var cap = total / need.size
        for ((k, w) in sorted.withIndex()) {
            val c = rest / (sorted.size - k)
            if (w <= c) rest -= w else { cap = c; break }
        }
        return FloatArray(need.size) { minOf(need[it], cap) }
    }
}
