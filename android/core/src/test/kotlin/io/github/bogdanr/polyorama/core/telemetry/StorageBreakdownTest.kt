package io.github.bogdanr.polyorama.core.telemetry

import kotlin.test.*
import org.junit.Test

class StorageBreakdownTest {
    @Test fun categoriesExactlyCoverTheVolume() {
        val p = StorageBreakdown.split(8192, 512, 384, 6000)!!
        assertEquals(384L, p.polyorama)
        assertEquals(5616L, p.otherApps)
        assertEquals(1680L, p.osOther)
        assertEquals(8192L, p.polyorama + p.otherApps + p.osOther + p.free)
    }
    @Test fun unavailableAndInconsistentMeasurementsAreNeverShownAsZero() {
        for (args in listOf(listOf(0L,0L,0L,0L), listOf(100L,-1L,0L,0L), listOf(100L,101L,0L,0L), listOf(100L,30L,40L,20L), listOf(100L,30L,20L,80L))) {
            assertNull(StorageBreakdown.split(args[0],args[1],args[2],args[3]))
        }
    }
    @Test fun fullAndEmptyDisksAndVeryLargeInputsReconcileSafely() {
        assertEquals(0L, StorageBreakdown.split(100,0,100,100)!!.free)
        assertEquals(100L, StorageBreakdown.split(100,100,0,0)!!.free)
        assertNotNull(StorageBreakdown.split(Long.MAX_VALUE,1,2,3))
    }
}
