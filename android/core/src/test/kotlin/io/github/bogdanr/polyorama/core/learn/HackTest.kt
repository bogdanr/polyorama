package io.github.bogdanr.polyorama.core.learn

import io.github.bogdanr.polyorama.core.learn.hack.Effect
import io.github.bogdanr.polyorama.core.learn.hack.HackWire
import io.github.bogdanr.polyorama.core.learn.hack.Machine
import io.github.bogdanr.polyorama.core.learn.hack.Missions
import io.github.bogdanr.polyorama.core.learn.typing.Game
import io.github.bogdanr.polyorama.core.learn.typing.Keyboard
import io.github.bogdanr.polyorama.core.learn.typing.Ladder
import io.github.bogdanr.polyorama.core.learn.typing.Typed
import io.github.bogdanr.polyorama.core.learn.typing.TypingState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HackTest {
    private val home = Machine(2, "u3")
    private val others = listOf(Machine(0, "u1"), Machine(1, "u2"), Machine(5, "u6"))
    private val target = others[1]

    @Test fun theFirstMissionPlaysThroughWithItsOwnCommands() {
        val m = Missions.first(home, others, target, seed = 3)
        val sh = m.shell
        assertEquals("agent@perete-3:~$ ", sh.prompt)
        for (st in m.steps) {
            val o = sh.run(st.command)
            assertTrue(st.done(sh, o), "step '${st.goal}' not done by '${st.command}': ${o.lines}")
        }
        assertTrue("perete-2" in sh.owned)
        assertEquals("agent@perete-2:~$ ", sh.prompt)
        // every command a guided step types is on the board (the finger hint can show each key)
        for (st in m.steps) for (c in st.command) assertNotNull(Keyboard.keyOf(c), "no key for '$c' in ${st.command}")
    }

    @Test fun theNetworkFileListsEveryWallAndLightsThem() {
        val m = Missions.first(home, others, target, 0)
        val o = m.shell.run("cat retea.txt")
        val e = o.effect as Effect.Listed
        assertEquals(listOf("perete-1", "perete-2", "perete-3", "perete-6"), e.machines.map { it.name })
        assertTrue(o.lines.first { it.startsWith("perete-3") }.contains("(tu)"))
    }

    @Test fun theShellAnswersLikeARealOne() {
        val sh = Missions.first(home, others, target, 0).shell
        assertEquals(listOf("indiciu.txt   misiuni/   retea.txt"), sh.run("ls").lines)
        assertFalse(sh.run("cat nimic.txt").ok)
        assertEquals("cat: misiuni: e un dosar", sh.run("cat misiuni").lines.single())
        assertTrue(sh.run("cd misiuni").ok)
        assertEquals("agent@perete-3:~/misiuni$ ", sh.prompt)
        assertEquals("/home/agent/misiuni", sh.run("pwd").lines.single())
        assertEquals("Eliberează un perete.", sh.run("cat 1.txt").lines.single())
        sh.run("cd ..")
        assertEquals("agent@perete-3:~$ ", sh.prompt)
        assertEquals("lss: comandă necunoscută", sh.run("lss").lines.single())
        assertFalse(sh.run("ping perete-9").ok)
        // a wrong password: refused, and the prompt is back
        sh.run("ssh perete-2")
        assertEquals("parola pentru perete-2: ", sh.prompt)
        val bad = sh.run("greșit")
        assertFalse(bad.ok); assertNull(bad.effect)
        assertEquals("agent@perete-3:~$ ", sh.prompt)
        // the password is not in the history (a real shell never keeps it)
        assertFalse(sh.history.any { it.contains("greșit") })
        assertEquals(Effect.Exit, run { sh.run("ssh perete-2"); sh.run(Missions.first(home, others, target, 0).steps.last().command); sh.run("exit") }.effect)
    }

    private fun <T> run(f: () -> T) = f()

    @Test fun aMissionDoneIsKeptWithItsBestTime() {
        val st = TypingState()
        st.apply(Typed(1000, "kid", Game.HACK, "hack:m1:ls", 1500, 2, 0, 400, 1, 1, emptyMap()), 0)
        assertTrue(st.missions.isEmpty())
        st.apply(Typed(2000, "kid", Game.HACK, "hack:m1:done", 1500, 60, 3, 200_000, 5, 6, emptyMap()), 0)
        st.apply(Typed(3000, "kid", Game.HACK, "hack:m1:done", 1500, 60, 3, 150_000, 5, 6, emptyMap()), 0)
        st.apply(Typed(4000, "kid", Game.HACK, "hack:m1:done", 1500, 60, 3, 180_000, 5, 6, emptyMap()), 0)
        assertEquals(150_000L, st.missions["m1"])
        assertTrue(Game.HACK in Ladder.games(Ladder.METEOR_AT))
        assertFalse(Game.HACK in Ladder.games(Ladder.START))
        assertEquals(HackWire.FREED, HackWire.of("freed"))
    }
}
