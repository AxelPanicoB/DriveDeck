package dev.caraalink.service

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/**
 * Exists only so the driver can grant AA Bridge "notification access":
 * Android lets an app read other apps' media sessions (song title, artist)
 * only while it holds that access. No notification is ever read or kept.
 */
class NowPlayingListener : NotificationListenerService()

/** The song playing on the phone, for the car dashboard. */
object NowPlaying {

    data class Track(val title: String, val artist: String?, val playing: Boolean)

    private fun component(context: Context) = ComponentName(context, NowPlayingListener::class.java)

    /** Whether the driver granted notification access (Settings → Notification access → AA Bridge). */
    fun hasAccess(context: Context): Boolean {
        val enabled = android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        val me = component(context)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    /** The playing session's track, else the first one that has a title; null without access. */
    fun current(context: Context): Track? {
        if (!hasAccess(context)) return null
        val sessions = runCatching {
            context.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(component(context))
        }.getOrNull() ?: return null
        val tracks = sessions.mapNotNull { controller ->
            val meta = controller.metadata ?: return@mapNotNull null
            val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val artist = (meta.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST))
                ?.takeIf { it.isNotBlank() }
            Track(title, artist, controller.playbackState?.state == PlaybackState.STATE_PLAYING)
        }
        return tracks.firstOrNull { it.playing } ?: tracks.firstOrNull()
    }
}
