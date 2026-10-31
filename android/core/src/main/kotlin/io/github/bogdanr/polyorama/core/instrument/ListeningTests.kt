package io.github.bogdanr.polyorama.core.instrument

/** Short native listening examples; creating one never changes the player's song. */
object ListeningTests {
    val ids = listOf("sounds", "envelope", "dry", "wet", "session")
    fun session(id:String,current:Session,pattern:Int):Session {
        require(id in ids)
        if(id=="session")return current.copy(patterns=List(8) { current.patterns[pattern] })
        var parts=Session().parts.map { it.copy(parameters=it.parameters+mapOf(Parameter.REVERB to 0.0)) }
        val clips=MutableList(4) { Clip() }
        when(id) {
            "sounds" -> for(p in 0..3)clips[p]=Clip(listOf(Note(p*192,96,if(p==0)36 else 48+p*4)))
            "envelope" -> {
                parts=parts.toMutableList().also { ps -> ps[3]=ps[3].copy(parameters=mapOf(Parameter.ATTACK to .72,Parameter.DECAY to .5,Parameter.SUSTAIN to .55,Parameter.RELEASE to .7,Parameter.REVERB to 0.0)) }
                clips[3]=Clip(listOf(Note(0,384,60)))
            }
            "dry","wet" -> {
                parts=parts.toMutableList().also { ps -> ps[3]=ps[3].copy(parameters=mapOf(Parameter.REVERB to (if(id=="wet") .8 else 0.0),Parameter.DELAY to (if(id=="wet") .55 else 0.0),Parameter.CHORUS to (if(id=="wet") .5 else 0.0))) }
                clips[3]=Clip(listOf(Note(0,48,60),Note(192,48,64),Note(384,48,67)))
            }
        }
        return Session(bpm=100,parts=parts,patterns=List(8) { Pattern(2,clips) })
    }
}
