package io.github.bogdanr.polyorama.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WifiJoinTest {
    // `cmd wifi list-networks` as p7 printed it (2026-11-14), plus a name with spaces.
    private val list = """
        Network Id      SSID                         Security type
        0            DIGI-4GIY                        wpa2-psk
        0            DIGI-4GIY                        wpa3-sae^
        1            HouseWifi                        wpa3-sae
        2            VM8981648                        wpa2-psk
        2            VM8981648                        wpa3-sae^
        3            Home Net 5G                      wpa3-sae
    """.trimIndent()

    private val wpa2OnlyAp = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"
    private val transitionAp = "[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][MFPC]"
    private val wpa3OnlyAp = "[RSN-SAE-CCMP][ESS][MFPR]"

    @Test fun savedTypesPerName() {
        assertEquals(listOf("wpa3-sae"), WifiJoin.savedTypes(list, "HouseWifi"))
        assertEquals(listOf("wpa2-psk", "wpa3-sae"), WifiJoin.savedTypes(list, "DIGI-4GIY"))
        assertEquals(listOf("wpa3-sae"), WifiJoin.savedTypes(list, "Home Net 5G"))
        assertEquals(emptyList(), WifiJoin.savedTypes(list, "Radu"))
    }

    @Test fun wpa2OnlyAccessPoints() {
        assertTrue(WifiJoin.wpa2Only(wpa2OnlyAp))
        assertFalse(WifiJoin.wpa2Only(transitionAp))
        assertFalse(WifiJoin.wpa2Only(wpa3OnlyAp))
    }

    @Test fun resaveOnlyWhenItGainsSomething() {
        // p7: WPA3-only entry, a WPA2-only access point in range -> save as WPA2.
        assertTrue(WifiJoin.needsWpa2(listOf("wpa3-sae"), listOf(transitionAp, wpa2OnlyAp)))
        // Every access point offers WPA3: the WPA3 entry reaches them all.
        assertFalse(WifiJoin.needsWpa2(listOf("wpa3-sae"), listOf(transitionAp, wpa3OnlyAp)))
        // Already saved as WPA2 (p3 after its fix).
        assertFalse(WifiJoin.needsWpa2(listOf("wpa2-psk", "wpa3-sae"), listOf(wpa2OnlyAp)))
        // Not saved: nothing to re-save.
        assertFalse(WifiJoin.needsWpa2(emptyList(), listOf(wpa2OnlyAp)))
    }

    // `cmd wifi list-networks` as p8 (Android 11) printed it, 2026-11-15: plain wpa2 / wpa3.
    @Test fun savedTypesOnAndroid11() {
        val r = """
            Network Id      SSID                         Security type
            0            Shop 2.4G                        wpa2
            2            HouseWifi                        wpa3
        """.trimIndent()
        assertEquals(listOf("wpa3"), WifiJoin.savedTypes(r, "HouseWifi"))
        assertTrue(WifiJoin.needsWpa2(WifiJoin.savedTypes(r, "HouseWifi"), listOf(transitionAp, wpa2OnlyAp)))
        // After the fix: a second saved network beside the WPA3 one, nothing more to do.
        assertFalse(WifiJoin.needsWpa2(WifiJoin.savedTypes(r + "\n3            HouseWifi                        wpa2", "HouseWifi"), listOf(wpa2OnlyAp)))
        assertFalse(WifiJoin.needsWpa2(WifiJoin.savedTypes(r, "Shop 2.4G"), listOf(wpa2OnlyAp)))
    }

    @Test fun onlyWithAStrongWpa2AccessPoint() {
        fun ap(caps: String, level: Int, ssid: String = "HouseWifi") = WifiJoin.Ap(ssid, caps, level)
        assertTrue(WifiJoin.strongWpa2(listOf(ap(transitionAp, -80), ap(wpa2OnlyAp, -56))))
        assertTrue(WifiJoin.strongWpa2(listOf(ap(transitionAp, -45), ap(wpa2OnlyAp, -87)))) // joins the WPA2/WPA3 one as WPA2
        assertFalse(WifiJoin.strongWpa2(listOf(ap(wpa2OnlyAp, -72), ap(wpa3OnlyAp, -40))))
        assertFalse(WifiJoin.strongWpa2(emptyList()))
    }

    @Test fun whichNamesToCheck() {
        fun ap(ssid: String, caps: String, level: Int) = WifiJoin.Ap(ssid, caps, level)
        val aps = listOf(ap("Far", wpa2OnlyAp, -80), ap("HouseWifi", transitionAp, -75), ap("HouseWifi", wpa2OnlyAp, -55),
            ap("New", transitionAp, -40), ap("Guest", wpa2OnlyAp, -60))
        // Connected: only that name, and only if one of its access points is WPA2-only.
        assertEquals(listOf("HouseWifi"), WifiJoin.wpa3OnlyCandidates(aps, "HouseWifi"))
        assertEquals(emptyList(), WifiJoin.wpa3OnlyCandidates(aps, "New"))
        // No connection (p8 in the projector room): every name with a WPA2-only access point, strongest first.
        assertEquals(listOf("HouseWifi", "Guest", "Far"), WifiJoin.wpa3OnlyCandidates(aps, null))
    }

    @Test fun passphraseFromTheStore() {
        val store = """
            <Network>
            <WifiConfiguration>
            <string name="ConfigKey">&quot;Other&quot;WPA_PSK</string>
            <string name="PreSharedKey">&quot;not-this-one&quot;</string>
            </WifiConfiguration>
            </Network>
            <Network>
            <WifiConfiguration>
            <string name="ConfigKey">&quot;A &amp; B&quot;SAE</string>
            <string name="SSID">&quot;A &amp; B&quot;</string>
            <string name="PreSharedKey">&quot;p&amp;w&quot;d&lt;x&gt;&apos;y&#233;&quot;</string>
            </WifiConfiguration>
            </Network>
            <Network>
            <WifiConfiguration>
            <string name="ConfigKey">&quot;Hex&quot;SAE</string>
            <string name="PreSharedKey">0123abcd</string>
            </WifiConfiguration>
            </Network>
        """.trimIndent()
        assertEquals("p&w\"d<x>'yé", WifiJoin.savedPassphrase(store, "A & B"))
        assertNull(WifiJoin.savedPassphrase(store, "Other"))   // only the WPA3 entry is read
        assertNull(WifiJoin.savedPassphrase(store, "Hex"))     // not a quoted passphrase
        assertNull(WifiJoin.savedPassphrase(store, "Missing"))
    }
}
