package io.github.bogdanr.polyorama.agent.instrument

import android.content.Intent
import io.github.bogdanr.polyorama.agent.AgentService
import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.File

class InstrumentPreviews(private val svc:AgentService) {
    private val dir=File(svc.filesDir,"instrument/previews").apply { mkdirs() }
    val kinds=listOf("sounds","envelope","dry","wet","session")
    @Synchronized fun render(session:String) {
        val busy=File(dir,"busy")
        require(!busy.exists() || System.currentTimeMillis()-busy.lastModified()>120000) { "previews are rendering" }
        // createNewFile is process-safe; stale marker is removed only after a bounded timeout.
        if(busy.exists())busy.delete()
        require(busy.createNewFile())
        try {
            File(dir,"request.json").writeText(session)
            kinds.forEach { File(dir,"$it.wav").delete() }; File(dir,"error.txt").delete()
            svc.startService(Intent(svc,InstrumentPreviewService::class.java))
        } catch(e:Exception) { busy.delete(); throw e }
    }
    fun file(id:String):File? = if(id in kinds)File(dir,"$id.wav").takeIf { it.isFile } else null
    fun json():String = MiniJson.write(mapOf("busy" to File(dir,"busy").let { it.exists() && System.currentTimeMillis()-it.lastModified()<120000 },
        "error" to File(dir,"error.txt").takeIf { it.exists() }?.readText(),
        "clips" to kinds.map { mapOf("id" to it,"ready" to (file(it)!=null)) }))
}
