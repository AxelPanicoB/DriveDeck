package dev.caraalink.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import dev.caraalink.MainActivity
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger

/**
 * A setup step sends the driver into Android's Settings. While they're there, this watches for the step to be
 * done and brings DriveDeck back by itself, so nobody is left wondering whether it worked or how to return.
 *
 * Android may refuse to bring an app forward from the background, so a notification goes up too ("Done: tap to
 * go back"); it's cleared once the setup screen is showing again.
 */
object SetupReturn {
    private val main = Handler(Looper.getMainLooper())
    private var watching: Runnable? = null

    /** Watches [done] for a few minutes; the moment it's true, back to DriveDeck. Replaces any earlier watch. */
    fun watch(context: Context, step: String, done: (Context) -> Boolean) {
        val app = context.applicationContext
        stop(app)
        if (runCatching { done(app) }.getOrDefault(false)) return
        val until = SystemClock.elapsedRealtime() + WATCH_MS
        val tick = object : Runnable {
            override fun run() {
                if (watching !== this) return
                if (SystemClock.elapsedRealtime() > until) { watching = null; return }
                if (runCatching { done(app) }.getOrDefault(false)) {
                    watching = null
                    DiagnosticLogger(app, "setup").log("step done in Settings: $step, back to DriveDeck")
                    bringBack(app)
                    return
                }
                main.postDelayed(this, TICK_MS)
            }
        }
        watching = tick
        main.postDelayed(tick, TICK_MS)
    }

    /** The setup screen is showing: nothing to watch or announce. */
    fun stop(context: Context) {
        watching?.let(main::removeCallbacks)
        watching = null
        runCatching { context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
    }

    private fun bringBack(context: Context) {
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.car_apps_channel), NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(context, 3, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_bridge)
                .setContentTitle(context.getString(R.string.dd_setup_back_title))
                .setContentText(context.getString(R.string.dd_setup_back_body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(WATCH_MS)
                .build()
            nm.notify(NOTIFICATION_ID, n)
        }
    }

    /** The same channel as the pairing prompts: high importance, so it pops up over Settings. */
    private const val CHANNEL = "car_apps"
    private const val NOTIFICATION_ID = 8
    private const val TICK_MS = 700L
    private const val WATCH_MS = 5 * 60_000L
}
