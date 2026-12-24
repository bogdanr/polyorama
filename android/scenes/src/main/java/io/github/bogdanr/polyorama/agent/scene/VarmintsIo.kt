package io.github.bogdanr.polyorama.agent.scene

import io.github.bogdanr.polyorama.core.scene.varmints.VarmintsSynth
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Between the creatures ([VarmintsDraw], GL thread) and the device they run on: what steers them, the room's other walls and
 * the sound. The wall fills it in (agent `VarmintsInput`); on the phone nobody does, and they live by themselves.
 */
object VarmintsIo {
    /** A pad's stick, right and up, -1..1; [stickAt] = when it last said something (`System.nanoTime()`; 0 = no pad). */
    @Volatile var stickX = 0f
    @Volatile var stickY = 0f
    @Volatile var stickAt = 0L
    /** The mouse on this picture, 0..1 from its top left corner. */
    @Volatile var mouseX = 0f
    @Volatile var mouseY = 0f
    @Volatile var mouseAt = 0L
    /** The trick of the one that is led, 0..1 hard; whether the others are called; how many times on to the next one (less: back). */
    @Volatile var trick = 0f
    @Volatile var call = false
    @Volatile var next = 0
    /** Clicks so far, and where the last one was: it takes the creature there, or has the one that is led do its trick. */
    @Volatile var clicks = 0
    @Volatile var clickX = 0f
    @Volatile var clickY = 0f
    /** The button is held: the others are called. */
    @Volatile var mouseCall = false
    /** Goes up when the others are called. */
    @Volatile var called = 0
    /** Goes up when the stick or the mouse takes another creature. */
    @Volatile var taken = 0

    /** Which wall this is, and how to tell the others; null = alone. */
    @Volatile var unit = 0
    @Volatile var send: ((ByteArray) -> Unit)? = null
    private val inbox = ConcurrentLinkedQueue<ByteArray>()
    fun arrived(data: ByteArray) { if (inbox.size < 64) inbox.add(data) }
    fun next(): ByteArray? = inbox.poll()

    /** What is to be heard on this wall now. */
    @Volatile var voices: List<VarmintsSynth.Voice> = emptyList()
    @Volatile var voicesAt = 0L

    fun reset() { stickX = 0f; stickY = 0f; stickAt = 0; mouseAt = 0; trick = 0f; call = false; mouseCall = false; send = null; inbox.clear(); voices = emptyList() }
}
