package io.github.bogdanr.polyorama.core.instrument

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Session snapshots fit the existing peer-body limit; bounded decoding rejects corrupt payloads. */
object PackedSnapshot {
    fun encode(text:String):String {
        val bytes=ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return "gz:"+Base64.getEncoder().encodeToString(bytes.toByteArray())
    }
    fun decode(text:String):String {
        require(text.length<=510_000)
        if(!text.startsWith("gz:"))return text
        val out=ByteArrayOutputStream()
        GZIPInputStream(Base64.getDecoder().decode(text.substring(3)).inputStream()).use { input ->
            val buffer=ByteArray(8192)
            while(true) { val n=input.read(buffer); if(n<0)break; require(out.size()+n<=2_000_000) { "snapshot too large" }; out.write(buffer,0,n) }
        }
        return out.toString("UTF-8")
    }
}
