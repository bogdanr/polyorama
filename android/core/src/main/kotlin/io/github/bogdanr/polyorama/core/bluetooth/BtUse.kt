package io.github.bogdanr.polyorama.core.bluetooth

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Where a room Bluetooth device is used ([BtKind.roams]): the value of the cluster key
 * `bt.use.<address>`. One projector at a time; every projector reads it and connects the device
 * (the one named in [on]) or lets it go (all the others). The kind and the name come along so a
 * projector that has never seen the device can list it and pair it.
 */
data class BtUse(val on: String, val kind: BtKind, val name: String) {
    fun encode(): String = listOf("on" to on, "kind" to kind.id, "name" to name)
        .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }

    companion object {
        fun decode(text: String?): BtUse? = try {
            val m = text.orEmpty().split('&').filter { it.contains('=') }
                .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            val on = m["on"].orEmpty()
            val kind = BtKind.of(m["kind"])
            if (on.isEmpty() || kind == null || !kind.roams) null else BtUse(on, kind, m["name"].orEmpty())
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}
