package io.github.bogdanr.polyorama.agent.kinect

import android.graphics.BitmapFactory
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.CrashLog
import io.github.bogdanr.polyorama.agent.Json
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.paint.ArtBlurb
import io.github.bogdanr.polyorama.core.paint.Brush
import io.github.bogdanr.polyorama.core.paint.PaintStudio
import io.github.bogdanr.polyorama.core.paint.PaintHang
import io.github.bogdanr.polyorama.core.paint.Palette
import java.io.File
import java.util.Calendar
import org.json.JSONObject

/**
 * The saved light paintings as an art gallery collection (owner 2026-11-03: the other walls show
 * past works "framed in a nice frame with the year as date when it was painted and some
 * pretentious bullshit description").
 *
 * - The wall with the camera keeps the paintings (PNGs in `files/artworks`) and, next to each, what
 *   it was made of (a JSON of the same name: colours, brushes, strokes, minutes, painters, hour; [record]). Older
 *   paintings without one get their colours from their pixels.
 * - [publish] turns them into the collection [ID] (newest first, a baroque gold frame, the label
 *   from [ArtBlurb]) and installs it like any collection: every wall gets it.
 * - A work's URL is `http://polyorama.paint/<unit>/<file>` ([PaintHang.url]): no such host; the art cache
 *   asks that unit for the file over the signed peer API ([fetch]), and the walls share their
 *   copies as for any work.
 */
class PaintGallery(private val svc: AgentService) {
    private val dir get() = File(svc.filesDir, PaintGame.ARTWORKS)

    /** A just-saved painting: what [s] holds now, next to [png]. Under the studio's lock. */
    fun record(png: File, s: PaintStudio, now: Long) {
        val strokes = s.strokes
        val colors = strokes.filter { it.brush != Brush.ERASER }.groupingBy { it.color }.eachCount()
            .entries.sortedByDescending { it.value }.mapNotNull { e -> Palette.COLORS.indexOf(e.key).takeIf { it >= 0 } }
        val first = strokes.minOfOrNull { it.startMs } ?: now
        val o = Json.obj(
            "colors" to colors,
            "brushes" to strokes.map { it.brush.id }.distinct(),
            "strokes" to strokes.size,
            "minutes" to Math.round((now - first) / 6000.0) / 10.0,
            "painters" to strokes.map { it.painter }.distinct().size,
            "hour" to Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        )
        File(dir, png.nameWithoutExtension + ".json").writeText(Json.write(o))
    }

    /** What [png] was made of: its record, else its colours from its pixels. */
    fun meta(png: File): ArtBlurb.Meta {
        val year = Regex("""paint-(\d{4})""").find(png.name)?.groupValues?.get(1)?.toIntOrNull()
            ?: Calendar.getInstance().apply { timeInMillis = png.lastModified() }.get(Calendar.YEAR)
        val rec = File(dir, png.nameWithoutExtension + ".json")
        if (rec.isFile) try {
            val o = JSONObject(rec.readText())
            fun ints(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getInt(it) } }.orEmpty()
            fun strs(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            return ArtBlurb.Meta(png.name, year, ints("colors"), strs("brushes").toSet(), o.optInt("strokes"),
                o.optDouble("minutes", 0.0), o.optInt("painters"), o.optInt("hour", -1))
        } catch (e: Exception) {
            AgentLog.add("paint: ${rec.name} unreadable (${e.message})")
        }
        return ArtBlurb.Meta(png.name, year, colorsOf(png))
    }

    /** The palette colours lit in [png], most first (the shares under [MIN_SHARE] left out). */
    private fun colorsOf(png: File): List<Int> {
        val b = BitmapFactory.decodeFile(png.path, BitmapFactory.Options().apply { inSampleSize = 8 }) ?: return emptyList()
        val count = IntArray(Palette.COLORS.size)
        var lit = 0
        val row = IntArray(b.width)
        for (y in 0 until b.height) {
            b.getPixels(row, 0, b.width, 0, y, b.width, 1)
            for (p in row) {
                val r = p shr 16 and 0xFF; val g = p shr 8 and 0xFF; val bl = p and 0xFF
                if (maxOf(r, g, bl) < LIT) continue
                lit++
                var best = 0; var bestD = Int.MAX_VALUE
                for (i in Palette.COLORS.indices) {
                    val c = Palette.COLORS[i]
                    if (c == Palette.RAINBOW) continue
                    val d = sq(r - (c shr 16 and 0xFF)) + sq(g - (c shr 8 and 0xFF)) + sq(bl - (c and 0xFF))
                    if (d < bestD) { bestD = d; best = i }
                }
                count[best]++
            }
        }
        b.recycle()
        if (lit == 0) return emptyList()
        return count.indices.filter { count[it] >= lit * MIN_SHARE }.sortedByDescending { count[it] }
    }

    private fun sq(v: Int) = v * v

    private fun own() = dir.listFiles { f -> f.isFile && f.name.matches(FILE) }.orEmpty().sortedByDescending { it.name }.take(MAX)

    /**
     * Installs the collection with every painting here, the other walls' left in it ([PaintHang]).
     * Nothing to do when there are none here, unless the last one was just deleted ([emptied]). Any thread.
     */
    @Synchronized
    fun publish(emptied: Boolean = false) {
        try {
            val pngs = own()
            if (pngs.isEmpty() && !emptied) return
            val unit = svc.store.unitId
            val mine = pngs.map { png ->
                val m = meta(png)
                val l = ArtBlurb.label(m)
                mapOf("url" to PaintHang.url(unit, png.name), "title" to l.title, "artist" to ARTIST, "year" to m.year.toString(),
                    "description" to l.description, "credit" to CREDIT)
            }
            val items = PaintHang.works(svc.art.get(ID)?.text, unit, mine, MAX, svc.store::isMember)
            if (items.isEmpty()) {
                if (svc.art.get(ID) != null) svc.art.delete(ID)
                AgentLog.add("paint: gallery removed (no paintings left)")
                return
            }
            val pack = Json.obj(
                "format" to "polyorama.gallery", "version" to 1, "id" to ID,
                "name" to mapOf("en" to "Light paintings", "ro" to "Picturi cu lumină"),
                "description" to mapOf("en" to "What was painted with light on this wall, as the museums would hang it.",
                    "ro" to "Ce s-a pictat cu lumină pe acest perete, așa cum l-ar expune muzeele."),
                "curator" to "Polyorama",
                "look" to Json.obj("frame" to Json.obj("style" to "baroque", "color" to "#c9a24a"),
                    "label" to Json.obj("show" to true, "size" to 1.0),
                    "perWall" to 1, "order" to "shuffle", "paceS" to PACE_S, "brightness" to 1.0, "medium" to "painting"),
                "items" to items,
            )
            val text = Json.write(pack)
            if (svc.art.get(ID)?.text == text) return
            val r = svc.art.install(text)
            AgentLog.add("paint: gallery ${if (r.pack != null) "published" else "not published (${r.error ?: r.issues})"}: ${pngs.size} paintings here, ${items.size} in all")
        } catch (e: Exception) {
            CrashLog.caught("paint gallery", e)
        }
    }

    /**
     * Every wall's list of the saved paintings, newest first, from the collection every wall has
     * (PK7, owner 2026-12-12: delete the ones saved by accident, from the phone and the web app):
     * the unit that keeps each one, its file, title and year, and where its picture is.
     */
    fun list(): List<Json.Obj> {
        val pack = svc.art.get(ID) ?: return emptyList()
        return pack.items.mapNotNull { it ->
            val (unit, name) = PaintHang.parts(it.url) ?: return@mapNotNull null
            if (!name.matches(FILE)) return@mapNotNull null
            Json.obj("unit" to unit, "file" to name, "title" to (it.title["en"] ?: it.title.values.firstOrNull() ?: name),
                "title_ro" to it.title["ro"], "year" to it.year, "image" to "/api/u/$unit/api/games/paint/art/$name")
        }
    }

    /**
     * Deletes the painting [name] here (PK7): its PNG and record go to `files/[TRASH]` for
     * [TRASH_DAYS] days ([restore] brings it back), and the collection is published again without
     * it on every wall; the home's last one gone takes the collection with it. False = no such painting.
     */
    @Synchronized
    fun delete(name: String): Boolean {
        val png = file(name) ?: return false
        val trash = File(svc.filesDir, TRASH).apply { mkdirs() }
        val to = File(trash, png.name)
        if (!png.renameTo(to)) return false
        to.setLastModified(System.currentTimeMillis())
        File(dir, png.nameWithoutExtension + ".json").takeIf { it.isFile }?.renameTo(File(trash, png.nameWithoutExtension + ".json"))
        prune(trash)
        AgentLog.add("paint: deleted $name (kept $TRASH_DAYS days in $TRASH)")
        publish(emptied = true)
        return true
    }

    /** A deleted painting back in the collection (PK7); false = not in the trash. */
    @Synchronized
    fun restore(name: String): Boolean {
        if (!name.matches(FILE)) return false
        val trash = File(svc.filesDir, TRASH)
        val png = File(trash, name).takeIf { it.isFile } ?: return false
        dir.mkdirs()
        if (!png.renameTo(File(dir, name))) return false
        File(trash, png.nameWithoutExtension + ".json").takeIf { it.isFile }?.renameTo(File(dir, png.nameWithoutExtension + ".json"))
        AgentLog.add("paint: restored $name")
        publish(emptied = true)
        return true
    }

    /** The deleted paintings still kept, newest deletion first. */
    fun trashed(): List<String> = File(svc.filesDir, TRASH).listFiles { f -> f.isFile && f.name.matches(FILE) }.orEmpty()
        .sortedByDescending { it.lastModified() }.map { it.name }

    private fun prune(trash: File) {
        val old = System.currentTimeMillis() - TRASH_DAYS * 86_400_000L
        trash.listFiles().orEmpty().filter { it.isFile && it.lastModified() < old }.forEach { it.delete() }
    }

    /** The painting [name] here, or null (a name from outside is checked). */
    fun file(name: String): File? = name.takeIf { it.matches(FILE) }?.let { File(dir, it) }?.takeIf { it.isFile }

    /** The picture [name] here, hanging or deleted and still kept (the web app shows what it can bring back). */
    fun picture(name: String): File? = file(name) ?: name.takeIf { it.matches(FILE) }?.let { File(File(svc.filesDir, TRASH), it) }?.takeIf { it.isFile }

    companion object {
        const val ID = "light-paintings"
        /** Deleted paintings wait here this long (a child's painting can't be made again). */
        const val TRASH = "artworks-trash"
        const val TRASH_DAYS = 7
        const val ARTIST = "Atelier Polyorama"
        const val CREDIT = "Light on a wall · Polyorama"
        /** The other walls change painting this often while someone paints. */
        const val PACE_S = 40
        /** The newest this many go in the collection. */
        const val MAX = 200
        const val LIT = 60
        const val MIN_SHARE = 0.06
        val FILE = Regex("""^paint-[0-9-]{8,40}\.png$""")

        /**
         * A painting's bytes for the art cache, when [url] is one of ours ([PaintHang.url]); null for any
         * other URL. From this unit's files, or from the unit that painted it.
         */
        fun fetch(svc: AgentService, url: String): ByteArray? {
            val (unit, name) = PaintHang.parts(url) ?: return null
            if (!name.matches(FILE)) return null
            if (unit == svc.store.unitId) return svc.paint.gallery.file(name)?.readBytes()
            val addr = svc.store.addrOf(unit) ?: return null
            val r = Peers.request(addr, "GET", "/api/games/paint/art/$name", 15_000)
            return r.body.takeIf { r.ok && it.size > 64 }
        }
    }
}
