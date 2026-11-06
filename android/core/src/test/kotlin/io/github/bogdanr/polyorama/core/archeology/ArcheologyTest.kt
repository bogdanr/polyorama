package io.github.bogdanr.polyorama.core.archeology

import io.github.bogdanr.polyorama.core.remote.Effect
import io.github.bogdanr.polyorama.core.scene.Scenes
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ArcheologyTest {
    @AfterTest fun clear() { Artefacts.installed = emptySet(); Artefacts.catalog = ArchCatalog.EMPTY }

    private fun mesh(verts: Int, idx: Int, tangents: Boolean, colours: Boolean = false): ByteBuffer {
        val per = ArchMesh.STRIDE + (if (tangents) ArchMesh.TANGENT_STRIDE else 0) + (if (colours) ArchMesh.COLOUR_STRIDE else 0)
        val n = ArchMesh.HEADER + verts * per + idx * 4
        val b = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
        b.put("ARCM".toByteArray()).putInt(1).putInt((if (tangents) 1 else 0) or (if (colours) 2 else 0)).putInt(verts).putInt(idx)
        floatArrayOf(-0.5f, -1f, -0.1f, 0.5f, 1f, 0.1f).forEach { b.putFloat(it) }
        b.position(ArchMesh.HEADER + verts * per)
        for (i in 0 until idx) b.putInt(i % verts)
        b.position(0)
        return b
    }

    @Test fun meshHeaderAndViews() {
        val m = ArchMesh.parse(mesh(4, 6, tangents = true))
        assertEquals(4, m.vertexCount)
        assertEquals(6, m.indexCount)
        assertEquals(-1f, m.min[1])
        assertEquals(1f, m.max[1])
        assertEquals(64, m.vertices.remaining())
        assertEquals(16, m.tangents!!.remaining())
        assertEquals(24, m.indices.remaining())
        assertEquals(3, m.indices.getInt(12)) // 4th index = 3 % 4
        assertFalse(ArchMesh.parse(mesh(3, 3, tangents = false)).hasTangents)
        val c = ArchMesh.parse(mesh(4, 6, tangents = true, colours = true))
        assertTrue(c.hasColours)
        assertEquals(16, c.colours!!.remaining())
        assertEquals(24, c.indices.remaining())
        assertEquals(3, c.indices.getInt(12))
    }

    @Test fun meshRejectsTruncatedAndForeign() {
        val b = mesh(4, 6, false)
        val short = ByteBuffer.allocate(b.capacity() - 4).order(ByteOrder.LITTLE_ENDIAN).also { it.put(b.array(), 0, it.capacity()); it.position(0) }
        assertFailsWith<IllegalArgumentException> { ArchMesh.parse(short) }
        val foreign = mesh(4, 6, false).also { it.put(0, 'X'.code.toByte()) }
        assertFailsWith<IllegalArgumentException> { ArchMesh.parse(foreign) }
    }

    /** A point (column vector) through projection * modelView, to normalised device x, y. */
    private fun ndc(proj: FloatArray, mv: FloatArray, x: Float, y: Float, z: Float): Pair<Float, Float> {
        val m = FloatArray(16).also { ArchView.mul(it, proj, mv) }
        val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
        val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
        val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
        return cx / cw to cy / cw
    }

    @Test fun wallPlaneIsTrueSizeFromAnyEye() {
        // A 2.4 x 1.35 m picture; a point 0.6 m right of centre on the wall plane must land at
        // 0.6 / 1.2 = 0.5 of the half-width, wherever the viewer stands.
        val proj = FloatArray(16); val mv = FloatArray(16)
        for ((ex, ey) in listOf(0f to 0f, 0.8f to 0.3f, -1.1f to -0.2f)) {
            ArchView.projection(proj, 2.4f, 1.35f, ex, ey, 2.5f, 0.1f, 10f)
            ArchView.modelView(mv, 0f, 0f, 1f, 0f, ex, ey, 2.5f)
            val (x, y) = ndc(proj, mv, 0.6f, 0.3375f, 0f)
            assertEquals(0.5f, x, 1e-4f)
            assertEquals(0.5f, y, 1e-4f)
        }
    }

    @Test fun parallaxMovesTheFrontNotTheWall() {
        // A point 20 cm in front of the wall shifts against the eye's movement; one on it doesn't.
        val proj = FloatArray(16); val mv = FloatArray(16)
        ArchView.projection(proj, 2.4f, 1.35f, 0f, 0f, 2.5f, 0.1f, 10f)
        ArchView.modelView(mv, 0f, 0f, 1f, 0f, 0f, 0f, 2.5f)
        val centred = ndc(proj, mv, 0f, 0f, 0.2f).first
        ArchView.projection(proj, 2.4f, 1.35f, 0.5f, 0f, 2.5f, 0.1f, 10f)
        ArchView.modelView(mv, 0f, 0f, 1f, 0f, 0.5f, 0f, 2.5f)
        val moved = ndc(proj, mv, 0f, 0f, 0.2f).first
        assertEquals(0f, centred, 1e-5f)
        assertTrue(moved < -0.01f, "front point should slide away from the eye: $moved")
    }

    @Test fun yawTurnsAboutTheVertical() {
        val mv = FloatArray(16)
        ArchView.modelView(mv, (Math.PI / 2).toFloat(), 0f, 1f, 0f, 0f, 0f, 0f)
        // +x of the object goes to -z (away) after a quarter turn to the right.
        assertEquals(0f, mv[0], 1e-6f)
        assertEquals(-1f, mv[2], 1e-6f)
    }

    @Test fun realSizeShrinksOnlyWhenItDoesNotFit() {
        assertEquals(1f, ArchView.scale(0.723f, 1.144f, 2.67f, 1.5f, real = true))
        val small = ArchView.scale(0.723f, 1.144f, 1.6f, 0.9f, real = true)
        assertEquals(0.9f * 0.9f / 1.144f, small, 1e-5f)
        // Fit: the Phaistos disc fills 90% of the picture height.
        assertEquals(0.9f * 1.5f / 0.16f, ArchView.scale(0.16f, 0.16f, 2.67f, 1.5f, real = false), 1e-3f)
    }

    private val catalogJson = """
        {"format": "polyorama.artefacts", "version": 1,
         "collections": [{"id": "egypt", "slot": 1, "title": {"en": "Egypt", "ro": "Egipt"}},
                         {"id": "greece", "slot": 2, "title": {"en": "Greece"}},
                         {"id": "china", "slot": 3, "title": {"en": "China"}}],
         "items": [
          {"id": "rosetta", "slot": 1, "collections": ["egypt"], "size_cm": {"w": 75.7, "h": 112.3, "d": 28.4},
           "title": {"en": "The Rosetta Stone", "ro": "Piatra din Rosetta"}, "text": {"en": ["One.", "Two."]},
           "pack": {"path": "packs/rosetta/abc/", "version": "abc",
                    "files": [{"name": "meta.json", "size": 10, "sha256": "${"a".repeat(64)}"},
                              {"name": "lod0.bin", "size": 20, "sha256": "${"b".repeat(64)}"}]}},
          {"id": "phaistos", "slot": 3, "collections": ["greece"], "size_cm": {"w": 16, "h": 16, "d": 2.1},
           "title": {"en": "The Phaistos Disc"}},
          {"id": "bad", "slot": 4, "collections": ["egypt"], "size_cm": {"w": -1, "h": 1, "d": 1}},
          {"id": "dup", "slot": 1, "collections": ["egypt"], "size_cm": {"w": 1, "h": 1, "d": 1}},
          {"id": "evil", "slot": 5, "collections": ["egypt"], "size_cm": {"w": 1, "h": 1, "d": 1},
           "pack": {"path": "../../etc/", "files": [{"name": "meta.json", "size": 1, "sha256": "${"c".repeat(64)}"}]}}
         ]}
    """.trimIndent()

    @Test fun catalogParsesAndDropsBadEntries() {
        val c = ArchCatalog.parse(catalogJson)
        assertEquals(listOf("rosetta", "phaistos", "evil"), c.items.map { it.id }) // bad size and a taken slot dropped
        val r = c.item("rosetta")!!
        assertEquals("Piatra din Rosetta", r.title("ro"))
        assertEquals("The Rosetta Stone", r.title("de")) // falls back to English
        assertEquals(listOf("One.", "Two."), r.text("ro"))
        assertEquals(30L, r.pack!!.bytes)
        assertEquals(null, c.item("evil")!!.pack) // a path leaving the archive is refused
        assertFailsWith<IllegalArgumentException> { ArchCatalog.parse("""{"format": "other", "version": 1}""") }
        assertFailsWith<IllegalArgumentException> { ArchCatalog.parse("""{"format": "polyorama.artefacts", "version": 9}""") }
    }

    @Test fun collectionsFilterTheStripBySlot() {
        val d = Scenes.ARCHEOLOGY
        Artefacts.catalog = ArchCatalog.parse(catalogJson)
        val col = d.settings[d.index("collection")].options
        val egypt = d.normalize(emptyList()).toMutableList().also { it[d.index("collection")] = col.indexOf("k1") }
        assertFalse(Scenes.skipOption(d, "item", "i1", egypt))  // rosetta, in Egypt
        assertTrue(Scenes.skipOption(d, "item", "i3", egypt))   // phaistos, Greece
        assertTrue(Scenes.skipOption(d, "item", "i2", egypt))   // empty slot
        assertFalse(Scenes.skipOption(d, "item", "i3"))         // no collection known: any filled slot
        assertTrue(Scenes.skipOption(d, "collection", "k3"))    // China: nothing in it yet
        assertTrue(Scenes.skipOption(d, "collection", "k9"))    // no such collection
        assertFalse(Scenes.skipOption(d, "collection", "all"))
        assertEquals(listOf("i3"), Artefacts.shown("k2"))
        assertEquals(listOf("i1", "i3", "i5"), Artefacts.shown(Artefacts.ALL))
        assertEquals("rosetta", Artefacts.itemOf("i1")?.id)
        Artefacts.catalog = ArchCatalog.EMPTY
    }

    /** The catalog we publish (tools/archeology/catalog.src.json): complete in both languages. */
    @Test fun publishedCatalogSourceIsComplete() {
        val src = java.io.File("../tools/archeology/catalog.src.json")
        assertTrue(src.isFile, "run from the core module: ${src.absolutePath}")
        // publish.py fills a missing size_cm from the built pack's own dimensions (the source may
        // leave it out); stand in for that here, so only a size the source names is checked as is.
        @Suppress("UNCHECKED_CAST")
        val root = io.github.bogdanr.polyorama.core.mood.MiniJson.obj(src.readText()).toMutableMap()
        root["items"] = (root["items"] as List<*>).map { e ->
            val m = (e as Map<String, Any?>).toMutableMap()
            if (m["size_cm"] == null) m["size_cm"] = mapOf("w" to 10.0, "h" to 10.0, "d" to 10.0)
            m
        }
        val c = ArchCatalog.parse(io.github.bogdanr.polyorama.core.mood.MiniJson.write(root))
        assertTrue(c.items.size >= 4)
        // Every source entry survives the wall's own checks (a bad size or slot would drop it).
        val raw = Regex("\"recipe\"").findAll(src.readText()).count()
        assertEquals(raw, c.items.size, "items dropped by the parser")
        val cols = c.collections.map { it.id }.toSet()
        for (i in c.items) {
            for (lang in listOf("en", "ro")) {
                assertTrue(i.title[lang]?.isNotBlank() == true, "${i.id} title.$lang")
                assertTrue(i.culture[lang]?.isNotBlank() == true, "${i.id} culture.$lang")
                assertTrue(i.museum[lang]?.isNotBlank() == true, "${i.id} museum.$lang")
                assertTrue((i.text[lang]?.size ?: 0) in 1..2, "${i.id} text.$lang: one or two paragraphs")
            }
            assertTrue(i.collections.isNotEmpty() && i.collections.all { it in cols }, "${i.id} collections")
        }
        assertEquals(c.items.size, c.items.map { it.slot }.toSet().size)
    }

    @Test fun turnLimitIsOptionalAndBounded() {
        fun one(extra: String) = ArchCatalog.parse("""{"format":"polyorama.artefacts","version":1,"collections":[],
            "items":[{"id":"aa","slot":1,"size_cm":{"w":1,"h":1,"d":1}$extra}]}""").items.single().turnDeg
        assertEquals(null, one(""))
        assertEquals(70.0, one(""","turn_deg":70"""))
        assertEquals(null, one(""","turn_deg":400"""))
    }

    @Test fun sceneKeyIsAnEffect() {
        val e: Effect = Effect.SceneKey(io.github.bogdanr.polyorama.core.remote.Key.LEFT, 0)
        assertTrue(e is Effect.SceneKey)
    }
}
