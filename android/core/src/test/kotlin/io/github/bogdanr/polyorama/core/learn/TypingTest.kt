package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.typing.Finger
import io.github.bogdanr.polyorama.core.learn.typing.Game
import io.github.bogdanr.polyorama.core.learn.typing.KeyMap
import io.github.bogdanr.polyorama.core.learn.typing.KeySum
import io.github.bogdanr.polyorama.core.learn.typing.Keyboard
import io.github.bogdanr.polyorama.core.learn.typing.Ladder
import io.github.bogdanr.polyorama.core.learn.typing.Tune
import io.github.bogdanr.polyorama.core.learn.typing.TypeRun
import io.github.bogdanr.polyorama.core.learn.typing.TypeTexts
import io.github.bogdanr.polyorama.core.learn.typing.Typed
import io.github.bogdanr.polyorama.core.learn.typing.TypingCoach
import io.github.bogdanr.polyorama.core.learn.typing.TypingState
import io.github.bogdanr.polyorama.core.photos.Rng
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypingTest {
    // Android keycodes (KeyEvent.KEYCODE_*)
    private val A = 29; private val S = 47; private val T = 48; private val I = 37; private val Q = 45; private val F = 34
    private val LB = 71; private val RB = 72; private val SEMI = 74; private val APOS = 75; private val BSL = 73
    private val ONE = 8; private val SLASH = 76; private val COMMA = 55

    @Test fun keymapStandardAndProgrammersAtOnce() {
        assertEquals('a', KeyMap.charOf(A, 0))
        assertEquals('A', KeyMap.charOf(A, KeyMap.META_SHIFT))
        assertEquals('A', KeyMap.charOf(A, KeyMap.META_CAPS))
        assertEquals('a', KeyMap.charOf(A, KeyMap.META_CAPS or KeyMap.META_SHIFT))
        // Standard positions
        assertEquals('ă', KeyMap.charOf(LB, 0)); assertEquals('î', KeyMap.charOf(RB, 0))
        assertEquals('ș', KeyMap.charOf(SEMI, 0)); assertEquals('ț', KeyMap.charOf(APOS, 0)); assertEquals('â', KeyMap.charOf(BSL, 0))
        assertEquals('Ș', KeyMap.charOf(SEMI, KeyMap.META_SHIFT))
        // Programmers: AltGr
        assertEquals('ă', KeyMap.charOf(A, KeyMap.META_ALT_RIGHT)); assertEquals('â', KeyMap.charOf(Q, KeyMap.META_ALT_RIGHT))
        assertEquals('î', KeyMap.charOf(I, KeyMap.META_ALT_RIGHT)); assertEquals('ș', KeyMap.charOf(S, KeyMap.META_ALT_RIGHT))
        assertEquals('Ț', KeyMap.charOf(T, KeyMap.META_ALT_RIGHT or KeyMap.META_SHIFT))
        assertNull(KeyMap.charOf(F, KeyMap.META_ALT_RIGHT))
        assertEquals('!', KeyMap.charOf(ONE, KeyMap.META_SHIFT)); assertEquals('1', KeyMap.charOf(ONE, 0))
        assertEquals('?', KeyMap.charOf(SLASH, KeyMap.META_SHIFT)); assertEquals(',', KeyMap.charOf(COMMA, 0))
        assertEquals(' ', KeyMap.charOf(KeyMap.SPACE, 0))
        assertNull(KeyMap.charOf(A, KeyMap.META_CTRL))
        assertNull(KeyMap.charOf(KeyMap.ENTER, 0))
    }

    @Test fun fingersAreTouchTyping() {
        assertEquals(Finger.L_INDEX, Keyboard.fingerOf('f')); assertEquals(Finger.R_INDEX, Keyboard.fingerOf('j'))
        assertEquals(Finger.L_PINKY, Keyboard.fingerOf('a')); assertEquals(Finger.R_PINKY, Keyboard.fingerOf('ș'))
        assertEquals(Finger.R_PINKY, Keyboard.fingerOf('ă')); assertEquals(Finger.R_PINKY, Keyboard.fingerOf('â'))
        assertEquals(Finger.L_INDEX, Keyboard.fingerOf('b')); assertEquals(Finger.R_INDEX, Keyboard.fingerOf('n'))
        assertEquals(Finger.R_MIDDLE, Keyboard.fingerOf(',')); assertEquals(Finger.THUMB, Keyboard.fingerOf(' '))
        assertEquals(Finger.L_PINKY, Keyboard.fingerOf('1')); assertEquals(Finger.R_PINKY, Keyboard.fingerOf('-'))
        assertEquals(Finger.R_PINKY, Keyboard.shiftFinger('A')); assertEquals(Finger.L_PINKY, Keyboard.shiftFinger('J'))
        assertEquals('ș', Keyboard.lower('Ş')); assertEquals('t', Keyboard.base('ț'))
    }

    @Test fun everyTextCanBeTypedOnTheBoard() {
        val all = TypeTexts.WORDS + TypeTexts.STORIES.flatMap { it.sentences } + TypeTexts.RACES.map { it.text } + TypeTexts.PLACE
        for (s in all) for (c in s) {
            assertNotNull(Keyboard.keyOf(c), "no key for '$c' in \"$s\"")
            assertFalse(c in "şţŞŢ", "cedilla in \"$s\" (Romanian takes the comma below)")
        }
        // The placement text has every letter of the ladder.
        for (c in Ladder.ORDER) assertTrue(TypeTexts.PLACE.lowercase().contains(c), "placement lacks $c")
        assertEquals(31, Ladder.ORDER.length)
        assertEquals(Ladder.ORDER.length, Ladder.ORDER.toSet().size)
    }

    @Test fun aSlipWaitsAndCostsTheWordsPoint() {
        val r = TypeRun("la sa")
        assertEquals(TypeRun.Hit.RIGHT, r.type('l', 0))
        assertEquals(TypeRun.Hit.SLIP, r.type('k', 100))
        assertEquals('k', r.wrong)
        assertEquals(1, r.pos)            // the cursor waited
        r.type('a', 300); r.type(' ', 600); r.type('s', 900)
        assertEquals(TypeRun.Hit.DONE, r.type('a', 1200))
        assertTrue(r.done)
        assertEquals(2, r.spans.size)
        assertFalse(r.clean(0)); assertTrue(r.clean(1))
        assertEquals(1, r.points)
        assertEquals(1200, r.ms)
        assertEquals(4 * 60_000.0 / 1200, r.cpm(), 1e-9)
        assertEquals(5.0 / 6, r.accuracy(), 1e-9)
        val k = r.keyStats()
        assertEquals(1, k['a']!!.misses)      // the slip came while 'a' was wanted
        assertEquals(0, k['l']!!.misses)
    }

    @Test fun keyTimesAreCleanOnly() {
        val r = TypeRun("fjfj", TypeRun.Units.CHARS)
        r.type('f', 0); r.type('j', 400); r.type('d', 500); r.type('f', 900); r.type('j', 1200)
        val k = r.keyStats()
        assertEquals(1, k['f']!!.misses)                         // the slip waited on the second f
        assertTrue(k['f']!!.times.isEmpty())                     // that f had a slip: no time
        assertEquals(listOf(400L), k['j']!!.times)               // and the j after it neither (the rhythm broke)
        assertEquals(3, r.points)
    }

    @Test fun unknownDiacriticsAndCapitalsAreForgivenUntilTaught() {
        val r = TypeRun("Măr", known = setOf('m', 'a', 'r'), caseFree = true)
        assertEquals(TypeRun.Hit.RIGHT, r.type('m', 0))
        assertEquals(TypeRun.Hit.RIGHT, r.type('a', 10))     // ă not taught: a does
        assertEquals(TypeRun.Hit.DONE, r.type('r', 20))
        val strict = TypeRun("Măr", known = setOf('m', 'a', 'r', 'ă'), caseFree = false)
        assertEquals(TypeRun.Hit.SLIP, strict.type('m', 0))
        assertEquals(TypeRun.Hit.RIGHT, strict.type('M', 0))
        assertEquals(TypeRun.Hit.SLIP, strict.type('a', 10))   // ă taught: it must be ă
        assertEquals(TypeRun.Hit.RIGHT, strict.type('ă', 20))
        assertTrue(TypeRun("ș").accepts('ș', 'ş'))
    }

    private fun run(st: TypingState, game: Game, keys: Map<Char, KeySum>, t: Long, text: String = "w", targetMs: Long = 1500) =
        st.apply(Typed(t, "kid", game, text, targetMs, 40, 1, 20_000, 8, 10, keys), t / 86_400_000L)

    private fun good(cs: String) = cs.associateWith { KeySum(20, 0, 600, 19) }

    @Test fun oneNewKeyARunOnlyWhenEveryOpenKeyIsConfident() {
        val st = TypingState()
        assertEquals(Game.HANDS, TypingCoach.suggest(st, guest = false).first())   // a child's first time: the home row
        // Before any run the start keys already show as open (seen on p6: a new person's board was all dark).
        assertEquals("learning", st.state('f')); assertEquals("learning", st.state('K')); assertEquals("new", st.state('s'))
        assertEquals("learning", st.state(' ')); assertEquals("new", st.state(',')); assertEquals("new", st.state('1'))
        // Meteori forced early (a test profile) with no vowel open: the letters themselves, never a crash.
        assertTrue(TypeTexts.words(st, 5, Rng(3)).all { it.length == 1 && it[0] in "fjdk" })
        run(st, Game.FLY, good("fj"), 1000)
        assertEquals(Game.FLY, TypingCoach.suggest(st, guest = false).first())
        assertEquals(Ladder.START, st.known)                 // the first run opens the start
        run(st, Game.FLY, good("fj"), 2000)
        assertEquals(Ladder.START, st.known)                 // d and k not owned yet
        run(st, Game.FLY, good("fjdk"), 3000)
        assertEquals(Ladder.START + 1, st.known)
        assertEquals('s', st.newKey)
        assertTrue(st.handsOwed)
        assertEquals(Game.HANDS, TypingCoach.suggest(st, guest = false).first())
        run(st, Game.HANDS, mapOf('s' to KeySum(5, 0, 900, 4)), 4000)
        assertFalse(st.handsOwed)
        // s pressed only 5 times: not confident, so nothing more opens even with the others perfect
        run(st, Game.FLY, good("fjdk"), 5000)
        assertEquals(Ladder.START + 1, st.known)
        // a slow key holds the ladder back
        run(st, Game.FLY, good("fjdk") + ('s' to KeySum(30, 0, 2500, 29)), 6000)
        assertEquals(Ladder.START + 1, st.known)
        assertEquals("learning", st.state('s')); assertEquals("owned", st.state('f')); assertEquals("new", st.state('l'))
    }

    @Test fun aGuestIsPlacedByTheirFirstMinute() {
        val st = TypingState()
        assertEquals(listOf(Game.PLACE), TypingCoach.suggest(st, guest = true))
        val keys = Ladder.ORDER.take(12).associate { it to KeySum(3, 0, 250, 2) } + (Ladder.ORDER[12] to KeySum(2, 2, 250, 1))
        run(st, Game.PLACE, keys, 1000, TypeTexts.PLACE, targetMs = 400)
        assertTrue(st.placed)
        assertEquals(12, st.known)
        assertNull(st.newKey)                                  // placed past the start: no hands owed
        assertTrue(Game.METEOR in TypingCoach.suggest(st, guest = true))
    }

    @Test fun racesKeepTheAccurateBestAndStoriesTheirPlace() {
        val st = TypingState()
        run(st, Game.FLY, good("fj"), 0)
        st.apply(Typed(1000, "kid", Game.RACE, "race:graba", 400, 20, 0, 10_000, 3, 3, emptyMap(), LongArray(20) { it * 500L }), 0)
        val b = st.best.getValue("graba")
        assertEquals(19 * 6.0, b.cpm, 1e-9)
        st.apply(Typed(2000, "kid", Game.RACE, "race:graba", 400, 20, 10, 5_000, 0, 3, emptyMap()), 0)   // faster, sloppy
        assertEquals(19 * 6.0, st.best.getValue("graba").cpm, 1e-9)
        assertEquals(19 * 6.0, st.days.getValue(0).bestCpm, 1e-9)                // the sloppy one is no day's best either
        st.apply(Typed(2500, "kid", Game.FLY, "w", 400, 40, 0, 1_000, 40, 40, emptyMap()), 0)   // letters at 2340/min: not a typing speed
        assertEquals(19 * 6.0, st.days.getValue(0).bestCpm, 1e-9)
        st.apply(Typed(3000, "kid", Game.STORY, "story:fulg:0", 400, 20, 0, 5_000, 4, 4, emptyMap()), 0)
        st.apply(Typed(4000, "kid", Game.STORY, "story:fulg:1", 400, 20, 0, 5_000, 4, 4, emptyMap()), 0)
        assertEquals(2, st.story["fulg"])
        assertEquals("fulg" to 2, TypeTexts.nextStory(st).let { it.first.id to it.second })
        st.story["fulg"] = 8
        assertEquals("racheta" to 0, TypeTexts.nextStory(st).let { it.first.id to it.second })
        assertEquals(TypeTexts.story("fulg")!!.sentences[1], TypeTexts.sentence(TypeTexts.story("fulg")!!, 9))
    }

    @Test fun theLogKeepsARunWordForWord() {
        val t = Typed(1_765_000_000_000, "abcd1234", Game.RACE, "race:graba", 400, 20, 2, 9_876, 3, 3,
            mapOf('a' to KeySum(4, 1, 320, 3), 'ș' to KeySum(1, 0, 0, 0), ' ' to KeySum(2, 0, 200, 2)),
            longArrayOf(0, 180, 360, 1000, 1001))
        val line = LogCodec.encode(Rec.Typed(7, t))
        assertFalse(line.contains('\n'))
        val back = LogCodec.decode(line) as Rec.Typed
        assertEquals(7, back.seq)
        assertEquals(t, back.t)
        assertNull(LogCodec.decode("T\t1\t2\tkid\tnope\tw\t1\t1\t1\t1\t1\t1\t\t"))
        // Progress replays it into the child's typing state.
        val p = Progress.rebuild(listOf("w1" to back), ZoneOffset.UTC)
        assertEquals(1, p.kids.getValue("abcd1234").typing.runs)
    }

    @Test fun wordsUseOnlyOpenLetters() {
        val st = TypingState()
        run(st, Game.FLY, good("fj"), 0)
        repeat(4) { st.apply(Typed(1000L + it, "kid", Game.FLY, "w", 1500, 40, 0, 20_000, 8, 10, good(Ladder.ORDER.take(Ladder.START + it))), 0) }
        val open = Ladder.letters(st.known)
        val ws = TypeTexts.words(st, 40, Rng(1))
        assertEquals(40, ws.size)
        for (w in ws) assertTrue(w.all { it in open }, "$w uses a closed letter (open: $open)")
        val ls = TypeTexts.letters(st, 50, Rng(2))
        assertTrue(ls.all { it in open })
        assertFalse(Regex("(.)\\1\\1").containsMatchIn(ls))
        // With 8 letters open there are real words (the home row's first words).
        val st8 = TypingState()
        run(st8, Game.FLY, good("fj"), 0)
        while (st8.known < 8) st8.apply(Typed(st8.runs * 1000L, "kid", Game.FLY, "w", 1500, 40, 0, 20_000, 8, 10, good(Ladder.ORDER.take(st8.known))), 0)
        assertTrue(TypeTexts.WORDS.count { w -> w.all { it in Ladder.letters(8) } } >= TypeTexts.MIN_BANK)
    }

    @Test fun tunesAreParsedAndLoop() {
        assertEquals(66, Tune.midi("F#4")); assertEquals(60, Tune.midi("C4")); assertEquals(70, Tune.midi("Bb4")); assertEquals(38, Tune.midi("D2"))
        assertEquals(4, Tune.ALL.size)
        assertEquals(2, Tune.ALL.count { it.electro })
        for (t in Tune.ALL) {
            assertTrue(t.length >= 20, t.id)
            assertEquals(t.note(0), t.note(t.length))
            if (t.electro) assertTrue(t.bassAt(0) > 0) else assertEquals(0, t.bassAt(0))
        }
        assertEquals(Tune.midi("F#4"), Tune.ODE.note(0))
        assertEquals(Tune.midi("A5"), Tune.TOCCATA.note(0))
    }

    @Test fun guestsAndThePack() {
        val g = Guest("gx12ab34", "Ioana Maria", 3, 1_765_000_000_000)
        assertEquals(g, Guest.decode(g.id, g.encode()))
        assertNull(Guest.decode("gx12ab34", "accent=1"))
        assertTrue(Guest.stale(g, g.lastMs + 366 * 86_400_000L))
        assertFalse(Guest.stale(g, g.lastMs + 30 * 86_400_000L))
        assertEquals(Release.RELEASED, Releases.decode(null).state(Pack.TYPING))
        val r = Releases.decode("typing=preview")
        assertEquals(Release.PREVIEW, r.state(Pack.TYPING))
        assertTrue(r.encode().contains("typing=preview"))
        assertEquals(Release.RELEASED, Releases.decode(r.with(Pack.TYPING, Release.RELEASED).encode()).state(Pack.TYPING))
    }
}

class TypingProgressTest {
    private fun run(st: TypingState, keys: Map<Char, io.github.bogdanr.polyorama.core.learn.typing.KeySum>, t: Long, targetMs: Long = 1000) =
        st.apply(Typed(t, "kid", Game.FLY, "w", targetMs, 40, 1, 20_000, 8, 10, keys), 0)

    @Test fun eachOpenKeySaysHowFarItIsAndWhatHoldsItBack() {
        val st = TypingState()
        // Before any run: the start keys, nothing done, the next key is S.
        assertEquals(listOf('f', 'j', 'd', 'k'), st.progress().map { it.key })
        assertTrue(st.progress().all { it.frac == 0f && it.need == io.github.bogdanr.polyorama.core.learn.typing.Need.PRACTICE })
        assertEquals('s', st.nextKey)
        // A child's numbers: J 87 % right, all ~1.3 s against a 1.0 s goal.
        val ks = io.github.bogdanr.polyorama.core.learn.typing.KeySum::class
        run(st, mapOf('f' to io.github.bogdanr.polyorama.core.learn.typing.KeySum(50, 0, 1300, 49),
            'j' to io.github.bogdanr.polyorama.core.learn.typing.KeySum(53, 8, 1400, 50),
            'd' to io.github.bogdanr.polyorama.core.learn.typing.KeySum(50, 0, 700, 49),
            'k' to io.github.bogdanr.polyorama.core.learn.typing.KeySum(50, 0, 1250, 49)), 1000)
        // Since 2026-12-20 1.3 s is fast enough for single letters (bar: 2 × the goal, 1.3 × his median): only J's
        // accuracy holds him back.
        val pr = st.progress().associateBy { it.key }
        assertEquals(1657.5, st.barMs(), 1e-9)
        assertEquals(io.github.bogdanr.polyorama.core.learn.typing.Need.NONE, pr.getValue('f').need)
        assertEquals(1f, pr.getValue('d').frac)                              // owned
        assertEquals(io.github.bogdanr.polyorama.core.learn.typing.Need.NONE, pr.getValue('d').need)
        assertEquals(io.github.bogdanr.polyorama.core.learn.typing.Need.CAREFUL, pr.getValue('j').need)
        assertTrue(pr.getValue('j').frac in 0.5f..0.97f, pr.toString())
        // Closed games and the keys they open at.
        assertEquals(listOf(Game.METEOR, Game.HACK, Game.FREE, Game.STORY, Game.RACE), Ladder.closed(4))
        assertEquals(listOf(Game.STORY, Game.RACE), Ladder.closed(8))
        assertEquals(emptyList(), Ladder.closed(Ladder.STORY_AT))
        assertEquals(8, Ladder.opensAt(Game.METEOR))
        ks.hashCode()
    }

    private fun k(hits: Int, misses: Int, ms: Long) = io.github.bogdanr.polyorama.core.learn.typing.KeySum(hits, misses, ms, hits - 1)

    @Test fun theChildrenMoveOnWhenAccurateNotWhenAsFastAsText() {
        // A child after 750 presses of f j d k: 92-96 % right, 1.1-1.9 s a key, goal 1.0 s. Now: S opens.
        val older = TypingState()
        run(older, mapOf('f' to k(176, 7, 1502), 'j' to k(193, 16, 1509), 'd' to k(210, 18, 1907), 'k' to k(173, 11, 1127)), 1000)
        assertEquals(Ladder.START, older.known)
        run(older, mapOf('f' to k(20, 1, 1500), 'j' to k(20, 1, 1500), 'd' to k(20, 1, 1900), 'k' to k(20, 1, 1100)), 2000)
        assertEquals(Ladder.START + 1, older.known, older.progress().toString())
        // A child (goal 1.5 s): D right only 76 %, K 82 %: accuracy first, he stays on the home keys.
        val younger = TypingState()
        val rk = mapOf('f' to k(86, 13, 1564), 'j' to k(116, 7, 1929), 'd' to k(123, 40, 1404), 'k' to k(107, 24, 1414))
        run(younger, rk, 1000, 1500); run(younger, rk, 2000, 1500)
        assertEquals(Ladder.START, younger.known)
        assertEquals(io.github.bogdanr.polyorama.core.learn.typing.Need.CAREFUL, younger.progress().first { it.key == 'd' }.need)
        // A key far behind the others is held back even under the age's bar (no lagging key).
        val lag = TypingState()
        val lk = mapOf('f' to k(30, 0, 800), 'j' to k(30, 0, 800), 'd' to k(30, 0, 800), 'k' to k(30, 0, 1900))
        run(lag, lk, 1000); run(lag, lk, 2000)
        assertEquals(Ladder.START, lag.known)
        // Practice is enough too: 150 right presses, 85 % right, whatever the speed.
        val slow = TypingState()
        val sk = mapOf('f' to k(160, 20, 3500), 'j' to k(160, 20, 3500), 'd' to k(160, 20, 3500), 'k' to k(160, 20, 3500))
        run(slow, sk, 1000); run(slow, sk, 2000)
        assertEquals(Ladder.START + 1, slow.known)
    }

    @Test fun anAdultWhoTouchTypesIsPlacedByTheMinuteAndNotHeldBackInLetters() {
        // Bogdan 2026-12-12 (goal 400 ms): most letters 150-400 ms, F once at 1.6 s, L 4 right 3 slips; overall 92 %.
        val keys = Ladder.ORDER.associateWith { io.github.bogdanr.polyorama.core.learn.typing.KeySum(3, 0, 300, 2) } +
            mapOf('f' to io.github.bogdanr.polyorama.core.learn.typing.KeySum(1, 0, 1643, 1),
                'l' to io.github.bogdanr.polyorama.core.learn.typing.KeySum(4, 3, 1093, 3))
        assertEquals(Ladder.ORDER.length, Ladder.placed(keys, 400))
        // A slow minute or a sloppy one still starts at the home row.
        assertEquals(Ladder.START, Ladder.placed(Ladder.ORDER.associateWith { io.github.bogdanr.polyorama.core.learn.typing.KeySum(3, 0, 900, 2) }, 400))
        assertEquals(Ladder.START, Ladder.placed(Ladder.ORDER.associateWith { io.github.bogdanr.polyorama.core.learn.typing.KeySum(3, 1, 300, 2) }, 400))
        // Licurici today: 0.6-0.95 s a letter at a 400 ms goal: S opens.
        val st = TypingState()
        val lk = mapOf('f' to k(30, 0, 1130), 'j' to k(30, 0, 800), 'd' to k(30, 0, 600), 'k' to k(30, 1, 950))
        run(st, lk, 1000, 400); run(st, lk, 2000, 400)
        assertEquals(Ladder.LETTER_FLOOR_MS, st.barMs())
        assertEquals(Ladder.START + 1, st.known)
    }
}
