package io.github.bogdanr.polyorama.agent.scene.vms

import io.github.bogdanr.polyorama.agent.launcher.Design
import io.github.bogdanr.polyorama.core.vms.VmsInstrument
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A song as the Songs picture shows it on its place (pad layout plan VP3): its [name], the family it belongs to
 * ([colour], one of the six accents: a copy keeps its parent's), its [tempo], whether it is [locked] (it loads the
 * same every time), and what it is doing ([state]).
 */
class VmsSongTile(val name: String, val colour: Int, val tempo: Int, val locked: Boolean, val state: Int) {
    companion object {
        /** No song on the place; a song that waits; the song that plays; the song that takes over at the next bar. */
        const val EMPTY = 0; const val FULL = 1; const val PLAYING = 2; const val QUEUED = 3
    }
}

/** The songs' places as the Songs picture asks for them: sixteen to a page, as the pad has sixteen pads. */
interface VmsSongTiles {
    /** The page on show: 0 = places 0-15, 1 = places 16-31 (the pad's second bank). */
    val page: Int
    /** The song on [place] (0-31), or null when there is none. */
    fun tile(place: Int): VmsSongTile?
}

/**
 * The Songs (pad layout plan VP3): a page of sixteen places as the pad's 4 x 4 pads lie, the first one on the top
 * left, read like a page. Each song is a tile in its family's colour, with its name and its tempo. The one that plays
 * is filled, its words black on it; one that waits is an outline with white words; an empty place is a faint outline
 * with its number. The one that takes over at the next bar fills up from its foot as the bar line nears. A locked
 * song wears a small lock in its lower right corner (a fill leaves that corner open for it: nothing dark can be drawn
 * over light here).
 *
 * A device that keeps one session only gives no songs: then the first place is "Song 1", playing, at the tempo that
 * runs, and the other places are empty.
 */
class SongsPicture(private val c: VmsCanvas) {
    private val m get() = c.m

    fun draw(vms: VmsInstrument, songs: VmsSongTiles?, w: Float, h: Float) {
        val u = m.stroke
        val page = (songs?.page ?: 0).coerceIn(0, PAGES - 1)
        val gap = m.text * 0.45f
        val top = m.text * 0.5f
        val tw = (w - 2 * m.pad - (SIDE - 1) * gap) / SIDE
        // as the pads lie: never taller than wide; on an upright wall the page stands in the middle of the height
        val th = minOf((h - top - m.text * 0.3f - (SIDE - 1) * gap) / SIDE, tw)
        val y0 = top + (h - top - SIDE * th - (SIDE - 1) * gap) / 2
        val r = m.text * 0.45f
        val inset = m.text * 0.5f
        val nameSize = if (tw >= m.text * 8f) m.text * 1.3f else m.text
        val rising = 1f - vms.barLeft().toFloat()
        for (i in 0 until SIDE * SIDE) {
            val place = page * SIDE * SIDE + i
            val tile = if (songs != null) songs.tile(place) else if (place == 0) VmsSongTile("${c.words(SONG)} 1", 0, vms.clock.bpm.toInt(), false, VmsSongTile.PLAYING) else null
            val x = m.pad + (i % SIDE) * (tw + gap); val y = y0 + (i / SIDE) * (th + gap)
            if (tile == null || tile.state == VmsSongTile.EMPTY) {
                c.rects.box(x + tw / 2, y + th / 2, tw, th, r, Design.FAINT, 3f * u)
                c.text("${place + 1}", x + tw / 2, y + th / 2 + m.text * 0.36f, Design.DIM, VmsLabel.CENTRE)
                continue
            }
            val col = Design.accent(tile.colour)
            // how far down from its top the tile is filled: all of it while it plays, from the foot up while it waits for the bar
            val fillTop = when (tile.state) { VmsSongTile.PLAYING -> y; VmsSongTile.QUEUED -> y + th * (1f - rising); else -> y + th }
            val corner = m.text * 1.45f
            c.rects.box(x + tw / 2, y + th / 2, tw, th, r, col, 3f * u)
            if (!tile.locked) fill(x, y, tw, th, fillTop, r, col)
            else {
                // the lock's corner stays open, inside the tile's outline: the fill is what is left of that corner, and
                // what is over it (reaching well under the first, so their rounded corners do not show where they meet)
                fill(x, y, tw - corner, th, fillTop, r, col)
                fill(x + tw - corner - 2 * r, y, corner + 2 * r, th - corner, fillTop, r, col)
                // (beside the open corner the two are square, as the corner is)
                if (fillTop <= y + th - 2 * r) c.rects.rect(x + tw - corner - r, y + th - r, r, r, 0f, col)
                if (fillTop <= y + th - corner - 2 * r) c.rects.rect(x + tw - r, y + th - corner - r, r, r, 0f, col)
                lock(x + tw - corner / 2, y + th - corner / 2, col)
            }
            val nameY = y + inset + nameSize * 0.78f; val tempoY = y + th - inset
            fun ink(baseline: Float, size: Float) = if (fillTop <= baseline - size * 0.36f) Design.BLACK else Design.TEXT
            c.text(VmsPadHud.fit(tile.name, tw - 2 * inset, nameSize), x + inset, nameY, ink(nameY, nameSize), VmsLabel.LEFT, nameSize)
            c.text("${tile.tempo}", x + inset, tempoY, ink(tempoY, m.text), VmsLabel.LEFT)
        }
    }

    /**
     * Fills the box at ([x], [y]), [w] by [h] with corners rounded by [r], from [top] down to its foot: the edge at
     * [top] is straight, the corners at the foot are the box's own. Filled to within a corner of its top it is taken
     * as full, so the upper corners are the box's too.
     */
    private fun fill(x: Float, y: Float, w: Float, h: Float, top: Float, r: Float, color: Int) {
        val fh = y + h - top
        if (fh <= 1f || w <= 2 * r || h <= 2 * r) return
        if (top <= y + r) { c.rects.rect(x, y, w, h, r, color); return }
        if (fh < 2 * r) {
            // a sliver at the foot: narrower than the box by as much as its corners curve in there
            val cut = r - fh / 2
            c.rects.rect(x + cut, top, w - 2 * cut, fh, fh / 2, color)
            return
        }
        c.rects.rect(x, top, w, fh - r, 0f, color)
        c.rects.rect(x, y + h - 2 * r, w, 2 * r, r, color)
    }

    /**
     * A small padlock, its middle at ([x], [y]): the body a block, the shackle a bow of line over it. It is sized by the
     * words, so on a phone the bow is small, and its line is no wider than the bow can take.
     */
    private fun lock(x: Float, y: Float, color: Int) {
        val u = m.stroke
        val bw = m.text * 0.64f; val bh = m.text * 0.48f
        val bow = m.text * 0.21f
        val bodyTop = y - bh / 2 + bow * 0.7f
        c.rects.rect(x - bw / 2, bodyTop, bw, bh, 2.5f * u, color)
        val by = bodyTop - m.text * 0.1f            // where the bow's legs end and it turns
        val line = minOf(3f * u, bow * 0.66f)
        c.lines.seg(x - bow, bodyTop, 0f, x - bow, by, 0f, line, color)
        c.lines.seg(x + bow, bodyTop, 0f, x + bow, by, 0f, line, color)
        var px = x - bow; var py = by
        for (k in 1..BOW_PARTS) {
            val t = PI * k / BOW_PARTS
            val qx = x - bow * cos(t).toFloat(); val qy = by - bow * sin(t).toFloat()
            c.lines.seg(px, py, 0f, qx, qy, 0f, line, color)
            px = qx; py = qy
        }
    }

    companion object {
        /** Places along a side of the page (the pad's 4 x 4), and pages (its two banks). */
        const val SIDE = 4
        const val PAGES = 2
        /** Straight pieces the lock's bow is drawn with. */
        const val BOW_PARTS = 6
        /** What a song is called until someone names it, in English: the device says it in the viewer's language ([VmsCanvas.words]). */
        const val SONG = "Song"
    }
}
