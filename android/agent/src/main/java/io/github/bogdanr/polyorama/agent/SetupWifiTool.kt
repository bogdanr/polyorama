package io.github.bogdanr.polyorama.agent

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.os.Looper

/**
 * [SetupHotspot]'s network under our own name: only the system may choose it, so this runs beside the agent as the system
 * user (`app_process`). The name and the password come as two lines on its input (never on a command line); it answers
 * `sw up` or `sw failed …`. The end of its input, also when the agent dies, takes the network down.
 */
@SuppressLint("NewApi", "PrivateApi", "BlockedPrivateApi", "DiscouragedPrivateApi")
object SetupWifiTool {
    @JvmStatic fun main(args: Array<String>) {
        fun say(s: String) { println("sw $s"); System.out.flush() }
        try {
            val name = readLine().orEmpty()
            val pass = readLine().orEmpty()
            Looper.prepareMainLooper()
            val at = Class.forName("android.app.ActivityThread")
            val ctx = at.getMethod("getSystemContext").invoke(at.getMethod("systemMain").invoke(null)) as Context
            val wm = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val b = Class.forName("android.net.wifi.SoftApConfiguration\$Builder")
            val o = b.getConstructor().newInstance()
            b.getMethod("setSsid", String::class.java).invoke(o, name)
            b.getMethod("setPassphrase", String::class.java, Int::class.javaPrimitiveType).invoke(o, pass, SoftApConfiguration.SECURITY_TYPE_WPA2_PSK)
            b.getMethod("setBand", Int::class.javaPrimitiveType).invoke(o, 1) // 2.4 GHz: every phone has it
            runCatching { b.getMethod("setAutoShutdownEnabled", Boolean::class.javaPrimitiveType).invoke(o, false) }
            val c = b.getMethod("build").invoke(o) as SoftApConfiguration
            val ok = WifiManager::class.java.getMethod("startTetheredHotspot", SoftApConfiguration::class.java).invoke(wm, c) as Boolean
            say(if (ok) "up" else "failed refused")
            if (ok) {
                while (readLine() != null) { /* until the agent lets go */ }
                WifiManager::class.java.getMethod("stopSoftAp").invoke(wm)
                Thread.sleep(300)
            }
        } catch (t: Throwable) { say("failed ${t.cause ?: t}") }
        Runtime.getRuntime().halt(0)
    }
}
