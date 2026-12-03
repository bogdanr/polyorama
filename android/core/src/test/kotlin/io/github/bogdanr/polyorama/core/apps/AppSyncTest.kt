package io.github.bogdanr.polyorama.core.apps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppSyncTest {
    private fun offer(unit: String, vc: Long, cert: String = "A", abi: String = "armeabi-v7a", minSdk: Int = 21, parts: List<String> = listOf("base")) =
        AppSync.Offer(unit, vc, "v$vc", cert, abi, minSdk, parts)

    @Test fun rooms() {
        assertTrue(AppSync.wantedIn("*", "main"))
        assertTrue(AppSync.wantedIn("bed, main", "main"))
        assertFalse(AppSync.wantedIn("bed", "main"))
        assertFalse(AppSync.wantedIn(null, "main"))
        assertFalse(AppSync.wantedIn("", "main"))
        assertEquals("*", AppSync.encodeRooms(emptyList()))
        assertEquals("bed,main", AppSync.encodeRooms(listOf("main", " bed", "main")))
    }

    @Test fun names() {
        assertTrue(AppSync.packageOk("com.plexapp.android"))
        assertFalse(AppSync.packageOk("plex"))
        assertFalse(AppSync.packageOk("com.x; rm -rf /"))
        assertTrue(AppSync.partOk("config.armeabi_v7a"))
        assertFalse(AppSync.partOk("../base"))
        assertFalse(AppSync.partOk("a/b"))
    }

    @Test fun missingTakesNewestThatRunsHere() {
        val o = listOf(offer("p5", 10), offer("p7", 12), offer("p8", 14, abi = "arm64-v8a"), offer("p9", 13, minSdk = 33))
        assertEquals("p7", AppSync.pick(null, o, "armeabi-v7a", 30)?.unit)
    }

    @Test fun updateOnlyNewerAndSameSigner() {
        val local = AppSync.Local(12, "A")
        assertNull(AppSync.pick(local, listOf(offer("p5", 12), offer("p7", 11)), "armeabi-v7a", 30))
        assertNull(AppSync.pick(local, listOf(offer("p5", 20, cert = "B")), "armeabi-v7a", 30))
        assertEquals("p5", AppSync.pick(local, listOf(offer("p5", 13)), "armeabi-v7a", 30)?.unit)
    }

    @Test fun tiesPickTheSameSource() {
        assertEquals("a", AppSync.pick(null, listOf(offer("b", 5), offer("a", 5)), "armeabi-v7a", 30)?.unit)
    }

    @Test fun noBaseNoCopy() {
        assertNull(AppSync.pick(null, listOf(offer("p5", 5, parts = listOf("config.xhdpi"))), "armeabi-v7a", 30))
    }

    @Test fun neverWhilePlaying() {
        assertFalse(AppSync.mayInstall(lampOff = true, playing = true, idleMs = 0, foreground = null, pkg = "x.y"))
        assertFalse(AppSync.mayInstall(lampOff = false, playing = false, idleMs = 60_000, foreground = null, pkg = "x.y"))
        assertTrue(AppSync.mayInstall(lampOff = false, playing = false, idleMs = AppSync.IDLE_MS, foreground = null, pkg = "x.y"))
        assertTrue(AppSync.mayInstall(lampOff = true, playing = false, idleMs = 0, foreground = null, pkg = "x.y"))
        assertFalse(AppSync.mayInstall(lampOff = true, playing = false, idleMs = 0, foreground = "x.y", pkg = "x.y"))
    }

    @Test fun rowSharedFirstThenOwn() {
        val names = mapOf("a.plex" to "Plex", "a.tube" to "YouTube", "b.files" to "Files", "b.web" to "Browser")
        val row = AppSync.row(listOf("a.tube", "a.plex", "a.missing"), listOf("b.web", "a.plex", "b.gone", "b.files", "b.web")) { names[it] }
        // Shared by name, own in the order added; an app that is not installed is left out, none is listed twice.
        assertEquals(listOf("a.plex", "a.tube", "b.web", "b.files"), row.map { it.pkg })
        assertEquals(listOf(true, true, false, false), row.map { it.shared })
        assertEquals("Plex", row[0].label)
        assertTrue(AppSync.row(emptyList(), emptyList()) { it }.isEmpty())
    }
}
