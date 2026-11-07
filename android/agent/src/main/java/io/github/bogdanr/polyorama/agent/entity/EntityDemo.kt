package io.github.bogdanr.polyorama.agent.entity

import android.content.Context
import io.github.bogdanr.polyorama.agent.AgentLog
import io.github.bogdanr.polyorama.agent.R
import io.github.bogdanr.polyorama.core.entity.EntityAvatar
import kotlin.math.PI
import kotlin.math.exp
import kotlin.random.Random

/**
 * A scripted conversation on the stage (plan entity-v1, E1), no AI and no sound: so the owner can
 * judge how the entity looks and moves at the wall before anything else is built. Someone to the
 * left asks for the lights and the weather; it listens (leaning toward them), thinks, dims the
 * lights (a ripple and a line), answers in two sentences, waits, and leaves.
 * Synthetic voices: syllables at 4-6 a second with word gaps, the same shape real speech gives.
 */
object EntityDemo {
    @Volatile private var running: Thread? = null

    fun start(ctx: Context, avatar: EntityAvatar): Boolean {
        if (running?.isAlive == true) return false
        val app = ctx.applicationContext
        running = Thread({ runCatching { script(app, avatar) }.onFailure { AgentLog.add("entity demo: ${it.javaClass.simpleName}: ${it.message}") } }, "entity-demo").apply { isDaemon = true; start() }
        return true
    }

    fun stop() { running?.interrupt(); EntityStage.dismiss() }

    private fun script(ctx: Context, avatar: EntityAvatar) {
        val rnd = Random(System.nanoTime())
        val heard = ctx.getString(R.string.entity_demo_heard)
        val words = heard.split(' ')
        EntityStage.summon(ctx, avatar)
        Thread.sleep(1800)
        // the person speaks from the left of the wall; the caption fills as words are recognised
        val dir = -PI / 2 + 0.35
        talk(rnd, words.size * 0.33) { s, i -> EntityStage.hear(s, dir); if (i >= 0) EntityStage.heard(words.take(i + 1).joinToString(" ")) }
        EntityStage.heard(heard)
        Thread.sleep(500)
        EntityStage.think()
        Thread.sleep(1600)
        EntityStage.tool(ctx.getString(R.string.entity_demo_tool))
        Thread.sleep(1300)
        EntityStage.speak()
        for (id in intArrayOf(R.string.entity_demo_say1, R.string.entity_demo_say2)) {
            val line = ctx.getString(id)
            EntityStage.says(line)
            talk(rnd, line.split(' ').size * 0.36, onSyllable = { EntityStage.syllable() }) { s, _ -> EntityStage.voice(s) }
            Thread.sleep(350)
        }
        EntityStage.listen()
        Thread.sleep(3500)
        EntityStage.dismiss()
    }

    /**
     * [seconds] of speech-shaped level at 30 Hz: [each] gets the level and, at each word start, the
     * word's index (else -1); [onSyllable] at each syllable onset.
     */
    private fun talk(rnd: Random, seconds: Double, onSyllable: () -> Unit = {}, each: (Double, Int) -> Unit) {
        val step = 1.0 / 30
        var t = 0.0; var next = 0.0; var syl = -1.0; var amp = 0.0; var word = 0; var inWord = 0
        while (t < seconds) {
            if (t >= next) {
                // a new syllable; every 1-3 syllables a word ends (a short gap)
                if (inWord == 0) { inWord = 1 + rnd.nextInt(3); each(0.0, word); word++ }
                syl = t; amp = rnd.nextDouble(0.55, 1.0); onSyllable()
                inWord--
                next = t + rnd.nextDouble(0.16, 0.24) + if (inWord == 0) rnd.nextDouble(0.05, 0.14) else 0.0
            }
            val u = t - syl
            val lv = amp * (1 - exp(-u / 0.02)) * exp(-u / 0.13)
            each(lv, -1)
            Thread.sleep((step * 1000).toLong()); t += step
        }
        each(0.0, -1)
    }
}
