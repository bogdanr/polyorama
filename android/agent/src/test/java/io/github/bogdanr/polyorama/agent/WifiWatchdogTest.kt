package io.github.bogdanr.polyorama.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WifiWatchdogTest {
    // p11, 2026-11-27.
    private val list = """
        Network Id      SSID                         Security type
        0            HouseWifi                        wpa2-psk
        0            HouseWifi                        wpa3-sae
        1            Home Net 5G                      wpa3-sae
    """.trimIndent()

    private val scan = """
            BSSID              Frequency      RSSI           Age(sec)     SSID                                 Flags
          02:00:00:00:00:01       2437        -42            1.903    HouseWifi                         [WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]
          02:00:00:00:00:02       2462        -68            1.772    HouseWifi                         [WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][MFPC]
          02:00:00:00:00:03       5500        -56            1.903    HouseWifi                         [WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]
          aa:bb:cc:dd:ee:ff       2412        -50            1.000    Neighbour Wifi                    [WPA2-PSK-CCMP][ESS]
          aa:bb:cc:dd:ee:01       2412        -60            1.000    Cafe Open
    """.trimIndent()

    @Test fun savedNames() = assertEquals(setOf("HouseWifi", "Home Net 5G"), WifiWatchdog.savedNames(list))

    @Test fun scannedNamesWithSpacesAndNoFlags() {
        val s = WifiWatchdog.scanned(scan)
        assertEquals(5, s.size)
        assertEquals("HouseWifi" to -42, s[0])
        assertEquals("Neighbour Wifi" to -50, s[3])
        assertEquals("Cafe Open" to -60, s[4])
    }

    @Test fun savedInRange() {
        assertTrue(WifiWatchdog.savedInRange(list, scan))
        assertFalse(WifiWatchdog.savedInRange(list, scan.lines().filterNot { "HouseWifi" in it }.joinToString("\n")))
        // Only a far access point of a saved network: nothing to gain.
        val far = "  02:00:00:00:00:01       2437        -85            1.9    HouseWifi   [WPA2-PSK-CCMP][ESS]"
        assertFalse(WifiWatchdog.savedInRange(list, far))
    }

    // p3, 2026-12-22: another app in front hides the name, the wall still has its address.
    @Test fun aHiddenNameIsNotOffline() {
        assertTrue(WifiWatchdog.online(null, wifiIp = true))
        assertTrue(WifiWatchdog.online("HouseWifi", wifiIp = false))
        assertFalse(WifiWatchdog.online(null, wifiIp = false))
    }

    @Test fun backOff() {
        assertEquals(3 * 60_000L, WifiWatchdog.waitMs(0))
        assertEquals(6 * 60_000L, WifiWatchdog.waitMs(1))
        assertEquals(12 * 60_000L, WifiWatchdog.waitMs(2))
        assertEquals(24 * 60_000L, WifiWatchdog.waitMs(3))
        assertEquals(30 * 60_000L, WifiWatchdog.waitMs(4))
        assertEquals(30 * 60_000L, WifiWatchdog.waitMs(40))
    }

    @Test fun restartOnlyWhenItCanHelp() {
        val m = 60_000L
        assertTrue(WifiWatchdog.shouldRestart(3 * m, 0, savedInRange = true, wifiOn = true, joining = false))
        assertFalse(WifiWatchdog.shouldRestart(2 * m, 0, savedInRange = true, wifiOn = true, joining = false))
        assertFalse(WifiWatchdog.shouldRestart(5 * m, 1, savedInRange = true, wifiOn = true, joining = false))
        assertFalse(WifiWatchdog.shouldRestart(9 * m, 0, savedInRange = false, wifiOn = true, joining = false))
        assertFalse(WifiWatchdog.shouldRestart(9 * m, 0, savedInRange = true, wifiOn = false, joining = false))
        assertFalse(WifiWatchdog.shouldRestart(9 * m, 0, savedInRange = true, wifiOn = true, joining = true))
    }
}
