package io.github.bogdanr.polyorama.core.instrument
import org.junit.Test
import org.junit.Assert.*
class InstrumentIdleAudioTest {
    @Test fun preservesHeldNotesTransportAndEffectTailsBeforeDarkIdleSuspension() {
        val p=InstrumentIdleAudio(1000)
        assertFalse(p.shouldSuspend(0,false,false,false,true))
        assertFalse(p.shouldSuspend(900,false,false,false,true))
        assertFalse(p.shouldSuspend(1000,false,false,false,false)) // a reverb tail restarts the quiet window
        assertFalse(p.shouldSuspend(1500,false,false,false,true))
        assertFalse(p.shouldSuspend(2500,false,false,true,true)) // held notes always win
        assertFalse(p.shouldSuspend(3000,false,false,false,true))
        assertFalse(p.shouldSuspend(4000,false,true,false,true)) // transport always wins
        assertFalse(p.shouldSuspend(5000,true,false,false,true)) // lit instruments stay ready
        assertFalse(p.shouldSuspend(6000,false,false,false,true))
        assertTrue(p.shouldSuspend(7000,false,false,false,true))
        p.reset();assertFalse(p.shouldSuspend(8000,false,false,false,true))
    }
}
