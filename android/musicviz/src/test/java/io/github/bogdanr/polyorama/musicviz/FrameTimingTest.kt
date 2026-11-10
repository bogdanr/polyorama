package io.github.bogdanr.polyorama.musicviz
import org.junit.Test
import org.junit.Assert.*
class FrameTimingTest {
    @Test fun measuresCadenceSeparatelyFromDrawingCostAndExpiresOldStalls() {
        val t=FrameTiming(20)
        for(i in 0 until 20)t.record(i*50_000_000L,i*50_000_000L+2_000_000L)
        assertEquals(20.0,t.snapshot().getValue("fps"),.001)
        assertEquals(2.0,t.snapshot().getValue("draw_ms_p95"),.001)
        t.record(1_000_000_000,1_120_000_000)
        assertEquals(120.0,t.snapshot().getValue("draw_ms_max"),.001)
        for(i in 21..45)t.record(i*50_000_000L,i*50_000_000L+3_000_000)
        assertEquals(20.0,t.snapshot().getValue("fps"),.001)
        assertEquals(3.0,t.snapshot().getValue("draw_ms_max"),.001)
    }
}
