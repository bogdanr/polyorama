package io.github.bogdanr.polyorama.agent.assistant

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.agent.launcher.Peers
import io.github.bogdanr.polyorama.core.assistant.Assistant
import io.github.bogdanr.polyorama.core.assistant.KeyShare
import io.github.bogdanr.polyorama.core.connections.Connections
import java.net.URLEncoder

/** The assistant's keys on every projector of the home ([KeyShare] has the rules); looked at once a minute by [io.github.bogdanr.polyorama.agent.HomeFacts]. */
class KeySharing(private val svc: AgentService) {
    private val sentAt = HashMap<String, Long>()

    private fun home(pid: String) = KeyShare.home(svc.store.doc.get(KeyShare.homeKey(pid)))
    private fun mine(pid: String) = KeyShare.mark(svc.assistant.keyFor(pid).get())

    fun wanted(pid: String, key: String) = KeyShare.take(home(pid), KeyShare.mark(key))

    /** The key of [pid] was just set or forgotten here; [byPerson]: here is where a person did it, for the whole home. */
    fun changed(pid: String, byPerson: Boolean, cleared: Boolean) {
        if (byPerson) svc.store.put(KeyShare.homeKey(pid), KeyShare.Home(if (cleared) KeyShare.How.CLEAR else KeyShare.How.SET, mine(pid)).toString(), "the home's assistant key")
        tell(pid)
    }

    /** Says which key this projector has, when that is not what the document says. */
    private fun tell(pid: String) {
        val k = KeyShare.unitKey(pid, svc.store.unitId); val m = mine(pid)
        val said = svc.store.doc.get(k)
        // A home that never had one writes nothing.
        if (said != m && (said != null || m != KeyShare.NONE || home(pid) != null)) svc.store.put(k, m, "which assistant key is here")
    }

    fun look() {
        for (p in Assistant.PROVIDERS) if (p.ownKey) {
            when (KeyShare.own(home(p.id), mine(p.id))) {
                KeyShare.Do.ADOPT -> svc.store.put(KeyShare.homeKey(p.id), KeyShare.Home(KeyShare.How.FOUND, mine(p.id)).toString(), "the home's assistant key")
                KeyShare.Do.FORGET -> { svc.assistant.keyFor(p.id).clear(); svc.connections.changed(); AgentLog.add("assistant: the ${p.name} key was forgotten by the home, here too") }
                KeyShare.Do.NOTHING -> {}
            }
            tell(p.id)
            val h = home(p.id); val m = mine(p.id)
            for (o in svc.store.others()) {
                if (!svc.store.online(o.unitId) || !KeyShare.send(h, m, svc.store.doc.get(KeyShare.unitKey(p.id, o.unitId)))) continue
                val at = "${p.id}|${o.unitId}"; val now = System.currentTimeMillis()
                if (now - (sentAt[at] ?: 0) < AGAIN_MS) continue
                sentAt[at] = now
                val addr = svc.store.addrOf(o.unitId) ?: continue
                val key = svc.assistant.keyFor(p.id).get() ?: continue
                val r = Peers.request(addr, "POST", "/api/connections/key", 5000,
                    "service=${Connections.ASSISTANT}&provider=${p.id}&local=1&share=1&key=${URLEncoder.encode(key, "UTF-8")}".toByteArray())
                AgentLog.add("assistant: the ${p.name} key sent to ${o.name}, which did not have it: ${if (r.ok) "taken" else "HTTP ${r.code}"}")
            }
        }
    }

    private companion object { const val AGAIN_MS = 5 * 60_000L }
}
