package io.github.bogdanr.polyorama.musicviz

import org.junit.Test
import kotlin.test.*
import kotlin.math.abs

class JourneySignalTest {
    @Test fun sustainFollowsTheGateRatherThanAOneSecondDiagram() {
        val p=JourneyParameters(attack=.2,decay=.3,sustain=.4,release=2.0)
        val n=JourneyNote(48,10.0,velocity=1.0)
        assertEquals(0.0,JourneySignal.envelope(n,p,9.0))
        assertEquals(.5,JourneySignal.envelope(n,p,10.1),1e-9)
        assertEquals(.4,JourneySignal.envelope(n,p,35.0),1e-9)
        assertEquals(.2,JourneySignal.envelope(n.copy(off=35.0),p,36.0),1e-9)
        assertEquals(0.0,JourneySignal.envelope(n.copy(off=35.0),p,37.1),1e-9)
    }
    @Test fun earlyReleaseBeginsAtTheActualAttackLevel() {
        val p=JourneyParameters(attack=1.0,release=1.0)
        val n=JourneyNote(48,0.0,.25,1.0)
        assertEquals(.25,JourneySignal.envelope(n,p,.25),1e-9)
        assertEquals(.125,JourneySignal.envelope(n,p,.75),1e-9)
    }
    @Test fun bypassIsTheSameSignalAndLowPassRemovesUpperDetail() {
        val s=listOf(JourneySource("saw",1.0));val bypass=JourneyParameters(filter=false)
        for(i in 0..100)assertEquals(JourneySignal.source(s,i/100.0),JourneySignal.filtered(s,i/100.0,48,bypass),1e-9)
        val p=JourneyParameters(cutoff=400.0,resonance=0.0)
        assertTrue(JourneySignal.gain(4000.0,p)<JourneySignal.gain(100.0,p)*.01)
    }
    @Test fun neighbouringCamerasShareTheirSignalPorts() {
        assertEquals(JourneySignal.ports(0).second,JourneySignal.ports(1).first)
        assertEquals(JourneySignal.ports(1).second,JourneySignal.ports(2).first)
        assertEquals(Pair(0.0,4800.0),JourneySignal.ports(-1))
        assertEquals(0.0,JourneySignal.transportX(4800.0/420),1e-9)
    }
    @Test fun driveBypassPreservesEverySampleAndDoesNotCreateNonFiniteGeometry() {
        for(i in -100..100){val x=i/100.0;assertEquals(x,JourneySignal.drive(x,0.0));assertTrue(JourneySignal.drive(x,1.0).isFinite())}
        assertTrue(abs(JourneySignal.drive(.9,1.0))<.9)
    }
}
