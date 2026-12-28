package io.github.bogdanr.polyorama.remote

import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The room switcher against small HTTP walls on 127.0.0.x: a home with two rooms (Living 1+2, Bedroom 3) and a
 * neighbour's home (4) on the same network, whose room has the same id, as every home's first room does.
 */
class RoomSwitchTest {
    private class Wall(val n: Int, var home: String, @Volatile var room: String) {
        val base get() = "http://127.0.0.$n:$PORT"
        val asked = CopyOnWriteArrayList<String>()
        @Volatile var slowMs = 0L
        var server: ServerSocket? = null
        val on get() = server != null
    }

    private val walls = listOf(Wall(1, "home", "main"), Wall(2, "home", "main"), Wall(3, "home", "bed"), Wall(4, "neighbour", "main"))
    private val names = mapOf("main" to "Living room", "bed" to "Bedroom", "empty" to "Attic")
    private fun wall(n: Int) = walls[n - 1]

    private fun info(w: Wall) = JSONObject().put("version", "x").put("cluster_id", w.home).put("room", w.room).put("room_name", names[w.room])
        .put("rooms", JSONArray(names.map { JSONObject().put("id", it.key).put("name", it.value) }))
        .put("members", JSONArray(walls.filter { it.home == w.home }.map {
            JSONObject().put("unit_id", "u${it.n}").put("wall", it.n - 1).put("room", it.room).put("addr", "127.0.0.${it.n}").put("online", it.on)
        }))

    private fun room(w: Wall) = JSONObject().put("unit", "u${w.n}").put("target", w.n - 1)
        .put("units", JSONArray(walls.filter { it.home == w.home && it.room == w.room }.map {
            JSONObject().put("unit", "u${it.n}").put("wall", it.n - 1).put("online", it.on)
        }))

    private fun answer(w: Wall, method: String, path: String): JSONObject {
        w.asked += "$method $path"
        return when (path) {
            "/api/info" -> info(w)
            "/api/remote/room" -> room(w).also { if (w.slowMs > 0) Thread.sleep(w.slowMs) }
            "/api/catalog" -> JSONObject().put("items", JSONArray()).put("of", w.room)
            else -> JSONObject().put("ok", true)
        }
    }

    private fun start(w: Wall) {
        val s = ServerSocket(PORT, 50, InetAddress.getByName("127.0.0.${w.n}")).also { w.server = it }
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: java.io.IOException) { break }
                thread(isDaemon = true) {
                    try {
                        c.use {
                            val r = it.getInputStream().bufferedReader()
                            val (method, target) = (r.readLine() ?: return@use).split(' ')
                            while (true) { val h = r.readLine(); if (h.isNullOrEmpty()) break; if (h.startsWith("Authorization")) w.asked += "token $target" }
                            val b = answer(w, method, target.substringBefore('?')).toString().toByteArray()
                            it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b)
                        }
                    } catch (_: java.io.IOException) { /* the phone hung up */ }
                }
            }
        }
    }

    private fun stop(w: Wall) { w.server?.close(); w.server = null }

    private fun <R> ui(f: () -> R): R = android.os.Handler.MAIN.submit(Callable { f() }).get()

    private fun until(what: String, ms: Long = 9000, f: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ui(f)) { check(System.currentTimeMillis() < end) { "never: $what (base ${Net.base}, room ${Net.room}, alts ${Net.alts})" }; Thread.sleep(20) }
    }

    private fun units() = RoomModel.units().map { it.str("unit") }

    @BeforeTest fun open() {
        walls.forEach { start(it) }
        Net.keepDir = java.nio.file.Files.createTempDirectory("rooms").toFile()
        ui { Net.startOver(wall(1).base); RoomModel.forget(); RoomModel.start() }
        until("the living room") { units() == listOf("u1", "u2") && Net.room == "main" && RoomModel.catalog != null }
    }

    @AfterTest fun close() { ui { RoomModel.stop() }; walls.forEach { stop(it) }; Net.keepDir?.deleteRecursively() }

    @Test fun switchesThereAndBack() {
        assertEquals(listOf("Living room", "Bedroom"), RoomModel.rooms.map { it.name }, "a room without projectors is not offered")
        assertTrue(ui { RoomModel.switchRoom("bed") })
        assertEquals("Bedroom", RoomModel.roomName)
        until("the bedroom") { units() == listOf("u3") && RoomModel.catalog?.str("of") == "bed" }
        assertEquals(listOf(wall(3).base), Net.bases())
        assertTrue(ui { RoomModel.switchRoom("main") })
        until("the living room again") { units() == listOf("u1", "u2") && RoomModel.catalog?.str("of") == "main" }
        assertFalse(ui { RoomModel.switchRoom("main") }, "already there")
        assertFalse(ui { RoomModel.switchRoom("empty") })
        assertTrue(walls.all { w -> w.asked.none { it.startsWith("POST") } }, "switching changes nothing on a wall")
    }

    @Test fun aLateAnswerFromTheRoomJustLeftIsDropped() {
        wall(1).slowMs = 700
        val before = wall(1).asked.size
        ui { RoomModel.refresh() }
        until("a question on the way") { wall(1).asked.drop(before).any { it.endsWith("/room") } }
        ui { RoomModel.switchRoom("bed") }
        until("the bedroom") { units() == listOf("u3") }
        val end = System.currentTimeMillis() + 1200
        while (System.currentTimeMillis() < end) { assertEquals(listOf("u3"), ui { units() }); Thread.sleep(20) }
        assertEquals(wall(3).base, Net.base)
    }

    @Test fun failsOverInsideTheRoomOnly() {
        stop(wall(1))
        until("the room's other wall") { Net.base == wall(2).base && RoomModel.connected }
        stop(wall(2))
        until("not connected") { !RoomModel.connected }
        Thread.sleep(5100) // one scan per 5 s at most
        Net.discover()
        assertTrue(wall(3).base !in Net.bases() && wall(4).base !in Net.bases(), "${Net.bases()}")
        assertEquals("main", Net.room)
        assertTrue(ui { RoomModel.switchRoom("bed") }, "another room can still be chosen")
        until("the bedroom") { units() == listOf("u3") }
    }

    @Test fun theScanFindsTheRoomsWallAtANewAddress() {
        ui { RoomModel.stop() }
        Net.restore("http://127.0.0.77:$PORT", emptyList(), "home", "main")
        Thread.sleep(5100)
        assertTrue(Net.discover())
        assertEquals(setOf(wall(1).base, wall(2).base), Net.alts.toSet())
    }

    @Test fun anOfflineRoomNeverShowsTheOtherRoomsCopy() {
        until("the living room's copy") { wall(1).asked.count { it == "GET /api/catalog" } > 1 }
        ui { RoomModel.switchRoom("bed") }
        until("the bedroom's copy") { RoomModel.catalog?.str("of") == "bed" && Net.keptJson("/api/remote/room") != null }
        walls.forEach { stop(it) }
        assertEquals(listOf("u3"), RoomModel.keptUnits().map { it.str("unit") })
        ui { RoomModel.stop(); RoomModel.switchRoom("main"); RoomModel.start() }
        until("not connected") { !RoomModel.connected }
        assertEquals("main", RoomModel.catalog?.str("of"))
        assertEquals(listOf("u1", "u2"), RoomModel.keptUnits().map { it.str("unit") })
    }

    @Test fun staysInTheRoomWhenItsWallMovesAway() {
        wall(1).room = "bed"
        ui { RoomModel.refreshRooms() }
        until("the wall that stayed") { Net.base == wall(2).base && units() == listOf("u2") }
        assertEquals("main", Net.room)
    }

    @Test fun followsTheWallWhenTheRoomIsGone() {
        ui { RoomModel.switchRoom("bed") }
        until("the bedroom") { units() == listOf("u3") }
        wall(3).room = "main"
        ui { RoomModel.refreshRooms() }
        until("the living room, with it") { Net.room == "main" && units() == listOf("u1", "u2", "u3") && RoomModel.roomName == "Living room" }
    }

    @Test fun aPairedPhoneAsksForACodeWithoutItsToken() {
        Net.token = "pol_old"
        val done = java.util.concurrent.CountDownLatch(2)
        Net.postAt(wall(1).base, "/api/pair/start", asPhone = false) { _, _ -> done.countDown() }
        Net.postAt(wall(1).base, "/api/identify") { _, _ -> done.countDown() }
        assertTrue(done.await(5, java.util.concurrent.TimeUnit.SECONDS))
        Net.token = ""
        assertTrue("POST /api/pair/start" in wall(1).asked && "token /api/pair/start" !in wall(1).asked)
        assertTrue("token /api/identify" in wall(1).asked, "everything else is still sent as this phone")
    }

    private companion object { const val PORT = 18437 }
}
