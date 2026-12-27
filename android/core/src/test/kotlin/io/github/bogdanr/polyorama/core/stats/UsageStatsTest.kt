package io.github.bogdanr.polyorama.core.stats

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsageStatsTest {
    private val about = UsageStats.About("2026.12.25-gabcdef12", 516_000, "prod", false, "HY300 \"Pro\"", "sun50iw12p1", 30, 2,
        UsageStats.Hw("1280x720", false, false, 998, "UI_Veng.projector.20260417.190407"))
    private val now = UsageStats.Now(127, 1, 9137, -61)
    private var mono = 0L

    private fun UsageStats.watch(day: String?, item: String?, minutes: Int) = repeat(minutes * 4) { look(mono, day, item); mono += 15_000 }
    private fun fresh(day: String = "2026-12-25") = UsageStats().apply { var n = 3; install(day, null) { n += 7; n } }
    private fun UsageStats.days() = report(about, now).body.substringAfter("\"days\":").dropLast(1)

    @Test
    fun countsStartsAndMinutesOfWhatWasOnTheWall() {
        val s = fresh()
        s.watch("2026-12-25", "travellers", 20)
        s.watch("2026-12-25", "menu", 1)
        s.watch("2026-12-25", "travellers", 10)
        s.watch("2026-12-25", null, 60)
        assertEquals("""{"2026-12-25":{"travellers":[2,30],"menu":[1,1]}}""", s.days())
    }

    @Test
    fun aStalledSamplerInventsNothing() {
        val s = fresh()
        s.look(0, "2026-12-25", "sun")
        s.look(10 * 3_600_000, "2026-12-25", "sun")
        assertEquals("""{"2026-12-25":{"sun":[1,1]}}""", s.days())
    }

    @Test
    fun whatPlayedBeforeTheClockWasKnownCountsForTheDayItTurnsOutToBe() {
        val s = UsageStats()
        s.watch(null, "jungle", 5)
        assertFalse(s.toText().contains("jungle"))
        s.install("2026-12-25", "2024-08-01") { 0 } // the firmware's build day is no install day
        s.watch("2026-12-25", "jungle", 5)
        assertEquals("20261225-aaaa", s.id)
        assertEquals("""{"2026-12-25":{"jungle":[1,10]}}""", s.days())
    }

    @Test
    fun anOldProjectorKeepsItsInstallDay() {
        val s = UsageStats()
        s.install("2026-12-25", "2026-10-12") { 35 }
        assertEquals("20261012-9999", s.id)
    }

    @Test
    fun survivesARestart() {
        val s = fresh()
        s.watch("2026-12-25", "sun", 3)
        s.saw("2026-12-25", listOf("kinect", "bt:speaker", "My speaker"))
        s.taken(s.report(about, now), "2026-12-25")
        s.forgetSeen = "x1"
        val t = UsageStats.fromText(s.toText() + "garbage\nuse 2026-12-25 BAD 1 1\nuse\n")
        assertEquals(s.toText(), t.toText())
        assertFalse(t.news(t.report(about, now)))
        assertTrue(""""devices":["bt:speaker","kinect"]""" in t.report(about, now).body)
    }

    @Test
    fun unsentDaysWaitAndSentOnesGo() {
        val s = fresh("2026-12-20")
        s.watch("2026-12-20", "sun", 3)
        s.watch("2026-12-21", "moon", 3)
        val r = s.report(about, now)
        s.watch("2026-12-21", "moon", 2) // while the report is on its way
        assertTrue(s.news(r))
        s.taken(r, "2026-12-22")
        assertEquals("""{"2026-12-21":{"moon":[1,5]}}""", s.days())
        assertTrue(s.news(s.report(about, now)))
        s.taken(s.report(about, now), "2026-12-22")
        assertEquals("{}", s.days())
        assertFalse(s.news(s.report(about, now)))
    }

    @Test
    fun aYearOfflineKeepsTheNewestDays() {
        val s = fresh("2026-11-01")
        var d = java.time.LocalDate.parse("2026-11-01")
        repeat(60) { s.watch(d.toString(), "sun", 1); s.watch(d.toString(), null, 1); d = d.plusDays(1) }
        assertEquals(UsageStats.MAX_DAYS, Regex("\"20\\d\\d-").findAll(s.days()).count())
        assertTrue("2026-12-30" in s.days())
    }

    @Test
    fun aRefusedReportDoesNotBlockTheNextDays() {
        val s = fresh("2026-12-20")
        s.watch("2026-12-20", "sun", 3)
        s.watch("2026-12-21", "moon", 3)
        s.refused("2026-12-21")
        assertEquals("""{"2026-12-21":{"moon":[1,3]}}""", s.days())
    }

    @Test
    fun forgetLeavesNothingButTheInstallDay() {
        val s = fresh("2026-12-20")
        val old = s.id
        s.watch("2026-12-20", "sun", 3)
        s.saw("2026-12-20", listOf("kinect"))
        s.forget()
        assertEquals("installed 2026-12-20\nforget $old\n", s.toText())
        s.install("2026-12-25", s.kept) { 1 }
        assertEquals("20261220-bbbb", s.id)
    }

    /** The server's own tests check that it takes this very text (android/tools/stats/test/report.json). */
    @Test
    fun theServerTakesThisReport() {
        val s = fresh("2026-12-24")
        s.watch("2026-12-24", "travellers", 20)
        s.watch("2026-12-25", "app:youtube", 45)
        mono = 0
        repeat(90) { s.powered(mono, "2026-12-23", 61); mono += 60_000 }
        repeat(600) { s.powered(mono, "2026-12-25", if (it < 300) 71 else 55); mono += 60_000 }
        s.saw("2026-12-25", listOf("kinect", "usb:0d8c:0014:audio", "bt:headband"))
        val f = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools/stats/test/report.json") }.first { it.exists() }
        assertEquals(f.readText().trim(), s.report(about, now).body)
    }

    @Test
    fun turnedOffNothingWaits() {
        val s = fresh()
        s.watch("2026-12-25", "sun", 3)
        s.pause()
        assertEquals("{}", s.days())
        assertFalse(s.news(s.report(about, now)))
    }

    @Test
    fun hoursWithPowerAndTheHottestOfEachDay() {
        val s = fresh("2026-11-01")
        fun on(day: String?, minutes: Int, c: Int) = repeat(minutes) { s.powered(mono, day, c); mono += 60_000 }
        fun health() = s.report(about, now).body.substringAfter("\"health\":").substringBefore(",\"lamp_h")
        assertFalse("health" in s.report(about, now).body)
        on("2026-12-20", 61, 60)
        on(null, 10, 80) // a new day, the clock not known yet
        on("2026-12-22", 1, 50)
        assertEquals("{\"day\":\"2026-12-22\",\"on\":[11,0,60],\"max_c\":[80,0,60]", health())
        assertEquals(s.toText(), UsageStats.fromText(s.toText()).toText())
        on("2027-01-25", 2, 50) // off for a month: known to have been off
        assertEquals("{\"day\":\"2027-01-25\",\"on\":[2${",0".repeat(29)}],\"max_c\":[50${",0".repeat(29)}]", health())
    }

    @Test
    fun beingOnIsNoNews() {
        val s = fresh()
        s.watch("2026-12-25", "sun", 3)
        s.taken(s.report(about, now), "2026-12-25")
        repeat(100) { s.powered(mono, "2026-12-25", 60); mono += 60_000 }
        assertFalse(s.news(s.report(about, now.copy(lampHours = 128))))
        s.pause()
        assertFalse("power" in s.toText())
    }

    @Test
    fun theNameItIsSoldUnder() {
        fun name(vararg p: Pair<String, String>) = ShopName.of { p.toMap()[it].orEmpty() }
        assertEquals("HY450MAX", name("ro.miracast.name" to "HY450MAX", "persist.sys.modelName" to "HY450MAX", "ro.product.model" to "rk3566_rgo"))
        assertEquals("HY300Pro", name("persist.sys.modelName" to "HY300Pro", "ro.product.model" to "adt3"))
        assertEquals("HY300 Pro+", name("ro.miracast.name" to "HY300 Pro+", "ro.product.model" to "ADT-3"))
        assertEquals("HY300HIFI", name("ro.product.ashd.custom" to "HY300HIFI", "ro.product.system.model" to "ADT-3", "ro.product.model" to "ADT-3"))
        assertEquals("ADT-3", name("ro.product.model" to "ADT-3"))
    }

    @Test
    fun whatAUsbDeviceIs() {
        assertEquals("audio", UsbKind.of(listOf(Triple(1, 1, 0), Triple(1, 2, 0), Triple(3, 0, 0))))
        assertEquals("midi", UsbKind.of(listOf(Triple(1, 1, 0), Triple(1, 3, 0))))
        assertEquals("camera", UsbKind.of(listOf(Triple(14, 1, 0), Triple(1, 1, 0))))
        assertEquals("gamepad", UsbKind.of(listOf(Triple(255, 93, 1))))
        assertEquals("other", UsbKind.of(emptyList()))
    }

    // ---- When it is sent -----------------------------------------------------------------------

    private fun sends(minutes: Int, nextS: Int = 0, lit: (Int) -> Boolean): List<Int> {
        val p = ReportPace()
        val out = ArrayList<Int>()
        var news = false
        for (q in 0 until minutes * 4) {
            val now = q * 15_000L
            val on = lit(q / 4)
            p.lamp(now, on)
            if (on) news = true
            if (p.due(now, news, today = out.isNotEmpty())) { out += q / 4; p.ok(now, nextS); news = false }
        }
        return out
    }

    @Test
    fun soonAtFirstThenCalm() = assertEquals(listOf(1, 6, 11, 16, 21, 26, 31, 36, 41, 46, 51, 56, 71, 86, 100), sends(120) { it < 100 })

    @Test
    fun pluggedInAndDarkSaysSoOnce() = assertEquals(listOf(0), sends(600) { false })

    @Test
    fun theServerCanAskForCalm() = assertEquals(listOf(1, 61), sends(100, nextS = 3600) { true })

    @Test
    fun offlineItTriesAgainLessAndLess() {
        val p = ReportPace()
        val tries = ArrayList<Int>()
        for (q in 0 until 60 * 4) { val now = q * 15_000L; p.lamp(now, true); if (p.due(now, true, false)) { tries += q / 4; p.failed(now, false) } }
        assertEquals(listOf(1, 2, 4, 8, 16, 31, 46), tries)
        p.failed(3_600_000, busy = true)
        assertFalse(p.due(3_600_000 + 59 * 60_000, true, false))
    }
}
