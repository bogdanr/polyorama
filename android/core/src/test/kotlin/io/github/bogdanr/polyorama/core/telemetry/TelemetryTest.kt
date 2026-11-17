package io.github.bogdanr.polyorama.core.telemetry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TelemetryTest {
    // --- CpuStat ---------------------------------------------------------------------------

    @Test fun cpuPercentFromProcStat() {
        val a = CpuStat.parse("cpu  100 0 100 700 100 0 0 0 0 0\ncpu0 1 2 3 4\n")!!
        val b = CpuStat.parse("cpu  150 0 150 750 150 0 0 0 0 0\n")!!
        assertEquals(CpuStat(200, 1000), a)
        // +100 busy of +200 total (iowait counts as idle)
        assertEquals(50.0, b.percentSince(a)!!, 1e-9)
        assertNull(a.percentSince(a))
        assertNull(a.percentSince(b)) // counters went backwards
        assertNull(CpuStat.parse("intr 1 2 3"))
    }

    // --- TempAlarm -------------------------------------------------------------------------

    @Test fun alarmHysteresis() {
        val a = TempAlarm()
        assertEquals(TempAlarm.Level.OK, a.update(79_900))
        assertEquals(TempAlarm.Level.WARN, a.update(80_000))
        assertEquals(TempAlarm.Level.WARN, a.update(77_500)) // inside the 3 °C band
        assertEquals(TempAlarm.Level.OK, a.update(77_000))
        assertEquals(TempAlarm.Level.WARN, a.update(86_000)) // a dark wall's normal peak: not critical
        assertEquals(TempAlarm.Level.CRITICAL, a.update(90_000))
        assertEquals(TempAlarm.Level.CRITICAL, a.update(88_000))
        assertEquals(TempAlarm.Level.WARN, a.update(87_000))
        assertEquals(TempAlarm.Level.WARN, a.update(-1)) // bad reading: unchanged
        assertEquals(TempAlarm.Level.OK, a.update(60_000))
    }

    @Test fun alarmConfigure() {
        val a = TempAlarm()
        assertFalse(a.configure(85, 80))
        assertFalse(a.configure(20, 80))
        assertTrue(a.configure(70, 75))
        assertEquals(TempAlarm.Level.WARN, a.update(71_000))
    }

    // --- HistoryRing -----------------------------------------------------------------------

    @Test fun ringAveragesPerBucketAndWraps() {
        val r = HistoryRing(channels = 2, capacity = 3, bucketMs = 1000)
        r.add(0, doubleArrayOf(1.0, Double.NaN))
        r.add(500, doubleArrayOf(3.0, 10.0))
        r.add(2_100, doubleArrayOf(5.0, 20.0))
        var s = r.series()
        assertEquals(0, s.startMs)
        assertEquals(listOf(2.0, Double.NaN, 5.0), s.values[0].toList())
        assertEquals(listOf(10.0, Double.NaN, 20.0), s.values[1].toList())
        // Bucket 3 reuses bucket 0's slot; bucket 0 is gone.
        r.add(3_000, doubleArrayOf(7.0, 30.0))
        s = r.series()
        assertEquals(1000, s.startMs)
        assertEquals(listOf(Double.NaN, 5.0, 7.0), s.values[0].toList())
        // Too old for the window: ignored.
        r.add(500, doubleArrayOf(99.0, 99.0))
        assertEquals(listOf(Double.NaN, 5.0, 7.0), r.series().values[0].toList())
        assertEquals(listOf(5.0, 7.0), r.series(2).values[0].toList())
    }

    @Test fun ringAfterLongGapShowsOnlyNewData() {
        val r = HistoryRing(channels = 1, capacity = 4, bucketMs = 1000)
        r.add(0, doubleArrayOf(1.0))
        r.add(10_000, doubleArrayOf(2.0))
        assertEquals(listOf(Double.NaN, Double.NaN, Double.NaN, 2.0), r.series().values[0].toList())
    }

    @Test fun ringMaxChannelKeepsAShortEvent() {
        // Channel 1 is a state (alarm level): one warning sample in the minute must survive.
        val r = HistoryRing(channels = 2, capacity = 4, bucketMs = 1000, maxChannels = setOf(1))
        r.add(0, doubleArrayOf(60.0, 0.0))
        r.add(250, doubleArrayOf(70.0, 1.0))
        r.add(500, doubleArrayOf(80.0, 0.0))
        val s = r.series()
        assertEquals(70.0, s.values[0].last(), 1e-9)
        assertEquals(1.0, s.values[1].last(), 1e-9)
        r.add(1_000, doubleArrayOf(Double.NaN, 0.0))
        assertEquals(listOf(1.0, 0.0), r.series(2).values[1].toList())
    }

    @Test fun ringTrimDropsLeadingEmptyBuckets() {
        val r = HistoryRing(channels = 1, capacity = 10, bucketMs = 1000)
        r.add(5_000, doubleArrayOf(1.0))
        r.add(7_000, doubleArrayOf(3.0))
        val s = r.series(trim = true)
        assertEquals(5_000, s.startMs)
        assertEquals(listOf(1.0, Double.NaN, 3.0), s.values[0].toList())
        assertEquals(10, r.series().values[0].size) // untrimmed: the whole window
        assertEquals(listOf(3.0), r.series(1, trim = true).values[0].toList())
    }

    @Test fun ringRoundTripsThroughTextByChannelName() {
        val a = HistoryRing(channels = 2, capacity = 5, bucketMs = 1000, maxChannels = setOf(1))
        for (t in 0L until 8_000L step 500) a.add(t, doubleArrayOf(t / 1000.0 + 0.04, if (t == 6_500L) 2.0 else 0.0))
        val text = a.encode(listOf("temp_c", "alarm"))
        // Five newest buckets only (3..7), averages rounded to 0.1.
        assertEquals(6, text.lines().count { it.isNotEmpty() })
        val b = HistoryRing(channels = 2, capacity = 5, bucketMs = 1000, maxChannels = setOf(1))
        assertEquals(5, b.load(text, listOf("temp_c", "alarm")))
        val s = b.series()
        assertEquals(3_000, s.startMs)
        assertEquals(listOf(3.3, 4.3, 5.3, 6.3, 7.3), s.values[0].toList())
        assertEquals(listOf(0.0, 0.0, 0.0, 2.0, 0.0), s.values[1].toList())

        // A new channel list: known names map, unknown ones are dropped, new ones stay empty.
        val c = HistoryRing(channels = 2, capacity = 5, bucketMs = 1000)
        assertEquals(5, c.load(text, listOf("alarm", "wifi_dbm")))
        assertEquals(listOf(0.0, 0.0, 0.0, 2.0, 0.0), c.series().values[0].toList())
        assertTrue(c.series().values[1].all { it.isNaN() })
    }

    @Test fun ringLoadToleratesGarbage() {
        val r = HistoryRing(channels = 1, capacity = 5, bucketMs = 1000)
        assertEquals(0, r.load("", listOf("x")))
        assertEquals(0, r.load("not a history\n1 2\n", listOf("x")))
        assertEquals(0, r.load("history v1 bucket_ms=60000 channels=x\n1 2\n", listOf("x"))) // other bucket size
        assertEquals(2, r.load("history v1 bucket_ms=1000 channels=x\n3 1.5\nbad line\n4 x,y\nzz 1\n4 2\n", listOf("x")))
        assertEquals(listOf(1.5, 2.0), r.series(2).values[0].toList())
        // Way older than the file's newest bucket: outside the window, not loaded.
        val far = HistoryRing(channels = 1, capacity = 5, bucketMs = 1000)
        assertEquals(1, far.load("history v1 bucket_ms=1000 channels=x\n1 9\n100 1\n", listOf("x")))
        assertEquals(100_000, far.series(trim = true).startMs)
    }

    // --- Counters / UsageMeter -------------------------------------------------------------

    private fun runShow(m: UsageMeter, fromMs: Long, toMs: Long, stepMs: Long, lamp: Boolean, saves: MutableList<String>? = null) {
        var t = fromMs
        while (t <= toMs) {
            if (m.observe(t, lamp, lamp)) saves?.add(m.c.toText())
            t += stepMs
        }
    }

    @Test fun lampTimeAndSwitchOns() {
        val m = UsageMeter(Counters())
        m.start(nowWallMs = 1_000, bootCount = 95)
        assertEquals(1, m.c.bootsSeen)
        assertTrue(m.observe(0, interactive = true, lampOn = true)) // first look: persist
        assertEquals(1, m.c.lampStarts) // fresh boot with the lamp on
        runShow(m, 15_000, 3_600_000, 15_000, lamp = true)
        assertEquals(3_600_000, m.c.lampMs)
        assertEquals(3_600_000, m.sessionLampMs)
        assertTrue(m.observe(3_615_000, interactive = false, lampOn = false))
        assertEquals(3_607_500, m.c.lampMs) // half the interval in which it changed
        assertEquals(1, m.c.standbys)
        assertEquals(0, m.sessionLampMs)
        // Asleep for an hour, 60 s samples: no lamp time.
        runShow(m, 3_675_000, 7_215_000, 60_000, lamp = false)
        assertEquals(3_607_500, m.c.lampMs)
        assertTrue(m.observe(7_230_000, interactive = true, lampOn = true))
        assertEquals(1, m.c.wakes)
        assertEquals(2, m.c.lampStarts)
    }

    @Test fun stalledSamplerIsCapped() {
        val m = UsageMeter(Counters(), maxGapMs = 120_000)
        m.start(0, -1)
        m.observe(0, true, true)
        assertEquals(0, m.c.lampStarts) // boot count unknown: not a new switch-on
        m.observe(3_600_000, true, true) // one sample an hour later
        assertEquals(120_000, m.c.lampMs)
    }

    @Test fun agentRestartIsNotANewSwitchOn() {
        val c = Counters()
        UsageMeter(c).apply { start(0, 95); observe(0, true, true) }
        assertEquals(1, c.lampStarts)
        UsageMeter(c).apply { start(0, 95); observe(0, true, true) } // same boot
        assertEquals(1, c.lampStarts)
        assertEquals(2, c.agentStarts)
        assertEquals(1, c.bootsSeen)
    }

    @Test fun powerCutLosesAtMostOneCheckpoint() {
        val m = UsageMeter(Counters(), checkpointMs = 300_000)
        m.start(0, 1)
        val saves = mutableListOf<String>()
        if (m.observe(0, true, true)) saves += m.c.toText()
        runShow(m, 15_000, 1_000_000, 15_000, lamp = true, saves = saves)
        // Checkpoints at 0, 300 s, 600 s, 900 s; the plug is pulled at 1000 s.
        assertEquals(4, saves.size)
        val restored = Counters.fromText(saves.last())
        assertEquals(900_000, restored.lampMs)
        assertTrue(m.c.lampMs - restored.lampMs <= 300_000)
        // Next boot carries on from the checkpoint.
        val m2 = UsageMeter(restored)
        m2.start(2_000_000, 2)
        m2.observe(0, true, true)
        assertEquals(2, restored.lampStarts)
        assertEquals(2, restored.bootsSeen)
    }

    @Test fun guardTotalsAndPeaks() {
        val m = UsageMeter(Counters(guardRearms = 10))
        m.guard(2, 1)
        m.guard(3, 1)
        assertEquals(13, m.c.guardRearms)
        assertEquals(1, m.c.guardRecoveries)
        m.temps(70_000, 65_000, 5)
        m.temps(69_000, 66_000, 6)
        assertEquals(70_000, m.c.maxCpuMc); assertEquals(5, m.c.maxCpuAtMs)
        assertEquals(66_000, m.c.maxGpuMc); assertEquals(6, m.c.maxGpuAtMs)
    }

    @Test fun countersRoundTripAndTolerateUnknownKeys() {
        val c = Counters(sinceMs = 42, lampMs = 7, lastBootCount = 95, maxGpuAtMs = 9)
        assertEquals(c, Counters.fromText(c.toText()))
        val d = Counters.fromText("lamp_ms=5\nfuture_field=1\ngarbage\nwakes=x\n")
        assertEquals(5, d.lampMs)
        assertEquals(0, d.wakes)
        assertEquals(-1, d.lastBootCount)
    }

    // --- CpuTop (A7) -----------------------------------------------------------------------

    @Test fun statLineWithSpacesAndParensInComm() {
        // Real p1 line (init), and a thread whose comm holds ") (" like some vendor threads do.
        assertEquals(CpuTop.Ticks(1, "init", 20569 + 70005),
            CpuTop.parseStat("1 (init) S 0 0 0 0 -1 1077936384 773268 266849 690 1412 20569 70005 4127 2848 20 0 1"))
        assertEquals(CpuTop.Ticks(42, "a) (b c", 7 + 3),
            CpuTop.parseStat("42 (a) (b c) R 1 1 0 0 -1 0 0 0 0 0 7 3 0 0 20 0 1"))
        assertNull(CpuTop.parseStat(""))
        assertNull(CpuTop.parseStat("x (y) S 1"))
        assertNull(CpuTop.parseStat("5 (short) S 1 2 3"))
    }

    @Test fun topByDeltaSkipsNewbornThreads() {
        val prev = listOf(CpuTop.Ticks(1, "main", 100), CpuTop.Ticks(2, "telemetry", 50), CpuTop.Ticks(3, "idle", 10))
        val now = listOf(CpuTop.Ticks(1, "main", 140), CpuTop.Ticks(2, "telemetry", 70), CpuTop.Ticks(3, "idle", 10),
            CpuTop.Ticks(4, "newborn", 500))
        // 800 jiffies = 2 s on 4 cores at 100 Hz.
        val top = CpuTop.top(prev, now, totalJiffies = 800)
        assertEquals(listOf(CpuTop.Entry(5.0, 1, "main"), CpuTop.Entry(2.5, 2, "telemetry")), top)
        assertEquals(CpuTop.Entry(62.5, 4, "newborn"), CpuTop.top(prev, now, 800, newCountsFully = true).first())
        assertEquals(60, CpuTop.sumDelta(prev, now))
        assertTrue(CpuTop.top(prev, now, 0).isEmpty())
        assertEquals("5.0% main(1), 2.5% telemetry(2)", CpuTop.format(top))
        assertEquals("none", CpuTop.format(emptyList()))
    }

    @Test fun cpuinfoTopProcesses() {
        val text = """
            Load: 1.77 / 1.51 / 1.3
            CPU usage from 439815ms to 139782ms ago (2026-10-12 17:53:55.886 to 2026-10-12 17:58:55.920):
              12% 2626/system_server: 10% user + 1.7% kernel / faults: 234052 minor 469 major
              2.5% 4347/com.mphotool.dlna: 1.9% user + 0.6% kernel / faults: 17911 minor
              0.9% 1154/irq/293-fan-ctr: 0% user + 0.9% kernel
              88% 9999/sh: 80% user + 8% kernel
                +0% 7336/top: 0% user + 0% kernel
            18% TOTAL: 9.4% user + 7.7% kernel + 0.1% iowait + 0.4% softirq
        """.trimIndent()
        val top = CpuTop.parseCpuinfo(text, n = 3)
        assertEquals(listOf(
            CpuTop.Entry(88.0, 9999, "sh"),
            CpuTop.Entry(12.0, 2626, "system_server"),
            CpuTop.Entry(2.5, 4347, "com.mphotool.dlna"),
        ), top)
        assertEquals("irq/293-fan-ctr", CpuTop.parseCpuinfo(text, 10).last().name)
        assertEquals("from 439815ms to 139782ms ago", CpuTop.cpuinfoWindow(text))
        assertFalse(CpuTop.cpuinfoDenied(text))
        assertTrue(CpuTop.cpuinfoDenied("Permission Denial: can't dump cpuinfo from from pid=1, uid=10070 due to missing android.permission.DUMP permission"))
        assertTrue(CpuTop.parseCpuinfo("").isEmpty())
    }
}
