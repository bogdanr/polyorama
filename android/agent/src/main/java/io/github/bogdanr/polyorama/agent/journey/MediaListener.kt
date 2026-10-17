package io.github.bogdanr.polyorama.agent.journey

import android.service.notification.NotificationListenerService

/**
 * "Media control" access (life journey plan v4, S0/S8): Android only lets an app read and steer
 * other apps' media sessions ([android.media.session.MediaSessionManager.getActiveSessions]) while
 * the user has enabled one of its notification listeners. This one reads no notification: it only
 * exists so "Constelația" can follow the song's clock in the music app and pause it.
 *
 * Enable once on the hero unit (Settings > Notification access, or over adb:
 * `cmd notification allow_listener io.github.bogdanr.polyorama.agent/io.github.bogdanr.polyorama.agent.journey.MediaListener`).
 */
class MediaListener : NotificationListenerService()
