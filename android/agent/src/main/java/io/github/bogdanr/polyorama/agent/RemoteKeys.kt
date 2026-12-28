package io.github.bogdanr.polyorama.agent

import io.github.bogdanr.polyorama.core.catalog.Catalog
import kotlin.concurrent.thread

/**
 * The two focus buttons of the makers' Bluetooth remote on a projector without a focus motor (owner 2026-12-28). There
 * the firmware opens its file manager and its own settings with them, in the window manager, before any app or our key
 * filter sees them. So with root the remote's key layout names them as two plain keys, and [gamepad.PadKeys] opens
 * Learn and the gallery with those, over any app.
 *
 * A Magisk module does it from the next boot on; a mount does it now, for a remote that connects from now on. Only the
 * lines that say EXPLORER and SETTINGS change, and only in this remote's own layout. A projector with a motor keeps its
 * focus buttons. Undo: remove [MODULE], reboot.
 */
object RemoteKeys {
    /** What the layout calls them, and what each opens. */
    private const val FILES_KEY = "PROG_YELLOW"
    private const val SETTINGS_KEY = "PROG_BLUE"
    private val OPENS = mapOf(android.view.KeyEvent.KEYCODE_PROG_YELLOW to Catalog.LEARN, android.view.KeyEvent.KEYCODE_PROG_BLUE to "gallery")

    private const val LAYOUT = "/system/usr/keylayout/Vendor_1d5a_Product_c081.kl"
    private const val MODULE = "/data/adb/modules/polyorama-remote-keys"
    private val SCRIPT = """
        f=$LAYOUT; m=$MODULE
        [ -f ${'$'}f ] || { echo "no such remote on this firmware"; exit 0; }
        if grep -qE '[[:space:]]$FILES_KEY' ${'$'}f && [ -f ${'$'}m/module.prop ]; then echo "active"; exit 0; fi
        grep -qE '[[:space:]](EXPLORER|SETTINGS)[[:space:]]*${'$'}' ${'$'}f || grep -q $FILES_KEY ${'$'}f || { echo "another layout, untouched"; exit 0; }
        [ -d /data/adb/modules ] || { echo "no Magisk"; exit 0; }
        d=${'$'}m${'$'}f; mkdir -p ${'$'}{d%/*}
        sed -E -e 's/([[:space:]])EXPLORER([[:space:]]*)${'$'}/\1$FILES_KEY\2/' -e 's/([[:space:]])SETTINGS([[:space:]]*)${'$'}/\1$SETTINGS_KEY\2/' ${'$'}f > ${'$'}d.new && mv ${'$'}d.new ${'$'}d
        chown -R 0:0 ${'$'}m; chmod 644 ${'$'}d; chcon u:object_r:system_file:s0 ${'$'}d
        printf 'id=polyorama-remote-keys\nname=Polyorama remote buttons\nversion=1\nversionCode=1\nauthor=Polyorama\ndescription=The two focus buttons of the Bluetooth remote open Learn and the gallery.\n' > ${'$'}m/module.prop
        chmod 644 ${'$'}m/module.prop
        nsenter -t 1 -m -- mount -o bind ${'$'}d ${'$'}f 2>/dev/null || mount -o bind ${'$'}d ${'$'}f
        echo "set"
    """.trimIndent()

    @Volatile var state = "not checked"; private set

    /** Once per agent start, off the main thread. */
    fun start() {
        if (FocusMotor.present) { state = "has a focus motor"; return }
        if (!WifiJoin.canJoin()) { state = "no root"; return }
        thread(name = "remote-keys", isDaemon = true) {
            state = WifiJoin.root(SCRIPT)?.lineSequence()?.lastOrNull { it.isNotBlank() }?.take(120) ?: "failed"
            AgentLog.add("remote buttons: $state")
        }
    }

    /** The key filter's: true = it was one of the two and is kept. In the dark any key only lights the wall. */
    fun key(e: android.view.KeyEvent): Boolean {
        val id = OPENS[e.keyCode] ?: return false
        val svc = AgentService.instance ?: return false
        if (!svc.lamp.lit) return false
        if (e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            svc.lamp.touch("remote key")
            thread(name = "remote-key") {
                val r = svc.catalog.start(id, who = "remote", quiet = false)
                AgentLog.add("remote button: $id${r.error?.let { ": $it" } ?: ""}")
            }
        }
        return true
    }
}
