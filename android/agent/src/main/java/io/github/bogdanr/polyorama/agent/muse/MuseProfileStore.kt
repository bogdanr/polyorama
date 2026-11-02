package io.github.bogdanr.polyorama.agent.muse

import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.core.muse.MuseProfile
import io.github.bogdanr.polyorama.core.muse.MuseProfiles
import io.github.bogdanr.polyorama.core.muse.MuseSession
import java.io.File
import java.io.FileOutputStream

/**
 * The people who wear the band and their sessions (Muse plan v2, MU3): `files/muse_profiles.json`
 * (written whole, atomically) and `files/muse_sessions.jsonl` (one line per finished session,
 * append-only, the oldest dropped past [MAX_LINES]). Guest sessions are never written.
 */
class MuseProfileStore(dir: File) {
    private val bookFile = File(dir, "muse_profiles.json")
    private val sessionsFile = File(dir, "muse_sessions.jsonl")
    private var cached: MuseProfiles.Book? = null

    @Synchronized
    fun book(): MuseProfiles.Book = cached ?: MuseProfiles.parse(try { bookFile.readText() } catch (_: Exception) { null }).also { cached = it }

    /** Applies [f] to the book and saves it; [MuseProfiles.Refused] passes through untouched. */
    @Synchronized
    fun change(f: (MuseProfiles.Book) -> MuseProfiles.Book): MuseProfiles.Book {
        val b = f(book())
        atomic(bookFile, MuseProfiles.write(b))
        cached = b
        return b
    }

    fun add(name: String?, accent: Int?): MuseProfile {
        var p: MuseProfile? = null
        change { b -> MuseProfiles.add(b, name, accent).let { (nb, np) -> p = np; nb } }
        return p!!
    }

    /** Deletes a profile and its sessions. */
    fun delete(id: String) {
        change { MuseProfiles.delete(it, id) }
        synchronized(this) {
            val keep = lines().filter { MuseProfiles.parseSession(it)?.profile != id }
            atomic(sessionsFile, keep.joinToString("") { it + "\n" })
        }
    }

    fun used(id: String) { if (id != MuseProfiles.GUEST && book().byId(id) != null) change { it.copy(last = id) } }

    @Synchronized
    fun append(s: MuseSession) {
        if (s.profile == MuseProfiles.GUEST || book().byId(s.profile) == null) return
        try {
            sessionsFile.appendText(MuseProfiles.sessionLine(s) + "\n")
            if (sessionsFile.length() > MAX_BYTES) atomic(sessionsFile, lines().takeLast(MAX_LINES).joinToString("") { it + "\n" })
        } catch (e: Exception) {
            AgentLog.add("muse: cannot save a session: ${e.message}")
        }
    }

    /** Sessions, oldest first: [profile]'s only when given, of [app] only when given. */
    @Synchronized
    fun sessions(profile: String? = null, app: String? = null): List<MuseSession> =
        lines().mapNotNull { MuseProfiles.parseSession(it) }.filter { (profile == null || it.profile == profile) && (app == null || it.app == app) }

    private fun lines(): List<String> = try { if (sessionsFile.exists()) sessionsFile.readLines().filter { it.isNotBlank() } else emptyList() } catch (_: Exception) { emptyList() }

    private fun atomic(f: File, text: String) {
        try {
            val tmp = File(f.path + ".tmp")
            FileOutputStream(tmp).use { it.write(text.toByteArray()); it.fd.sync() }
            if (!tmp.renameTo(f)) AgentLog.add("muse: rename ${f.name} failed")
        } catch (e: Exception) {
            AgentLog.add("muse: cannot write ${f.name}: ${e.message}")
        }
    }

    private companion object {
        const val MAX_LINES = 2000
        const val MAX_BYTES = 600_000L
    }
}
