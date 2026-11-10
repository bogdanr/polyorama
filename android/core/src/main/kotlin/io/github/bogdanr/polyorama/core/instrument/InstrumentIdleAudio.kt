package io.github.bogdanr.polyorama.core.instrument

/** Only dark, stopped, unheld and actually quiet instruments may release their audio engine. */
class InstrumentIdleAudio(private val quietMs:Long=10_000) {
    private var since:Long?=null
    fun reset(){since=null}
    fun shouldSuspend(now:Long,lit:Boolean,playing:Boolean,held:Boolean,quiet:Boolean):Boolean {
        if(lit || playing || held || !quiet){reset();return false}
        val start=since?:now.also { since=it }
        return now-start>=quietMs
    }
}
