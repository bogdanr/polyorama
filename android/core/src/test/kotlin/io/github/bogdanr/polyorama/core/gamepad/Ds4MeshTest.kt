package io.github.bogdanr.polyorama.core.gamepad

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Ds4MeshTest {
    private val mesh = Ds4Mesh(File("../agent/src/main/assets/models/ds4.mesh").readBytes())

    @Test
    fun everyPartIsThereWhereADs4HasIt() {
        for (r in Ds4Mesh.Role.entries - Ds4Mesh.Role.OTHER) assertTrue(mesh.parts.any { it.role == r }, "no $r")
        val shell = mesh.part(Ds4Mesh.Role.SHELL_TOP)
        assertEquals(2f, shell.max[0] - shell.min[0], 0.05f)
        // left things on the left, the face buttons on the right, sticks out of the face, triggers forward
        assertTrue(mesh.part(Ds4Mesh.Role.STICK_L).centre(0) < -0.2f && mesh.part(Ds4Mesh.Role.STICK_R).centre(0) > 0.2f)
        assertTrue(mesh.part(Ds4Mesh.Role.LEFT).centre(0) < mesh.part(Ds4Mesh.Role.RIGHT).centre(0))
        assertTrue(mesh.part(Ds4Mesh.Role.UP).centre(2) < mesh.part(Ds4Mesh.Role.DOWN).centre(2))
        assertTrue(mesh.part(Ds4Mesh.Role.TRIANGLE).centre(2) < mesh.part(Ds4Mesh.Role.CROSS).centre(2))
        assertTrue(mesh.part(Ds4Mesh.Role.SQUARE).centre(0) < mesh.part(Ds4Mesh.Role.CIRCLE).centre(0))
        assertTrue(mesh.part(Ds4Mesh.Role.L2).centre(2) < -0.3f && mesh.part(Ds4Mesh.Role.L2).centre(0) < 0f)
        assertTrue(mesh.part(Ds4Mesh.Role.STICK_L).max[1] > shell.centre(1))
        // every button the report knows lights somewhere: a part or a spot on the shell
        val lit = mesh.parts.mapNotNull { it.role.button }.toSet() + Ds4Mesh.SPOTS.map { it.button }
        for (b in Ds4Report.Button.entries) assertTrue(b in lit, "$b never lights")
    }

    @Test
    fun indicesStayInsideTheirPart() {
        for (p in mesh.parts) for (i in p.idx) assertTrue((i.toInt() and 0xFFFF) < p.pos.size / 3)
    }

    @Test
    fun sticksLeanTheWayTheyArePushedAndTriggersSwingBack() {
        val m = FloatArray(12); val top = FloatArray(3)
        val s = mesh.part(Ds4Mesh.Role.STICK_R)
        val cap = floatArrayOf(s.centre(0), s.max[1], s.centre(2))
        mesh.stickMatrix(true, 1f, 0f, false, m); Ds4Mesh.apply(m, cap, 0, top, 0)
        assertTrue(top[0] > cap[0] + 0.02f)
        mesh.stickMatrix(true, 0f, 1f, false, m); Ds4Mesh.apply(m, cap, 0, top, 0)
        assertTrue(top[2] > cap[2] + 0.02f)
        mesh.stickMatrix(true, 0f, 0f, true, m); Ds4Mesh.apply(m, cap, 0, top, 0)
        assertTrue(top[1] < cap[1])
        val t = mesh.part(Ds4Mesh.Role.L2)
        val tip = floatArrayOf(t.centre(0), t.min[1], t.min[2])
        mesh.triggerMatrix(false, 1f, m); Ds4Mesh.apply(m, tip, 0, top, 0)
        assertTrue(top[2] > tip[2] + 0.03f, "tip ${tip[2]} -> ${top[2]}")
    }

    @Test
    fun theCameraSeesTheFaceFromTheSeat() {
        val c = PadCamera()
        assertTrue(c.facing(0f, 1f, 0f) > 0.5f)
        val a = FloatArray(2); val b = FloatArray(2)
        c.project(-0.9f, 0f, 0f, a); c.project(0.9f, 0f, 0f, b)
        assertTrue(a[0] < c.cx && b[0] > c.cx && abs((c.cx - a[0]) - (b[0] - c.cx)) < 2f)
        // the far edge is higher on the wall than the grips
        c.project(0f, 0f, -0.4f, a); c.project(0f, 0f, 0.8f, b)
        assertTrue(a[1] < b[1])
        // upside down the face turns away
        c.pose(floatArrayOf(1f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, -1f))
        assertTrue(c.facing(0f, 1f, 0f) < -0.5f)
    }
}
