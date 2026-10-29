package io.github.bogdanr.polyorama.core.gallery

import io.github.bogdanr.polyorama.core.mood.MoodIssue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Art gallery plan: the collection file, its look and the shelf slots. */
class ArtPackTest {
    private val sample = """
        {
          "format": "polyorama.gallery", "version": 1, "id": "portrete",
          "name": {"en": "Portraits", "ro": "Portrete"}, "curator": "Polyorama",
          "look": {"frame": {"style": "gold", "width": 0.06}, "mat": {"color": "#efe9dc", "width": 0.1},
                   "label": {"show": true, "size": 1.2}, "perWall": 2, "order": "sequence", "paceS": 120},
          "future": {"kept": true},
          "items": [
            {"url": "https://example.org/a.jpg", "title": "Mona Lisa", "artist": "Leonardo", "year": "c. 1503",
             "description": {"en": "Smile", "ro": "Zâmbet"}, "size": [53, 77]},
            {"url": "https://example.org/b.jpg", "title": "B", "frame": {"style": "flat", "color": "#202020"}, "label": false}
          ]
        }
    """.trimIndent()

    @Test
    fun parsesTheLookAndItems() {
        val (p, issues) = ArtPack.parse(sample)
        assertNotNull(p, issues.joinToString())
        assertEquals("portrete", p.id)
        assertEquals("Portrete", p.title("ro"))
        assertEquals("Portraits", p.title("de"))
        assertEquals("gold", p.look.frameStyle)
        assertEquals(0xefe9dc, p.look.matColor)
        assertEquals(2, p.look.perWall)
        assertTrue(p.look.sequence)
        assertEquals(120, p.look.paceS)
        assertEquals(1.2, p.look.labelSize, 1e-9)
        val a = p.items[0]
        assertEquals("Zâmbet", a.descriptionText("ro"))
        assertEquals(53.0 to 77.0, a.sizeCm)
        assertEquals("gold", a.look.frameStyle)
        // An item overrides only what it names.
        val b = p.items[1]
        assertEquals("flat", b.look.frameStyle)
        assertEquals(0x202020, b.look.frameColor)
        assertEquals(PeriodFrame.width("flat"), b.look.frameWidth, 1e-9) // a frame named without a width: its own width
        assertEquals(false, b.look.label)
        assertEquals(2, b.look.perWall)
        assertTrue(issues.none { it.level == MoodIssue.Level.ERROR })
    }

    @Test
    fun keyAndShaAreStable() {
        val p = ArtPack.parse(sample).first!!
        assertEquals(ArtItem.keyOf("https://example.org/a.jpg"), p.items[0].key)
        assertEquals(16, p.items[0].key.length)
        assertEquals(p.sha, ArtPack.parse(sample).first!!.sha)
        // The text is what travels, so unknown fields survive and change the version.
        assertTrue("\"future\"" in p.text)
        assertNotEquals(p.sha, ArtPack.parse(sample.replace("Portraits", "Portraits!")).first!!.sha)
    }

    @Test
    fun refusesWhatCannotWork() {
        assertNull(ArtPack.parse("""{"id": "x y", "items": [{"url": "https://e.org/a.jpg"}]}""").first)
        assertNull(ArtPack.parse("""{"id": "ok-id", "items": []}""").first)
        assertNull(ArtPack.parse("""{"id": "ok-id", "items": [{"url": "file:///etc/passwd"}]}""").first)
        assertNull(ArtPack.parse("""{"id": "ok-id", "version": 9, "items": [{"url": "https://e.org/a.jpg"}]}""").first)
        assertNull(ArtPack.parse("""{"format": "other", "id": "ok-id", "items": [{"url": "https://e.org/a.jpg"}]}""").first)
        assertNull(ArtPack.parse("{ not json").first)
    }

    @Test
    fun clampsAndWarnsInsteadOfRefusing() {
        val (p, issues) = ArtPack.parse("""{"id": "ok-id", "look": {"perWall": 9, "frame": {"style": "neon", "width": 3}},
            "items": [{"url": "https://e.org/a.jpg"}, {"url": "https://e.org/a.jpg"}]}""")
        assertNotNull(p)
        assertEquals(ArtLook.MAX_PER_WALL, p.look.perWall)
        assertEquals("black", p.look.frameStyle)
        assertEquals(0.2, p.look.frameWidth, 1e-9)
        assertEquals(1, p.items.size) // the same image twice is shown once
        assertTrue(issues.size >= 4, issues.joinToString())
    }

    @Test
    fun noFrameMeansNoPassepartout() {
        val l = ArtLook(frameStyle = "none", frameWidth = 0.05, matWidth = 0.3, medium = "photograph")
        assertEquals(0.0, l.mouldShown); assertEquals(0.0, l.matShown)
        val framed = l.copy(frameStyle = "black")
        assertEquals(0.3, framed.matShown)
        // A wide passepartout (up to 80 % of the short side) is read as given.
        val p = ArtPack.parse("""{"id": "ok-id", "look": {"mat": {"width": 0.8}}, "items": [{"url": "https://e.org/a.jpg"}]}""").first!!
        assertEquals(0.8, p.look.matWidth, 1e-9)
        assertEquals(0.10, ArtLook.DEFAULT.matWidth, 1e-9)
    }

    @Test
    fun lookRoundTripsThroughJson() {
        val l = ArtLook(frameStyle = "oak", frameColor = 0x123456, matWidth = 0.2, label = false, perWall = 3, sequence = true, height = 0.96)
        val text = io.github.bogdanr.polyorama.core.mood.MiniJson.write(l.json())
        val back = ArtLook.parse(io.github.bogdanr.polyorama.core.mood.MiniJson.obj(text), ArtLook.DEFAULT, "look") { error(it) }
        assertEquals(l, back)
    }

    @Test
    fun autoHeightFollowsTheWorksRealSize() {
        fun pack(look: String, vararg hCm: Double) = ArtPack.parse("""{"id": "sizes", "look": {$look}, "items": [""" +
            hCm.mapIndexed { i, h -> """{"url": "https://e.org/$i.jpg", "size": [50, $h]}""" }.joinToString() + "]}").first!!
        // Portraits around 82 cm on a 150 cm picture: half its height.
        assertEquals(0.5, pack("", 60.0, 82.0, 120.0).autoHeight(150.0), 1e-9)
        // Small prints never go below 40 %, monumental canvases never above the picture.
        assertEquals(0.4, pack("", 30.0, 34.0, 38.0).autoHeight(150.0), 1e-9)
        assertEquals(1.0, pack("", 300.0, 400.0).autoHeight(150.0), 1e-9)
        // A taller picture shows the same works at a smaller fraction of it.
        assertEquals(0.4, pack("", 60.0, 82.0, 120.0).autoHeight(200.0), 1e-9)
        // No sizes: the default; a height in the file wins, "auto" is the default.
        assertEquals(ArtPack.AUTO_HEIGHT, ArtPack.parse("""{"id": "nosize", "items": [{"url": "https://e.org/a.jpg"}]}""").first!!.autoHeight(150.0), 1e-9)
        val fixed = pack("\"height\": 0.9", 30.0)
        assertEquals(0.9, fixed.heightOf(fixed.items[0], 150.0), 1e-9)
        assertEquals(null, pack("\"height\": \"auto\"", 30.0).look.height)
    }

    @Test
    fun shelfKeepsSlotsStable() {
        val builtIn = mapOf("portrete" to "a1", "foto" to "a2")
        assertEquals("a1", ArtShelf.assign("portrete", builtIn, emptyMap()))
        assertEquals("a21", ArtShelf.assign("mine", builtIn, emptyMap()))
        assertEquals("a22", ArtShelf.assign("other", builtIn, mapOf("mine" to "a21")))
        // An update keeps its slot; a freed slot is reused.
        assertEquals("a24", ArtShelf.assign("mine", builtIn, mapOf("mine" to "a24", "x" to "a21")))
        assertEquals("a21", ArtShelf.assign("new", builtIn, mapOf("y" to "a22")))
        val full = ArtShelf.USER_SLOTS.mapIndexed { i, s -> "p$i" to s }.toMap()
        assertNull(ArtShelf.assign("one-more", builtIn, full))
        assertEquals("a5", ArtShelf.slotOf(ArtShelf.encode("abc", "unit", "a5")))
        assertNull(ArtShelf.slotOf("abc unit"))
    }

    @Test
    fun vignetteHangsBareAndFades() {
        val warns = mutableListOf<String>()
        val l = ArtLook.parse(mapOf("frame" to mapOf("style" to "vignette"), "mat" to mapOf("width" to 0.2)), ArtLook.DEFAULT.copy(medium = "photograph"), "look") { warns += it }
        assertEquals(emptyList(), warns)
        assertEquals(0.0, l.mouldShown)
        assertEquals(0.0, l.matShown)
        assertEquals(0.08, l.fadeShown)
        assertEquals(ArtLook.STYLES.size - 1, l.styleIndex) // the shader's last style
        assertEquals(0.0, ArtLook.DEFAULT.fadeShown)
    }

    @Test
    fun packsOnSlotsTheBuiltInsTookMove() {
        val builtIn = mapOf("portrete" to "a1", "space" to "a15")
        // "mine" sat on a13 when built-ins stopped at a12; "portrete" is an edited built-in; "ok" is fine.
        val user = mapOf("mine" to "a13", "zed" to "a15", "portrete" to "a1", "ok" to "a21")
        assertEquals(mapOf("mine" to "a22", "zed" to "a23"), ArtShelf.moves(builtIn, user))
        assertEquals(emptyMap(), ArtShelf.moves(builtIn, mapOf("ok" to "a21")))
    }

    @Test
    fun shelfResolvesConflictsTheSameEverywhere() {
        val builtIn = mapOf("portrete" to "a1")
        val m = ArtShelf.resolve(builtIn, mapOf("zeta" to "a21", "alpha" to "a21", "portrete" to "a21"))
        assertEquals("alpha", m["a21"])
        assertEquals("portrete", m["a1"]) // an edited built-in keeps the built-in's slot
        assertEquals(2, m.size)
    }
}
