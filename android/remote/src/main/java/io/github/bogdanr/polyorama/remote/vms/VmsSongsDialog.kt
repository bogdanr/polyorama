package io.github.bogdanr.polyorama.remote.vms

import android.app.Activity
import android.app.AlertDialog
import android.text.InputFilter
import android.widget.EditText
import android.widget.Toast
import io.github.bogdanr.polyorama.remote.Net
import io.github.bogdanr.polyorama.remote.R
import org.json.JSONObject

/**
 * The room's songs on the phone (pad layout plan VP3): the list the walls keep (`GET /api/vms/songs`), and what the
 * pad leaves to a screen. A touch on a song: play it from the next bar, make a copy, name it, lock it, send it to the
 * bin; on top a new empty song, at the foot the bin, to bring a song back from. Everything is asked of the paired
 * wall (`POST /api/vms/songs?do=…`), which hands it to the wall that is heard; the pad and the walls show it at once.
 *
 * These are the walls' songs whether the phone plays the walls' instrument or its own: the phone's own instrument
 * keeps one session, as before.
 */
class VmsSongsDialog(private val a: Activity) {
    private class Song(val place: Int, val id: Int, val name: String, val tempo: Int, val locked: Boolean, val state: String)
    private class Binned(val id: Int, val name: String)

    private var running = false
    private var songs: List<Song> = emptyList()
    private var bin: List<Binned> = emptyList()

    fun show() = load { list() }

    private fun toast(text: String) = Toast.makeText(a, text, Toast.LENGTH_SHORT).show()

    private fun load(then: () -> Unit) {
        Net.getCode("/api/vms/songs") { code, o ->
            if (a.isFinishing) return@getCode
            if (code !in 200..299 || o == null) { toast(o?.optString("error")?.takeIf { it.isNotEmpty() } ?: a.getString(R.string.vms_songs_no_answer)); return@getCode }
            running = o.optBoolean("running")
            songs = o.optJSONArray("songs").let { l -> List(l?.length() ?: 0) { i -> l!!.getJSONObject(i).let { s ->
                Song(s.optInt("place"), s.optInt("id"), s.optString("name"), s.optInt("tempo"), s.optBoolean("locked"), s.optString("state")) } } }
            bin = o.optJSONArray("bin").let { l -> List(l?.length() ?: 0) { i -> l!!.getJSONObject(i).let { b -> Binned(b.optInt("id"), b.optString("name")) } } }
            then()
        }
    }

    /** One change asked of the walls; the list is shown again when it is done. */
    private fun act(query: String) {
        Net.postCode("/api/vms/songs?$query") { code, o ->
            if (a.isFinishing) return@postCode
            if (code !in 200..299) toast(o?.optString("error")?.takeIf { it.isNotEmpty() } ?: a.getString(R.string.vms_songs_no_answer))
            load { list() }
        }
    }

    private fun line(s: Song): String {
        val mark = when (s.state) { "playing" -> "  ▶"; "queued" -> "  …"; else -> "" }
        return "${s.place + 1} · ${s.name} · ${s.tempo} bpm" + (if (s.locked) " · " + a.getString(R.string.vms_songs_locked) else "") + mark
    }

    private fun list() {
        val rows = ArrayList<Pair<String, () -> Unit>>()
        if (running) rows.add("+ " + a.getString(R.string.vms_songs_new) to { act("do=new") })
        for (s in songs) rows.add(line(s) to { song(s) })
        if (bin.isNotEmpty()) rows.add(a.getString(R.string.vms_songs_bin_title) + " (${bin.size})" to { binned() })
        val b = AlertDialog.Builder(a).setTitle(R.string.vms_songs)
        if (rows.isEmpty()) b.setMessage(R.string.vms_songs_none)
        else b.setItems(rows.map { it.first }.toTypedArray()) { _, i -> rows[i].second() }
        if (!running) b.setMessage(null).setTitle(a.getString(R.string.vms_songs) + " · " + a.getString(R.string.vms_songs_not_running))
        b.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun song(s: Song) {
        val rows = ArrayList<Pair<String, () -> Unit>>()
        if (running && s.state != "playing") rows.add(a.getString(R.string.vms_songs_load) to { act("do=load&place=${s.place}") })
        if (running && s.state == "playing") rows.add(a.getString(R.string.vms_songs_back) to { act("do=back") })
        rows.add(a.getString(R.string.vms_songs_copy) to { act("do=copy&place=${s.place}") })
        rows.add(a.getString(R.string.vms_songs_rename) to { rename(s) })
        rows.add(a.getString(if (s.locked) R.string.vms_songs_unlock else R.string.vms_songs_lock) to { act("do=lock&place=${s.place}&on=${if (s.locked) 0 else 1}") })
        if (s.state != "playing") rows.add(a.getString(R.string.vms_songs_bin) to { act("do=bin&place=${s.place}") })
        AlertDialog.Builder(a).setTitle("${s.place + 1} · ${s.name}")
            .setItems(rows.map { it.first }.toTypedArray()) { _, i -> rows[i].second() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> list() }.show()
    }

    private fun rename(s: Song) {
        val field = EditText(a).apply { setText(s.name); setSelection(s.name.length); isSingleLine = true; filters = arrayOf(InputFilter.LengthFilter(40)) }
        AlertDialog.Builder(a).setTitle(R.string.vms_songs_rename).setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = field.text.toString().trim()
                if (name.isEmpty() || name == s.name) list() else act("do=rename&place=${s.place}&name=" + java.net.URLEncoder.encode(name, "UTF-8"))
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> song(s) }.show()
    }

    /** The bin: a touch brings a song back, to the first empty place. */
    private fun binned() {
        AlertDialog.Builder(a).setTitle(R.string.vms_songs_bin_hint)
            .setItems(bin.map { it.name.ifEmpty { "–" } }.toTypedArray()) { _, i -> act("do=restore&id=${bin[i].id}") }
            .setNegativeButton(android.R.string.cancel) { _, _ -> list() }.show()
    }
}
