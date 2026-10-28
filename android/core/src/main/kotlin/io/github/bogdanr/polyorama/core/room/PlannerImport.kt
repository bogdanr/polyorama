package io.github.bogdanr.polyorama.core.room

/**
 * "Apply to my room" from the Planner (plan overlaps-objects L2/L3): one edit that sets the Easy
 * spots of the listed units and seeds Advanced features on their pictures.
 *
 * [spots]: lines `<unit> <surface> <row> <col> <rotation>`. Each listed unit gets that spot,
 * pinned (kind and rotation), because the Planner chose it on purpose; units not listed keep theirs.
 *
 * [features]: lines `<anchor unit> <role> <x> <y> <w> <h> [label…]`, the rectangle in fractions
 * (0..1) of the anchor's picture, from its top-left. Each becomes a flat surface feature. Earlier
 * Planner seeds (label starting with [SEED]) are replaced; hand-made features are kept.
 */
object PlannerImport {
    const val SEED = "[P] "

    class Bad(msg: String) : IllegalArgumentException(msg)

    fun apply(room: Room, units: List<String>, spots: String?, features: String?): Room {
        var out = room
        for (l in spots.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val f = l.split(' ').filter { it.isNotEmpty() }
            if (f.size < 5) throw Bad("spots: '<unit> <surface> <row> <col> <rotation>' per line")
            val u = f[0].takeIf { it in units } ?: throw Bad("spots: ${f[0]} is not a member")
            val s = Surface.byId(f[1]) ?: throw Bad("spots: surface left|front|right|back|ceiling|floor")
            val rot = f[4].toIntOrNull()?.takeIf { it in Room.ROTATIONS } ?: throw Bad("spots: rotation 0|90|270")
            out = out.with(Spot(u, s, f[2].toIntOrNull()?.coerceIn(0, Room.MAX) ?: 0, f[3].toIntOrNull()?.coerceIn(0, Room.MAX) ?: 0, rot, pinKind = true, pinRotation = true, widthCm = out.spot(u)?.widthCm ?: 0, bottomCm = out.spot(u)?.bottomCm ?: 0))
        }
        out = Arrange.normalize(out)
        if (features == null) return out
        // Replace the previous Planner seeds.
        var m = out.mapping
        for (f in m.features.filter { it.label.startsWith(SEED.trim()) }) m = m.without(f.id)
        out = out.copy(mapping = m)
        val g = Geometry(out)
        for (l in features.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
            val f = l.split(' ').filter { it.isNotEmpty() }
            if (f.size < 6) throw Bad("features: '<unit> <role> <x> <y> <w> <h> [label]' per line")
            val t = g.tiles.firstOrNull { it.spot.unitId == f[0] } ?: throw Bad("features: ${f[0]} has no picture")
            val role = Role.byId(f[1]) ?: throw Bad("features: role continue|black|dim|outline")
            val n = f.subList(2, 6).map { it.toDoubleOrNull()?.takeIf { v -> v.isFinite() } ?: throw Bad("features: numbers") }
            val pw = t.onSurface.w; val ph = t.onSurface.h
            val x = n[0].coerceIn(0.0, 1.0) * pw; val y = n[1].coerceIn(0.0, 1.0) * ph
            val w = (n[2].coerceIn(0.0, 1.0) * pw).coerceAtLeast(Advanced.MIN); val h = (n[3].coerceIn(0.0, 1.0) * ph).coerceAtLeast(Advanced.MIN)
            val (r1, feat) = Advanced.addFeature(out, g, Shape.SURFACE, t.spot.unitId, Pt(x + w / 2, y + h / 2))
            var r = Advanced.placeFeature(r1, feat.id, x, y, w, h)
            if (role != Role.CONTINUE) r = Advanced.setRole(r, feat.id, "face", role)
            out = Advanced.setLabel(r, feat.id, SEED + f.drop(6).joinToString(" ").ifEmpty { "Planner" })
        }
        return out
    }
}
