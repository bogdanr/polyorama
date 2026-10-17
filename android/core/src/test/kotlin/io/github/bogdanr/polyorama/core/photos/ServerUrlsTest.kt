package io.github.bogdanr.polyorama.core.photos

import io.github.bogdanr.polyorama.core.cluster.SettingsRegistry
import io.github.bogdanr.polyorama.core.cluster.SettingScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Photo gallery plan v3 C1. Fixtures use `immich.example` and documentation addresses only. */
class ServerUrlsTest {
    @Test
    fun settingIsSharedAndEmptyByDefault() {
        val d = SettingsRegistry.byKey("immich_url")!!
        assertEquals(SettingScope.CLUSTER, d.scope)
        assertEquals("", d.default)
        assertEquals("", d.normalize(""))
        assertEquals("", d.normalize("   "))
    }

    @Test
    fun orderedListIsKeptAndCanonical() {
        assertEquals("http://10.0.0.5:2283 https://immich.example",
            ServerUrls.normalize(" HTTP://10.0.0.5:2283/ , https://Immich.Example/api/ "))
        assertEquals("https://immich.example http://10.0.0.5:2283",
            ServerUrls.normalize("https://immich.example http://10.0.0.5:2283"))
        // Duplicates collapse, order of first appearance wins.
        assertEquals("https://immich.example", ServerUrls.normalize("https://immich.example https://immich.example/"))
        assertEquals("https://immich.example/photos", ServerUrls.normalize("https://immich.example/photos/api"))
    }

    @Test
    fun plainHttpOnlyInsideTheHomeNetwork() {
        for (ok in listOf("http://192.168.1.10:2283", "http://10.1.2.3", "http://172.20.0.1:80", "http://169.254.1.1",
            "http://127.0.0.1:2283", "http://nas.local:2283", "http://nas.lan", "http://immich:2283", "http://x.home.arpa"))
            assertTrue(ServerUrls.one(ok) != null, ok)
        for (bad in listOf("http://immich.example", "http://8.8.8.8", "http://172.32.0.1", "http://192.169.0.1"))
            assertNull(ServerUrls.one(bad), bad)
        assertTrue(ServerUrls.one("https://8.8.8.8") != null)
    }

    @Test
    fun rejectsWhatCouldCarryCredentialsOrIsNotAUrl() {
        for (bad in listOf("ftp://immich.example", "immich.example", "https://user:pw@immich.example",
            "https://immich.example/?k=1", "https://immich.example/#x", "https://immich.example:0",
            "https://immich.example:70000", "https://", "https://-bad", "https://immich.example/a b"))
            assertNull(ServerUrls.one(bad), bad)
        assertNull(ServerUrls.normalize("https://immich.example ftp://x"))
        assertNull(ServerUrls.normalize((1..5).joinToString(" ") { "https://h$it.example" }))
        assertNull(SettingsRegistry.byKey("immich_url")!!.normalize("http://immich.example"))
    }

    @Test
    fun parseAndLabel() {
        assertEquals(listOf("http://10.0.0.5:2283", "https://immich.example"),
            ServerUrls.parse("http://10.0.0.5:2283 https://immich.example"))
        assertEquals(emptyList(), ServerUrls.parse(null))
        assertEquals("immich.example", ServerUrls.label("https://immich.example/photos"))
        assertFalse(ServerUrls.isPrivate("immich.example"))
    }
}
