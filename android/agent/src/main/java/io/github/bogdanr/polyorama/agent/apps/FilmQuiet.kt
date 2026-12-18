package io.github.bogdanr.polyorama.agent.apps

/**
 * A video app ([io.github.bogdanr.polyorama.core.lamp.VideoDark.APPS]) plays on this wall (owner 2026-12-17: "Trim
 * Polyorama's background work under video apps"). Measured on p3 under a Plex film: the CPU about 88 % busy, the
 * agent about 10 % of a core for work nobody sees, and a burst of anything emptied the film's audio buffer. Loops
 * whose result can't be seen under a film read this and slow down; they are back at their pace within one round
 * of the film stopping. Never read by the lamp's loop, the guard, the cluster's hellos or the remote's keys.
 * Set by the lamp's playback read, every 2 s.
 */
object FilmQuiet {
    @Volatile var on = false
}
