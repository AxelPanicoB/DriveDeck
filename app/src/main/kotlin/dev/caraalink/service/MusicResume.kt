package dev.caraalink.service

import android.content.Context
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.caraalink.diagnostics.DiagnosticLogger

/**
 * In the car, a video on the phone takes the sound and the music app pauses for good: Android never tells it the
 * video is over. This brings the music back once the video stops. Runs while the car is streaming.
 */
class MusicResume(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())
    private val log = DiagnosticLogger(context, "music")
    private val logic = Logic { log.log(it) }
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            runCatching { look() }
            main.postDelayed(this, Logic.TICK_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        main.post(tick)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        logic.reset()
    }

    private fun look() {
        if (!NowPlaying.hasAccess(context)) return
        val sessions: List<MediaController> = context.getSystemService(MediaSessionManager::class.java)
            ?.getActiveSessions(NowPlaying.component(context)) ?: return
        val playing = sessions.groupBy { it.packageName }.mapValues { (_, list) -> list.any { isPlaying(it) } }
        val resume = logic.step(playing, SystemClock.elapsedRealtime()) ?: return
        sessions.firstOrNull { it.packageName == resume }?.transportControls?.play()
    }

    private fun isPlaying(c: MediaController) = c.playbackState?.state.let {
        it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING
    }

    /**
     * The decision, apart from Android so it can be tested. Feed it, about once a second, which apps have a media
     * session and whether each is playing; it answers the music app to play again, when it's time.
     *
     * Only when the music stopped and another app started within [CAUSE_MS] of each other, in either order. Never
     * after a pause by hand, nor when the other app is a music app too (switching from one to another is a choice).
     */
    class Logic(private val log: (String) -> Unit = {}) {
        private val wasPlaying = mutableMapOf<String, Boolean>()
        private val startedAt = mutableMapOf<String, Long>()
        private val stoppedAt = mutableMapOf<String, Long>()
        private var looked = false

        /** The music a video paused, the app that did it, and when. */
        private var paused: String? = null
        private var by: String? = null
        private var pausedAt = 0L
        /** When [by] went quiet; the music comes back once it has stayed quiet a moment (not between two clips). */
        private var quietSince = 0L

        fun reset() {
            wasPlaying.clear(); startedAt.clear(); stoppedAt.clear()
            looked = false; paused = null; by = null
        }

        fun step(playing: Map<String, Boolean>, now: Long): String? {
            for ((pkg, on) in playing) {
                // A session new since the last look (a video just opened) is a change too, except on the first look.
                val before = wasPlaying[pkg] ?: if (looked) false else on
                if (before != on) { if (on) startedAt[pkg] = now else stoppedAt[pkg] = now }
                wasPlaying[pkg] = on
            }
            // A session gone counts as stopped.
            (wasPlaying.keys - playing.keys).toList().forEach { pkg ->
                if (wasPlaying[pkg] == true) stoppedAt[pkg] = now
                wasPlaying.remove(pkg)
            }
            looked = true

            val p = paused
            if (p == null) {
                findCause(playing, now)
                return null
            }
            // Played again by the driver, the music app gone, or a long video (parked): leave it.
            if (playing[p] == true || p !in playing || now - pausedAt > GIVE_UP_MS) { paused = null; return null }
            if (playing[by] == true) { quietSince = 0L; return null }
            // Another music app playing now: the driver chose it.
            if (playing.any { (pkg, on) -> on && pkg in MUSIC }) { paused = null; return null }
            if (quietSince == 0L) { quietSince = now; return null }
            if (now - quietSince < QUIET_MS) return null
            log("$by stopped: resuming $p")
            paused = null
            return p
        }

        /** A music app that stopped lately, while a non-music app started lately and is still on. */
        private fun findCause(playing: Map<String, Boolean>, now: Long) {
            val recent = now - CAUSE_MS
            val music = playing.keys.firstOrNull { it in MUSIC && playing[it] == false && (stoppedAt[it] ?: Long.MIN_VALUE) >= recent }
                ?: return
            val other = playing.keys.firstOrNull { it !in MUSIC && playing[it] == true && (startedAt[it] ?: Long.MIN_VALUE) >= recent - CAUSE_MS }
                ?: return
            val gap = kotlin.math.abs((stoppedAt[music] ?: 0L) - (startedAt[other] ?: 0L))
            if (gap > CAUSE_MS) return
            paused = music; by = other; pausedAt = now; quietSince = 0L
            stoppedAt.remove(music)
            log("$music paused by $other; will resume it when that stops")
        }

        companion object {
            const val TICK_MS = 1_000L
            /** The music's pause and the other app's start, at most this far apart. */
            const val CAUSE_MS = 3_000L
            /** The other app quiet this long before the music comes back. */
            const val QUIET_MS = 2_000L
            /** A video watched longer than this (parked): leave the music alone. */
            const val GIVE_UP_MS = 60 * 60_000L

            /** Music apps: they get resumed; one of them starting is a choice, not an interruption. */
            val MUSIC = setOf(
                "com.spotify.music", "com.google.android.apps.youtube.music", "com.amazon.mp3",
                "com.apple.android.music", "deezer.android.app", "com.soundcloud.android", "com.aspiro.tidal",
            )
        }
    }
}
