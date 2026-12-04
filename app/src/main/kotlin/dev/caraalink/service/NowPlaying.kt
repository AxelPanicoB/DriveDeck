package dev.caraalink.service

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.view.KeyEvent

/**
 * Notification access: Android lets an app read and control other apps' media
 * sessions (song title, play/pause) only while it holds it. It also passes new
 * notices to the car screen while one is showing and the driver said yes to
 * them ([CarNotices]); nothing is kept or sent anywhere.
 */
class NowPlayingListener : NotificationListenerService() {
    override fun onListenerConnected() { CarNotices.connected = true }
    override fun onListenerDisconnected() { CarNotices.connected = false }

    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification, rankingMap: RankingMap?) {
        val listener = CarNotices.listener ?: return
        runCatching { CarNotices.from(this, sbn, rankingMap) }.getOrNull()?.let(listener)
    }

    override fun onNotificationRemoved(sbn: android.service.notification.StatusBarNotification) {
        CarNotices.forget(sbn.key)
        CarNotices.removed?.invoke(sbn.key)
    }
}

/** New notifications for the car screen, while it shows (it sets [listener]). */
object CarNotices {
    /** [reply]: the notification's own reply (WhatsApp and other chats have one), what Android Auto answers with. */
    data class Notice(
        val key: String, val packageName: String, val app: String, val title: String, val text: String,
        val reply: android.app.Notification.Action? = null,
        /** A call from an app (WhatsApp, Telegram...): its buttons, Answer / Decline / Hang up, as the app names them. */
        val call: List<android.app.Notification.Action> = emptyList(),
    ) {
        val isCall get() = call.isNotEmpty()
    }

    /** Presses one of a call's buttons. */
    fun press(context: Context, action: android.app.Notification.Action): Boolean =
        runCatching { action.actionIntent.send(context, 0, null); true }.getOrDefault(false)

    @Volatile var removed: ((String) -> Unit)? = null

    fun forget(key: String) { lastText.remove(key) }

    /** Answers [n] with [text] through the app's own reply, as if typed in the notification. */
    fun reply(context: Context, n: Notice, text: String): Boolean {
        val action = n.reply ?: return false
        val inputs = action.remoteInputs ?: return false
        val results = android.os.Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, text) } }
        val intent = android.content.Intent()
        android.app.RemoteInput.addResultsToIntent(inputs, intent, results)
        android.app.RemoteInput.setResultsSource(intent, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT)
        return runCatching { action.actionIntent.send(context, 0, intent); true }.getOrDefault(false)
    }

    @Volatile var listener: ((Notice) -> Unit)? = null
    /** Android binds the listener on its own, but after an update HyperOS sometimes doesn't: see [wake]. */
    @Volatile var connected = false

    /** Asks Android to connect the listener again when it has access but isn't connected (no notices came). */
    fun wake(context: Context) {
        if (connected || !NowPlaying.hasAccess(context)) return
        runCatching { NotificationListenerService.requestRebind(NowPlaying.component(context)) }
    }
    private val lastText = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Kinds that aren't news for the driver: music, maps, downloads... (calls are handled on their own) */
    private val SKIP_CATEGORIES = setOf(
        android.app.Notification.CATEGORY_TRANSPORT,
        android.app.Notification.CATEGORY_NAVIGATION, android.app.Notification.CATEGORY_PROGRESS,
        android.app.Notification.CATEGORY_SERVICE, android.app.Notification.CATEGORY_SYSTEM,
        android.app.Notification.CATEGORY_STATUS, android.app.Notification.CATEGORY_ALARM,
    )

    private val PHONE_APPS = listOf(
        "com.google.android.dialer", "com.android.dialer", "com.android.phone", "com.android.server.telecom",
        "com.android.incallui", "com.samsung.android.incallui", "com.samsung.android.dialer",
    )

    fun from(context: Context, sbn: android.service.notification.StatusBarNotification, ranking: NotificationListenerService.RankingMap?): Notice? {
        val n = sbn.notification
        if (sbn.packageName == context.packageName) return null
        // Phone calls: the car shows those itself over Bluetooth. App calls (WhatsApp...) it doesn't: show them.
        val isCall = n.category == android.app.Notification.CATEGORY_CALL
        if (isCall && PHONE_APPS.any { sbn.packageName.startsWith(it) }) return null
        if (!isCall && sbn.isOngoing) return null
        if (n.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0) return null
        if (n.category in SKIP_CATEGORIES) return null
        if (n.extras.getString(android.app.Notification.EXTRA_TEMPLATE)?.contains("MediaStyle") == true) return null
        val r = NotificationListenerService.Ranking()
        if (ranking?.getRanking(sbn.key, r) == true && r.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT) return null
        val title = n.extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (n.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return null
        // The same notice again (apps re-post to update a time or a count): once is enough.
        val seen = "$title|$text"
        if (lastText.put(sbn.key, seen) == seen) return null
        val pm = context.packageManager
        val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        val reply = n.actions?.filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }?.let { replies ->
            replies.firstOrNull { it.semanticAction == android.app.Notification.Action.SEMANTIC_ACTION_REPLY } ?: replies.firstOrNull()
        }
        if (isCall) return Notice(sbn.key, sbn.packageName, app, title, text, call = n.actions?.toList().orEmpty().take(3))
        return Notice(sbn.key, sbn.packageName, app, title, text, reply)
    }
}

/** The song playing on the phone, and its buttons, for the car dashboard. */
object NowPlaying {

    /** [packageName]: the app playing it, e.g. Spotify; [art]: the album cover, when the app shares it. */
    data class Track(
        val title: String,
        val artist: String?,
        val playing: Boolean,
        val packageName: String,
        val art: android.graphics.Bitmap? = null,
    )

    enum class Button { PREVIOUS, PLAY_PAUSE, NEXT }

    fun component(context: Context) = ComponentName(context, NowPlayingListener::class.java)

    /** Whether the driver granted notification access (Settings → Notification access → DriveDeck). */
    fun hasAccess(context: Context): Boolean {
        val enabled = android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        val me = component(context)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun playing(c: MediaController) = c.playbackState?.state.let {
        it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING
    }

    private fun title(c: MediaController) = c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }

    /** The playing session, else the first one with a song; null without access. */
    private fun controller(context: Context): MediaController? {
        if (!hasAccess(context)) return null
        val sessions = runCatching {
            context.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(component(context))
        }.getOrNull() ?: return null
        return sessions.firstOrNull { playing(it) && title(it) != null }
            ?: sessions.firstOrNull { title(it) != null }
            ?: sessions.firstOrNull()
    }

    fun current(context: Context): Track? {
        val c = controller(context) ?: return null
        val title = title(c) ?: return null
        val meta = c.metadata
        val artist = (meta?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST))
            ?.takeIf { it.isNotBlank() }
        val art = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        return Track(title, artist, playing(c), c.packageName, art).also { remember(context, it) }
    }

    /**
     * What the car card shows: the song now, else the last one heard, paused. A paused player often
     * stops announcing its song (Spotify after a while, or before it's opened), which left the card empty.
     */
    fun shown(context: Context): Track? =
        if (!hasAccess(context)) null else current(context) ?: last ?: saved(context)

    @Volatile private var last: Track? = null

    private fun prefs(context: Context) = context.getSharedPreferences("now_playing", Context.MODE_PRIVATE)

    private fun remember(context: Context, t: Track) {
        val before = last
        last = t.copy(playing = false)
        if (before?.title == t.title && before.artist == t.artist && before.packageName == t.packageName) return
        prefs(context).edit().putString("title", t.title).putString("artist", t.artist).putString("package", t.packageName).apply()
    }

    /** The last song from an earlier run (no cover: just its name and app). */
    private fun saved(context: Context): Track? {
        val p = prefs(context)
        val title = p.getString("title", null) ?: return null
        val pkg = p.getString("package", null) ?: return null
        return Track(title, p.getString("artist", null), false, pkg).also { last = it }
    }

    /**
     * Presses a media button. With notification access it talks to the
     * player's own session (what Spotify actually obeys); without it, a
     * media key event goes to whichever app Android picks. Returns how.
     */
    fun press(context: Context, button: Button): String {
        val c = controller(context)
        if (c != null) {
            val t = c.transportControls
            when (button) {
                Button.PREVIOUS -> t.skipToPrevious()
                Button.NEXT -> t.skipToNext()
                Button.PLAY_PAUSE -> if (playing(c)) t.pause() else t.play()
            }
            return "session ${c.packageName}"
        }
        val code = when (button) {
            Button.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            Button.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            Button.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val audio = context.getSystemService(AudioManager::class.java) ?: return "no audio service"
        val now = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        return "media key (no notification access)"
    }
}
