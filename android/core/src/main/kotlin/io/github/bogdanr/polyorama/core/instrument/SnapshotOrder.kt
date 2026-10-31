package io.github.bogdanr.polyorama.core.instrument

/** A restarted host may restart its counters; a delayed packet may not undo that restart. */
class SnapshotOrder {
    var run = ""; private set
    private var born=Long.MIN_VALUE
    private var sequence=-1L
    fun reset() { run=""; born=Long.MIN_VALUE; sequence=-1L }
    fun accept(id:String,started:Long,seq:Long):Boolean {
        if(id!=run) {
            if(started<born)return false
            run=id; born=started; sequence=-1
        }
        if(seq<=sequence)return false
        sequence=seq; return true
    }
}
