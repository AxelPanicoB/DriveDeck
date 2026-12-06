package dev.caraalink.shell

import android.content.Context
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One way to start car apps (the helper), shared by the home button, the automatic start when the app
 * opens, and the notification's Start action: never two attempts at once, and errors in plain words.
 */
object HelperStarter {
    private val busy = AtomicBoolean(false)
    private val _starting = MutableStateFlow(false)
    val starting: StateFlow<Boolean> = _starting

    /** Only one automatic try per app process: opening the app again shouldn't retry in a loop. */
    private val autoTried = AtomicBoolean(false)

    /** Blocking. Null when a start is already running elsewhere. */
    fun start(context: Context): Result<Unit>? {
        if (!busy.compareAndSet(false, true)) return null
        _starting.value = true
        try {
            return CarShell.start(context.applicationContext)
        } finally {
            _starting.value = false
            busy.set(false)
        }
    }

    /**
     * Blocking. On opening the app: if car apps are on, paired and not running, start them once, quietly.
     * Null when nothing was tried.
     */
    fun startOnOpen(context: Context): Result<Unit>? {
        val app = context.applicationContext
        if (!dev.caraalink.settings.AppSettings.carApps(app) || !CarShell.isPaired(app)) return null
        if (CarShell.isRunning(app)) return null
        if (!autoTried.compareAndSet(false, true)) return null
        DiagnosticLogger(app, "car-shell").log("start on open")
        return start(app)
    }

    /**
     * Car apps are running but the phone won't let them be touched (Xiaomi without "USB debugging (Security
     * settings)"): the car got the normal screen instead. Asks for DriveDeck's accessibility service, which plays the
     * touches without that switch; tapping opens Accessibility.
     */
    fun notifyTouchBlocked(context: Context, stuck: Boolean = false) {
        val app = context.applicationContext
        val open = android.app.PendingIntent.getActivity(
            app, 2, android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        // stuck: our accessibility service is on in Settings but Android stopped it after a crash.
        val text = app.getString(if (stuck) R.string.touch_stuck_body else R.string.touch_blocked_body)
        val n = androidx.core.app.NotificationCompat.Builder(app, "usb_link")
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(app.getString(if (stuck) R.string.touch_stuck_title else R.string.touch_blocked_title))
            .setContentText(text)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { app.getSystemService(android.app.NotificationManager::class.java).notify(TOUCH_BLOCKED_ID, n) }
    }

    private const val TOUCH_BLOCKED_ID = 7

    /** What the driver should do about [error]; the raw message stays in the logs. */
    fun friendly(context: Context, error: Throwable?): String {
        val raw = error?.message.orEmpty()
        DiagnosticLogger(context, "car-shell").log("start failed: $raw")
        return context.getString(
            when {
                "wireless debugging is off" in raw -> R.string.helper_err_wifi
                "pair again" in raw -> R.string.helper_err_pair
                "helper did not start" in raw -> R.string.helper_err_blocked
                else -> R.string.helper_err_generic
            },
        )
    }
}
