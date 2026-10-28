package io.github.bogdanr.polyorama.core

import io.github.bogdanr.polyorama.core.scene.Events
import io.github.bogdanr.polyorama.core.scene.varmints.Habitat
import io.github.bogdanr.polyorama.core.scene.varmints.Varmints
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSchedule
import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSprites
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * City Varmints v2: dumps what the wall would draw, so the scene can be judged **before** a
 * projector is free. The schedule is the real one ([VarmintsSchedule]) and the sprites are the
 * shipped ones; only the compositing is done on the host, by
 * `android/tools/varmints/preview_wall.py`, which reads this CSV and the same `index.txt`.
 *
 * The dump is a side effect of a test, so the numbers can never drift from what the wall shows:
 * the sprite's on-wall pixel width is computed here, from the same `width_m` the renderer uses.
 */
class VarmintsWallPreviewTest {

    private val assets = File("../agent/src/main/assets/varmints")

    @Test
    fun dumpsTheWallForTheHostPreview() {
        val dir = File(System.getenv("HY300_SHEET_DIR") ?: "/mnt/nvme0n1p6/hy300/tmp/varmints")
        dir.mkdirs()
        val sprites = VarmintsSprites.parse(File(assets, "index.txt").readText())
        assertTrue(sprites.isNotEmpty(), "no sprites to preview")

        val allowed = VarmintsSprites.withArt(
            Varmints.allowed(Varmints.creepCap("nightmare"), spiders = true), sprites,
        )
        assertTrue(allowed.isNotEmpty(), "no allowed species has art")

        val out = File(dir, "preview.csv")
        var rows = 0
        var lampRows = 0
        var firstLampS = -1.0
        out.printWriter().use { w ->
            w.println("t,x,y,wpx,flip,alpha,thread,dist,lamp,species")

            fun dump(t: Double) {
                for (a in VarmintsSchedule.appearances(
                    seed = 7L, tS = t, worldW = Varmints.WALL_W,
                    density = "normal", allowed = allowed, sizeMul = 1.0, lampOn = true,
                )) {
                    val art = VarmintsSprites.forSpecies(sprites, a.sp.id) ?: continue
                    // The sprite's real width in metres, scaled by this appearance's size
                    // relative to the species' nominal size: exactly what VarmintsDraw does.
                    val wpx = art.widthM * Varmints.PX_PER_M * (a.size / a.sp.sizePx)
                    w.println(
                        "%.2f,%.2f,%.2f,%.2f,%.0f,%.3f,%.2f,%.3f,%.3f,%s".format(
                            t, a.x, a.y, wpx, a.flip, a.alpha, a.thread, a.dist, a.lamp, a.sp.id,
                        ),
                    )
                    rows++
                    if (a.lamp > 0.5) {
                        lampRows++
                        if (firstLampS < 0) firstLampS = t
                    }
                }
            }

            // A normal minute, for the ordinary look of the scene.
            var t = 0.0
            while (t <= 60.0) {
                dump(t)
                t += 0.25
            }

            // The lamp giant is a 9 s window inside a 420 s slot (2 % duty), so sampling would
            // miss it by luck. Ask Events where the first one is, then dump that window.
            val lamp = Events.between(
                seed = 7L, kind = VarmintsSchedule.KIND_LAMP,
                everyS = VarmintsSchedule.lampEveryS("normal"), fromS = 0.0, toS = 7200.0,
            ).firstOrNull()
            if (lamp != null) {
                var u = lamp.startS - 1.0
                while (u <= lamp.startS + 11.0) {
                    dump(u)
                    u += 0.25
                }
            }
        }
        println("varmints: wall preview -> ${out.path} ($rows rows, ${allowed.size} species)")
        println("varmints: first lamp giant at ${firstLampS}s ($lampRows rows)")
        assertTrue(rows > 0, "the schedule drew nothing in 60 s")
        // The lamp giant is a wall/air creature seen huge; a floor-only roster cannot show it.
        // Once a wall or flying species ships, this must fire or the signature effect is dead.
        if (allowed.any { it.habitat != Habitat.FLOOR }) {
            assertTrue(lampRows > 0, "the lamp giant never fired: the signature effect is dead")
        } else {
            println("varmints: no wall/air species shipped yet, so no lamp giant (expected)")
        }
    }
}
