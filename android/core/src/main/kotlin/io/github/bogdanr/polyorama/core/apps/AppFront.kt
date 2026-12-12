package io.github.bogdanr.polyorama.core.apps

import io.github.bogdanr.polyorama.core.remote.Key
import io.github.bogdanr.polyorama.core.remote.Overlay
import io.github.bogdanr.polyorama.core.remote.UiState

/**
 * An app on a wall gives way like a scene does (owner 2026-12-03: "Any app should behave just like
 * any other scene"; YouTube stayed in front of projector 6 while the room moved on to a video).
 *
 * An app covers one wall's launcher, and the room's state says nothing about it unless the wall
 * that opened it was the active one. So each wall compares the room's state before and after a
 * change: when the room started something, or went Home, a wall with an app in front brings its
 * launcher back. Pure rules, tested on the host; the agent knows whether an app is in front.
 */
object AppFront {
    /**
     * The room took the walls between [prev] and [next]: what happened (`scene`, `light`,
     * `status`, `stop`, `home`), or null when nothing did that ends an app.
     *
     * Not a reason: an app opening or closing on the active wall (EXTERNAL), the menu opening,
     * moving or closing over what runs, settings of the running scene, the volume, the remote
     * moving to another wall, and the menu dimming to the ambient field after a while without
     * input (MENU to AMBIENT, which a Stop over an empty room also looks like: the agent that
     * was asked to stop tells the walls itself).
     */
    fun takes(prev: UiState, next: UiState): String? {
        val o = next.overlay
        return when {
            o == Overlay.EXTERNAL -> null
            // Home: the main menu, and nothing runs behind it any more.
            o == Overlay.MENU && next.appliedKey == Key.HOME && next.appliedMs != prev.appliedMs -> "home"
            o == Overlay.SCENE && (prev.overlay != Overlay.SCENE || prev.scene != next.scene ||
                prev.seed != next.seed || prev.sceneT0 != next.sceneT0) -> "scene"
            o == Overlay.LIGHT && prev.overlay != Overlay.LIGHT -> "light"
            o == Overlay.STATUS && prev.overlay != Overlay.STATUS -> "status"
            o == Overlay.AMBIENT && prev.overlay in STOPPED -> "stop"
            else -> null
        }
    }

    /** What a Stop ends: something that ran, or an app on the active wall. */
    private val STOPPED = setOf(Overlay.SCENE, Overlay.LIGHT, Overlay.STATUS, Overlay.EXTERNAL)

    /**
     * A remote key left the menu open on this wall ([active]: the remote commands it): the menu
     * is drawn by the launcher, so an app in front there gives way to it. Only a key press does
     * it: moving the remote to a wall (the phone's projector rail) just looks at it.
     */
    fun menuCame(prev: UiState, next: UiState, active: Boolean): Boolean =
        active && next.menu && next.overlay in MENU_OVER && next.appliedMs != prev.appliedMs

    private val MENU_OVER = setOf(Overlay.MENU, Overlay.SCENE, Overlay.AMBIENT)
}
