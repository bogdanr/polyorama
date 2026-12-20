package io.github.bogdanr.polyorama.core.tutorial

import io.github.bogdanr.polyorama.core.mood.MiniJson
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The tutorials' state machine (SMC-PAD plan PD8): offer once, advance by doing, Try, demo, skip and resume, tips, kept. */
class TutorialStateTest {
    private var now = 1_000_000L
    private val t = TutorialState()
    private fun ev(kind: String, arg: String = "", input: Input? = null) = t.event(TutorialEvent(kind, arg, input), now)
    private fun view() = t.view(now)
    private fun later(ms: Long) { now += ms }

    @Test fun anOfferComesOnceAndLapses() {
        t.arrive(Lessons.MENU_PLACE, Input.REMOTE, emptySet(), now)
        val v = assertNotNull(view())
        assertEquals(TutorialState.Kind.OFFER, v.kind)
        assertEquals("menu", v.lesson)
        assertEquals("tut_offer_ok", v.text)
        later(TutorialState.OFFER_MS + 1)
        assertNull(view(), "ignored for 6 s, it goes")
        t.arrive("", Input.REMOTE, emptySet(), now)
        t.arrive(Lessons.MENU_PLACE, Input.REMOTE, emptySet(), now)
        assertNull(view(), "offered once per input")
        // a new kind of input is offered it again (menu: the first time a new input is used)
        t.arrive(Lessons.MENU_PLACE, Input.DS4, emptySet(), now)
        assertEquals("tut_offer_ok_ds4", view()?.text)
        // on an instrument the pad's offer is a held Stop, pointing at Stop
        val p = TutorialState()
        p.arrive(Lessons.VMS_PLACE, Input.PAD, emptySet(), now)
        assertEquals("tut_offer_stop", p.view(now)?.text)
        assertEquals(Anchor.button("stop"), p.view(now)?.anchor)
    }

    @Test fun aLessonStaysInItsPlace() {
        // owner 2026-12-04: the menu's lesson, taken with a DualShock's ✕, went on inside VMS-1, in the pad's words
        t.arrive(Lessons.MENU_PLACE, Input.DS4, emptySet(), now)
        assertTrue(t.accept(now, Input.DS4))
        assertEquals("tut_menu_move", view()?.text)
        ev("menu.focus"); ev("menu.open")
        assertEquals("tut_menu_back", t.step?.key)
        // VMS-1 opens: the menu's lesson is set aside, silently, and VMS-1's own is offered
        assertTrue(t.moved(Lessons.VMS_PLACE, now))
        assertFalse(t.running); assertEquals("menu", t.setAside?.id)
        assertNull(view(), "no line in the way of VMS-1's offer")
        t.arrive(Lessons.VMS_PLACE, Input.DS4, emptySet(), now)
        assertEquals("tut_offer_ok_ds4", view()?.text)
        assertEquals("vms_first_beat", view()?.lesson)
        // a pad that plays drums there speaks for no other place's lesson
        assertFalse(t.belongs(Lessons.MENU_PLACE) && t.running)
        // back in the menu: the menu's lesson picks up where it was, in its own words
        later(TutorialState.OFFER_MS + 1)
        assertTrue(t.moved(Lessons.MENU_PLACE, now))
        assertEquals("menu", t.lesson?.id); assertEquals("tut_menu_back_ds4", view()?.text)
        assertNull(t.setAside)
        // the pad as a remote is the menu's place too: nothing is set aside there
        assertFalse(t.moved(Lessons.PAD_PLACE, now)); assertTrue(t.running)
    }

    @Test fun anOfferIsTakenInTheWordsOfWhoeverTookIt() {
        t.arrive(Lessons.MENU_PLACE, Input.DS4, emptySet(), now)
        assertTrue(t.accept(now, Input.PAD))
        assertEquals(Input.PAD, t.input)
        assertEquals("tut_menu_move_pad", view()?.text)
    }

    @Test fun aDemoActsOnceAStep() {
        assertTrue(t.start("menu", Input.PAD, emptySet(), now))
        later(TutorialState.DEMO_MS)
        assertEquals(true, t.takeDemo(now)?.acts, "the first time it shows it itself")
        later(TutorialState.DEMO_SHOW_MS); view()
        later(TutorialState.DEMO_MS)
        val again = assertNotNull(t.takeDemo(now))
        assertFalse(again.acts, "after that only where (it hit a drum in VMS-1 every 22 s for minutes)")
        // the next step's demo acts again
        ev("menu.focus", input = Input.PAD)
        later(TutorialState.DEMO_MS)
        assertNull(t.takeDemo(now), "tut_menu_open's pad has no demo")
    }

    @Test fun offersAndTipsStayAwayWhenOff() {
        t.enabled = false
        t.arrive(Lessons.MENU_PLACE, Input.REMOTE, emptySet(), now)
        assertNull(view())
        later(10 * 60_000L)
        assertNull(view(), "no tips either")
        assertTrue(t.start("menu", Input.REMOTE, emptySet(), now), "a lesson asked for still runs")
    }

    @Test fun theMenuLessonAdvancesOnlyByDoing() {
        t.arrive(Lessons.MENU_PLACE, Input.REMOTE, setOf("walls"), now)
        assertTrue(t.accept(now))
        var v = view()!!
        assertEquals(TutorialState.Kind.STEP, v.kind)
        assertEquals("tut_menu_move", v.text)
        assertEquals(Anchor.CARD, v.anchor)
        assertEquals(0, v.step)
        // remote: move, open, back, hide, home, picker, wall (no quick menu: the IR remote has none)
        assertEquals(7, v.steps)
        assertFalse(ev(TutorialEvent.KEY, "OK", Input.REMOTE), "a key alone is not the step's thing")
        assertFalse(ev("menu.open"))
        assertTrue(ev("menu.focus", input = Input.REMOTE))
        v = view()!!
        assertEquals("tut_menu_open", v.text)
        assertEquals(now, v.passedAt)
        for (k in listOf("menu.open", "menu.shown", "menu.hidden", "menu.shown", "menu.picker")) assertTrue(ev(k), k)
        assertEquals("tut_menu_wall", view()!!.text)
        assertTrue(ev("wall"))
        v = view()!!
        assertEquals(TutorialState.Kind.DONE, v.kind)
        assertTrue("menu" in t.done)
        later(TutorialState.LINE_MS + 1)
        assertNull(view())
    }

    @Test fun oneWallLeavesTheWallStepsOutAndThePadGetsItsOwnWords() {
        assertTrue(t.start("menu", Input.PAD, emptySet(), now))
        val v = view()!!
        assertEquals("tut_menu_move_pad", v.text)
        assertEquals(Anchor.pads(10), v.anchor, "the Right pad glows")
        // pad: move, open, back, hide, home, quick, quick close (no wall steps with one wall)
        assertEquals(7, v.steps)
    }

    @Test fun tryThenDemoThenHandBack() {
        t.start("menu", Input.REMOTE, emptySet(), now)
        later(TutorialState.TRY_MS - 1)
        assertFalse(view()!!.trying)
        assertNull(t.takeDemo(now))
        later(2)
        assertEquals("tut_menu_move_try", view()!!.text)
        assertTrue(view()!!.trying)
        later(TutorialState.DEMO_MS - TutorialState.TRY_MS)
        val d = assertNotNull(t.takeDemo(now))
        assertEquals(Demo("key", "RIGHT"), d)
        assertNull(t.takeDemo(now), "once")
        assertTrue(view()!!.demo)
        later(TutorialState.DEMO_SHOW_MS)
        val v = view()!!
        assertFalse(v.demo); assertFalse(v.trying)
        assertEquals("tut_menu_move", v.text, "handed back, timers again")
        later(TutorialState.DEMO_MS)
        assertNotNull(t.takeDemo(now), "and another demo later")
        // the demo's own move finishes the step like anyone's
        assertTrue(ev("menu.focus"))
        // a demo that would change the room only shows where
        later(TutorialState.DEMO_MS)
        assertEquals(Demo("key", "OK", acts = false), t.takeDemo(now))
    }

    @Test fun skipPutsAwayAndStartResumes() {
        t.start("menu", Input.REMOTE, emptySet(), now)
        ev("menu.focus"); ev("menu.open")
        t.skip(now)
        assertEquals(TutorialState.Kind.SKIPPED, view()!!.kind)
        assertFalse(t.running)
        assertEquals(2, t.at["menu"])
        later(TutorialState.LINE_MS + 1)
        assertNull(view())
        t.start("menu", Input.REMOTE, emptySet(), now)
        assertEquals("tut_menu_back", view()!!.text, "picked up where it was")
        repeat(3) { ev(listOf("menu.shown", "menu.hidden", "menu.shown")[it]) }
        assertTrue("menu" in t.done)
        assertNull(t.at["menu"])
        t.start("menu", Input.REMOTE, emptySet(), now)
        assertEquals("tut_menu_move", view()!!.text, "a finished lesson replays from the start")
    }

    @Test fun wordsFollowTheInputInUse() {
        t.start("menu", Input.REMOTE, emptySet(), now)
        ev("menu.focus"); ev("menu.open"); ev("menu.shown"); ev("menu.hidden"); ev("menu.shown")
        // one wall, remote: done
        assertTrue("menu" in t.done)
        val u = TutorialState()
        u.start("menu", Input.REMOTE, emptySet(), now)
        u.event(TutorialEvent("menu.focus", input = Input.PAD), now)
        assertEquals("tut_menu_open_pad", u.view(now)!!.text)
        assertEquals(Input.PAD, u.input)
        assertEquals(7, u.view(now)!!.steps, "the pad's steps: the quick menu's come in")
        // a DualShock falls back to the remote's words where it has none of its own
        u.event(TutorialEvent("menu.open", input = Input.DS4), now)
        assertEquals("tut_menu_back_ds4", u.view(now)!!.text)
    }

    @Test fun stepsLeftOutByWhatThePlaceHas() {
        // the jam lesson's Play step is left out while the beat runs already
        t.start(Lessons.VMS_JAMMING.id, Input.PAD, setOf("vms.playing"), now)
        assertEquals("tut_jam_new", view()!!.text)
        // the pad: a copy, the first pattern again, a mute, the volume, undo
        assertEquals(5, view()!!.steps)
        val u = TutorialState()
        u.start(Lessons.VMS_JAMMING.id, Input.REMOTE, emptySet(), now)
        assertEquals("tut_jam_play", u.view(now)!!.text)
        assertEquals(4, u.view(now)!!.steps, "the remote has no undo step")
        // the pad remote lesson: no wall step alone, no favourite step without one
        val p = TutorialState()
        p.start("pad", Input.PAD, setOf("fav"), now)
        assertEquals(8, p.view(now)!!.steps)
    }

    /** PAD BANK (pad layout plan VP8): the step that asks for it, and the one that brings a pad left on its steps back. */
    @Test fun padBankIsAskedForWhereThePadsAre() {
        val pad = { caps: Set<String> -> Lessons.VMS_FIRST_BEAT.steps(Input.PAD, caps).map { it.key } }
        assertEquals(listOf("tut_vms_hit", "tut_vms_bank", "tut_vms_beat", "tut_vms_bass_mode", "tut_vms_bass_steps", "tut_vms_listen", "tut_vms_cutoff", "tut_vms_stop"),
            pad(emptySet()))
        assertEquals(listOf("tut_vms_bank_play", "tut_vms_hit", "tut_vms_beat", "tut_vms_bass_mode", "tut_vms_bass_steps", "tut_vms_listen", "tut_vms_cutoff", "tut_vms_stop"),
            pad(setOf(PadWatch.CAP_SECOND)), "on its second bank: back to play first; eight steps either way, so the dots stay")
        // no other input ever gets a pad's step, wherever the pad's bank is
        for (i in listOf(Input.REMOTE, Input.DS4, Input.PHONE)) for (caps in listOf(emptySet(), setOf(PadWatch.CAP_SECOND)))
            assertTrue(Lessons.VMS_FIRST_BEAT.steps(i, caps).none { it.key.contains("bank") || it.key == "tut_vms_bass_steps" || it.key == "tut_vms_listen" }, i.id)
        // it is done by PAD BANK alone, to the bank it asks for
        t.start(Lessons.VMS_FIRST_BEAT.id, Input.PAD, emptySet(), now)
        ev("vms.hit", input = Input.PAD); ev("vms.hit", input = Input.PAD)
        assertEquals("tut_vms_bank", view()!!.text)
        assertEquals(Anchor.button("bank"), view()!!.anchor)
        assertFalse(ev("pad.bank", "0", Input.PAD)); assertFalse(ev("pad.button", "bank", Input.PAD)); assertFalse(ev("pad.mode", "pad_v_bass", Input.PAD))
        later(TutorialState.DEMO_MS)
        assertNull(t.takeDemo(now), "the button sends nothing and takes nothing: the wall cannot show it by doing it")
        assertTrue(ev("pad.bank", "1", Input.PAD))
        assertEquals("tut_vms_beat_pad", view()!!.text)
        later(TutorialState.DEMO_MS)
        assertEquals(Demo("step", "13"), t.takeDemo(now), "the wall writes one step itself, in the pads' second bank")
    }

    @Test fun countsAndArgs() {
        t.start("pad", Input.PAD, emptySet(), now)
        assertEquals(Anchor.pads(13, 8, 10, 5), view()!!.anchor)
        assertFalse(ev("pad.pad", "pad_r_ok"))
        assertFalse(ev("pad.pad", "pad_r_up"))
        assertFalse(ev("pad.pad", "pad_r_left"))
        assertTrue(ev("pad.pad", "pad_r_down"), "three arrow pads")
        assertEquals("tut_pad_ok", view()!!.text)
    }

    @Test fun tipsOnceEveryTenMinutesUntilFound() {
        t.offered += "${Lessons.VMS_FIRST_BEAT.id}|pad"     // offered before: only the tips now
        t.coach.found += "pad_help_vms"                      // the help's tip has its own test
        t.coach.found += "pad_menu_vms"                      // and so has the menu's
        t.arrive(Lessons.VMS_PLACE, Input.PAD, emptySet(), now)
        assertNull(view())
        later(180_000)
        val v = assertNotNull(view())
        assertEquals(TutorialState.Kind.TIP, v.kind)
        assertEquals("tut_tip_vms_session", v.text)
        later(Coach.SHOW_MS + 1)
        assertNull(view())
        later(60_000)
        assertNull(view(), "not again within 10 minutes")
        later(Coach.EVERY_MS)
        assertEquals("tut_tip_vms_session", view()?.text)
        later(Coach.SHOW_MS + 1)
        ev("pad.mode", "pad_v_session", Input.PAD)
        later(Coach.EVERY_MS)
        // found: that tip never again; the next is Songs', until someone has been there
        assertEquals("tut_tip_vms_songs", view()?.text)
        later(Coach.SHOW_MS + 1)
        ev("pad.mode", "pad_v_songs", Input.PAD)
        later(Coach.EVERY_MS)
        // the jam lesson's offer waits for the first beat's lesson
        assertNull(view())
        t.done += Lessons.VMS_FIRST_BEAT.id
        val o = assertNotNull(view())
        assertEquals(TutorialState.Kind.OFFER, o.kind)
        assertEquals(Lessons.VMS_JAMMING.id, o.lesson)
        assertTrue(t.accept(now))
        assertEquals(Lessons.VMS_JAMMING.id, t.lesson?.id)
    }

    /** The pad's help (< and > together) is told once, anywhere the pad plays, until it has been opened once. */
    @Test fun theHelpsTipUntilTheHelpWasOpened() {
        t.offered += "${Lessons.SYNTH_FIRST_SONG.id}|pad"
        t.arrive(Lessons.SYNTH_PLACE, Input.PAD, emptySet(), now)
        later(60_000)
        assertNull(view())
        later(30_000)
        assertEquals("tut_tip_pad_help", view()?.text)
        later(Coach.SHOW_MS + 1)
        ev("pad.help", "synth", Input.PAD)
        later(Coach.EVERY_MS)
        assertTrue(view()?.text != "tut_tip_pad_help", "opened once: never again")
        t.offered += "${Lessons.VMS_FIRST_BEAT.id}|pad"
        t.arrive(Lessons.VMS_PLACE, Input.PAD, emptySet(), now)
        later(100_000)
        assertNull(view(), "nor in VMS-1")
    }

    /** PD9: `<` held for the menu is told once in VMS-1 and once in the synth, until it was used once. */
    @Test fun theMenusTipUntilItWasUsed() {
        t.offered += "${Lessons.SYNTH_FIRST_SONG.id}|pad"
        t.offered += "${Lessons.VMS_FIRST_BEAT.id}|pad"
        t.coach.found += listOf("pad_help_synth", "pad_help_vms", "synth_session", "vms_session", "vms_songs", "vms_jam")
        t.arrive(Lessons.SYNTH_PLACE, Input.PAD, emptySet(), now)
        later(230_000)
        assertNull(view())
        later(10_000)
        assertEquals("tut_tip_pad_menu", view()?.text)
        later(Coach.SHOW_MS + 1)
        ev("pad.menu", "synth", Input.PAD)
        t.arrive(Lessons.VMS_PLACE, Input.PAD, emptySet(), now)
        later(300_000)
        assertNull(view(), "used once: not in VMS-1 either")
    }

    /** The pad lesson shows the help before the pad leaves the menu (Rec opens VMS-1, a favourite may too). */
    @Test fun thePadLessonShowsTheHelp() {
        t.start("pad", Input.PAD, setOf("walls"), now)
        ev("pad.pad", "pad_r_up"); ev("pad.pad", "pad_r_up"); ev("pad.pad", "pad_r_up")
        ev("pad.pad", "pad_r_ok"); ev("pad.pad", "pad_r_back"); ev("pad.knob", "pad_r_volume"); ev("wall")
        val v = assertNotNull(view())
        assertEquals("tut_pad_help", v.text)
        assertEquals(Anchor("button", "prev,next"), v.anchor)
        assertTrue(ev("pad.help", "remote", Input.PAD))
        // PD9: `<` held 3 s, the menu from anywhere
        assertEquals("tut_pad_menu", view()!!.text)
        assertEquals(Anchor("button", "prev"), view()!!.anchor)
        assertTrue(ev("pad.menu", "remote", Input.PAD))
        assertEquals("tut_pad_vms", view()!!.text)
    }

    @Test fun keptAndLoaded() {
        t.start("menu", Input.REMOTE, emptySet(), now)
        ev("menu.focus")
        t.skip(now)
        t.done += "pad"
        t.offered += "menu|remote"
        t.coach.found += "pad_volume"
        t.coach.shownAt["vms_session"] = 123L
        val text = MiniJson.write(t.toJson())
        val u = TutorialState()
        u.load(MiniJson.obj(text))
        assertEquals(setOf("pad"), u.done)
        assertEquals(mapOf("menu" to 1), u.at)
        assertEquals(setOf("menu|remote"), u.offered)
        assertEquals(setOf("pad_volume"), u.coach.found)
        assertEquals(123L, u.coach.shownAt["vms_session"])
        assertEquals(text, MiniJson.write(u.toJson()), "a round trip writes the same text")
        val list = u.list()
        assertEquals(Lessons.ALL.map { it.id }, list.map { it["id"] })
        assertEquals(true, list.first { it["id"] == "pad" }["done"])
        assertEquals(1, list.first { it["id"] == "menu" }["at"])
    }

    @Test fun lessonsAreShortAndEveryWordIsWrittenInBothLanguages() {
        for (l in Lessons.ALL) for (i in l.inputs) {
            val n = l.steps(i, setOf("walls", "fav")).size
            assertTrue(n in 4..9, "${l.id} for ${i.id}: $n steps")
        }
        val res = File("../agent/src/main/res")
        for (dir in listOf("values", "values-ro")) {
            val xml = File(res, "$dir/strings.xml").readText()
            val names = Regex("<string name=\"([a-z0-9_]+)\"").findAll(xml).map { it.groupValues[1] }.toSet()
            val missing = Lessons.keys().filter { it !in names }
            assertTrue(missing.isEmpty(), "$dir lacks ${missing.joinToString()}")
            // one short line each: no lesson line runs past what the card holds at 36 px
            for (k in Lessons.keys().filter { !it.endsWith("_about") }) {
                val text = Regex("<string name=\"$k\">([^<]*)</string>").find(xml)?.groupValues?.get(1) ?: continue
                assertTrue(text.length <= 60, "$dir $k is ${text.length} long: $text")
            }
        }
    }

    /** A DualShock names its own buttons wherever a line names one (✕ for OK, ○ for Back), its Try line too; the arrows stay the remote's. */
    @Test fun aDualShockHasItsOwnWords() {
        val beat = Lessons.VMS_FIRST_BEAT.steps.associateBy { it.key }
        assertEquals("tut_vms_hit_ds4", beat.getValue("tut_vms_hit").text(Input.DS4))
        assertEquals("tut_vms_hit_try_ds4", beat.getValue("tut_vms_hit").tryText(Input.DS4))
        assertEquals("tut_vms_play_ds4", beat.getValue("tut_vms_play").text(Input.DS4))
        assertEquals("tut_vms_cursor", beat.getValue("tut_vms_cursor").text(Input.DS4), "◀ ▶ are the same on both")
        assertEquals("tut_vms_hit_try", beat.getValue("tut_vms_hit").tryText(Input.PHONE), "the phone's Try is the remote's")
        assertEquals("tut_vms_hit_try_pad", beat.getValue("tut_vms_hit").tryText(Input.PAD))
        val menu = Lessons.MENU.steps.associateBy { it.key }
        assertEquals("tut_menu_back_try_ds4", menu.getValue("tut_menu_back").tryText(Input.DS4))
        assertEquals("tut_menu_move_try", menu.getValue("tut_menu_move").tryText(Input.DS4))
        // every line a DualShock gets for a step that names OK says ✕, never OK
        val res = File("../agent/src/main/res/values/strings.xml").readText()
        for (l in Lessons.ALL.filter { Input.DS4 in it.inputs }) for (st in l.steps(Input.DS4, setOf("walls", "fav"))) for (k in listOf(st.text(Input.DS4), st.tryText(Input.DS4))) {
            val text = Regex("<string name=\"$k\">([^<]*)</string>").find(res)?.groupValues?.get(1) ?: continue
            assertFalse(Regex("\\bOK\\b").containsMatchIn(text) || text.contains("Back"), "${l.id} $k says the remote's button to a DualShock: $text")
        }
    }
}
