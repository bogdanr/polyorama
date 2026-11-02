package io.github.bogdanr.polyorama.core.instrument

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.util.UUID

/** Only the supplied preview directory is ever read or written; names never become paths. */
class PreviewLibrary(private val directory:File) {
    data class Entry(val id:String,val name:String,val modified:Long)
    data class Recovery(val session:Session,val id:String?,val origin:Session?=null)
    init {
        check(directory.isDirectory || directory.mkdirs())
        for(name in listOf("recovery.json","controllers.json")) {
            val source=File(directory,name);val backup=File(directory,"pre-unified-$name")
            if(source.exists() && !backup.exists())source.copyTo(backup)
        }
    }
    /** Copy readable legacy music once; originals and already imported songs remain untouched. */
    fun importLegacy(legacy:File):Int {
        var imported=0
        for(file in legacy.listFiles().orEmpty().filter { it.name in listOf("current.json","recovery.json") || it.name.matches(Regex("take-[a-zA-Z0-9-]+\\.json")) }.sortedBy { it.name }) {
            val id="song-"+UUID.nameUUIDFromBytes(("legacy:"+legacy.name+":"+file.name).toByteArray(Charsets.UTF_8))
            if(song(id).exists())continue
            val session=runCatching { Session.decode(file.readText()) }.getOrNull() ?: continue
            if(list().size>=128)break
            save(session.copy(name=session.name.ifBlank { "Recovered instrument" }),id);imported++
        }
        return imported
    }
    private fun song(id:String):File {
        require(id.startsWith("song-") && UUID.fromString(id.removePrefix("song-")).toString()==id.removePrefix("song-"))
        return File(directory,"$id.json")
    }
    private fun atomic(file:File,text:String) {
        val temp=File(directory,"${file.name}.tmp")
        FileOutputStream(temp).use { it.write(text.toByteArray(Charsets.UTF_8));it.fd.sync() }
        try { Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING) }
        catch(_:AtomicMoveNotSupportedException) { Files.move(temp.toPath(),file.toPath(),StandardCopyOption.REPLACE_EXISTING) }
    }
    private var index:List<Entry>?=null
    fun list():List<Entry> = index ?: readIndex().also { index=it }
    private fun readIndex():List<Entry> = directory.listFiles().orEmpty().filter { it.name.startsWith("song-") && it.extension=="json" }.mapNotNull { file ->
        try { val s=PreviewSong.decode(file.readText());Entry(file.nameWithoutExtension,s.name,file.lastModified()) }catch(_:Exception) { null }
    }.sortedByDescending { it.modified }
    private var demoCatalogue:List<Map<String,Any>>?=null
    private val demoSessions=java.util.concurrent.ConcurrentHashMap<String,Session>()
    private fun demoFiles()=File(directory,"demos").listFiles().orEmpty().filter { it.name.matches(Regex("midi-[a-z0-9-]{1,64}\\.json")) }.sortedBy { it.name }
    /** Importer sidecars keep the catalogue independent of decoding every note in every song. */
    fun demos():List<Map<String,Any>> = demoCatalogue ?: demoFiles().mapNotNull { file ->runCatching {
        val metaFile=File(file.parentFile,file.nameWithoutExtension+".meta.json")
        val meta=if(metaFile.exists() && metaFile.length()<2048)runCatching { MiniJson.obj(metaFile.readText()) }.getOrNull() else null
        val header=meta?.takeIf { (it["source_size"] as? Number)?.toLong()==file.length() && it["title"] is String && (it["title"] as String).length<=80 && (it["bpm"] as? Number)?.toInt() in 40..240 && (it["bars"] as? Number)?.toInt() in 1..8 }
        if(header!=null)mapOf("id" to file.nameWithoutExtension,"title" to header.getValue("title")!!,"description" to "demo_midi_help","bpm" to header.getValue("bpm")!!,"bars" to header.getValue("bars")!!)
        else { val song=PreviewSong.decode(file.readText());mapOf("id" to file.nameWithoutExtension,"title" to song.name,"description" to "demo_midi_help","bpm" to song.bpm,"bars" to song.patterns[0].bars) }
    }.getOrNull() }.also { demoCatalogue=it }
    fun starter(id:String):Session = if(id.startsWith("midi-"))demoSessions.computeIfAbsent(id) {
        val file=demoFiles().singleOrNull { it.nameWithoutExtension==id } ?: error("unknown demo")
        PreviewSong.decode(file.readText())
    } else PreviewSong.starter(id)
    fun load(id:String)=PreviewSong.decode(song(id).readText())
    fun save(session:Session,id:String?=null):String {
        val next=id ?: "song-${UUID.randomUUID()}"
        if(id==null)check(list().size<128) { "preview song limit reached" }
        val previous=list()
        atomic(song(next),PreviewSong.encode(session))
        index=(previous.filterNot { it.id==next }+Entry(next,session.name,song(next).lastModified())).sortedByDescending { it.modified }
        return next
    }
    fun recover():Recovery? {
        val file=File(directory,"recovery.json")
        if(!file.exists())return null
        try {
            val text=file.readText();val o=MiniJson.obj(text)
            val id=(o["song_id"] as? String)?.also { song(it) }
            val origin=(o["reset_origin"] as? Map<*,*>)?.let { raw -> runCatching { SoundReset.capture(PreviewSong.decode(MiniJson.write(raw))) }.getOrNull() }
            return Recovery(PreviewSong.decode(text),id,origin)
        }catch(e:Exception) {
            // Preserve the failed recovery instead of silently replacing music with an empty song.
            val backup=File(directory,"recovery-unreadable-${System.currentTimeMillis()}.json")
            Files.copy(file.toPath(),backup.toPath(),StandardCopyOption.REPLACE_EXISTING)
            throw e
        }
    }
    fun recover(session:Session,id:String?,origin:Session?=null) {
        if(id!=null)song(id)
        atomic(File(directory,"recovery.json"),MiniJson.write(PreviewSong.json(session)+mapOf("song_id" to id,"reset_origin" to origin?.let { PreviewSong.json(SoundReset.capture(it)) })))
    }
}
