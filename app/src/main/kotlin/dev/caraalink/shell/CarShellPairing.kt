package dev.caraalink.shell

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.NotificationCompat
import dev.caraalink.R

/**
 * Pairing needs the 6-digit code that Android shows in a dialog inside
 * Settings, which closes if we switch apps. So the code goes into a reply
 * field in our notification, typed from the notification shade.
 */
object CarShellPairing {

    private const val CHANNEL = "car_apps"
    private const val NOTIFICATION_ID = 4711
    private const val KEY_CODE = "code"
    const val ACTION_CODE = "dev.caraalink.CAR_APPS_PAIR_CODE"

    private const val WATCH_MS = 10 * 60 * 1000L
    private val watching = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Posts the code notification quietly and opens Developer options for the driver. When the
     * "Pair device with pairing code" window opens, posts it again so it pops up right then.
     */
    fun begin(context: Context) {
        val app = context.applicationContext
        notify(app, app.getString(R.string.car_apps_pair_text), withReply = true, alert = false)
        watchForCodeWindow(app)
        val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(dev) }
    }

    /** The pairing service is only announced while that window is open, with the code on screen. */
    private fun watchForCodeWindow(app: Context) {
        if (!watching.compareAndSet(false, true)) return
        val found = java.util.concurrent.CountDownLatch(1)
        val mdns = io.github.muntashirakon.adb.android.AdbMdns(app, io.github.muntashirakon.adb.android.AdbMdns.SERVICE_TYPE_TLS_PAIRING) { _, port ->
            if (port > 0) found.countDown()
        }
        Thread({
            try {
                mdns.start()
                if (found.await(WATCH_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    // Cancel first: an update to the same notification wouldn't pop up again.
                    app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
                    notify(app, app.getString(R.string.car_apps_pair_now), withReply = true, alert = true)
                }
            } catch (e: Exception) {
                android.util.Log.w("CarShellPairing", "watching for the code window: $e")
            } finally {
                runCatching { mdns.stop() }
                watching.set(false)
            }
        }, "pair-watch").apply { isDaemon = true }.start()
    }

    fun notify(context: Context, text: String, withReply: Boolean = false, alert: Boolean = true) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.car_apps_channel), NotificationManager.IMPORTANCE_HIGH))
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_car)
            .setContentTitle(context.getString(R.string.car_apps_pair_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setSilent(!alert)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        if (withReply) {
            val input = androidx.core.app.RemoteInput.Builder(KEY_CODE)
                .setLabel(context.getString(R.string.car_apps_pair_hint))
                .build()
            val reply = PendingIntent.getBroadcast(
                context, 0,
                Intent(context, CarShellPairReceiver::class.java).setAction(ACTION_CODE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            builder.addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_car, context.getString(R.string.car_apps_pair_action), reply)
                    .addRemoteInput(input)
                    .build(),
            )
        }
        nm.notify(NOTIFICATION_ID, builder.build())
    }

    fun code(intent: Intent): String? = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()
}

/** Gets the typed code, pairs, then starts the car apps helper right away. */
class CarShellPairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = CarShellPairing.code(intent)?.filter { it.isDigit() } ?: return
        val app = context.applicationContext
        CarShellPairing.notify(app, app.getString(R.string.car_apps_pairing))
        var pending: PendingResult? = goAsync()
        Thread {
            try {
                val paired = CarShell.pair(app, code)
                if (paired.isFailure) {
                    val why = paired.exceptionOrNull()?.message ?: "?"
                    CarShellPairing.notify(app, app.getString(R.string.car_apps_pair_failed, why), withReply = true)
                    return@Thread
                }
                CarShellPairing.notify(app, app.getString(R.string.car_apps_paired))
                // Starting the helper can take longer than Android lets a broadcast run (10 s, more on Android 11
                // with the local port and its question): let go of it first, or Android kills DriveDeck midway.
                pending?.finish()
                pending = null
                val started = CarShell.start(app)
                val text = if (started.isSuccess) app.getString(R.string.car_apps_started)
                else app.getString(R.string.car_apps_start_failed, started.exceptionOrNull()?.message ?: "?")
                CarShellPairing.notify(app, text)
                android.os.Handler(android.os.Looper.getMainLooper()).post { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }
            } finally {
                pending?.finish()
            }
        }.start()
    }
}

/**
 * After an update the helper still runs the old version; restart it now, so the car doesn't wait for it.
 * Updated while plugged into the car: the update ended the car session but the car still holds the
 * connection, so it stayed black until unplugged. Start the session again on the cable that's still there.
 */
class CarShellUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try {
                if (dev.caraalink.settings.AppSettings.carApps(app)) CarShell.isRunning(app)
                reconnectCar(app)
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun reconnectCar(app: Context) {
        val usb = app.getSystemService(android.hardware.usb.UsbManager::class.java) ?: return
        val accessory = runCatching { usb.accessoryList?.firstOrNull() }.getOrNull() ?: return
        val log = dev.caraalink.diagnostics.DiagnosticLogger(app, "phone")
        if (!usb.hasPermission(accessory)) return log.log("updated while plugged into the car: no USB permission, unplug and plug in")
        log.log("updated while plugged into the car: connecting again")
        runCatching {
            app.startForegroundService(Intent(app, dev.caraalink.service.UsbLinkForegroundService::class.java)
                .setAction(dev.caraalink.service.UsbLinkForegroundService.ACTION_START_SESSION)
                .putExtra(android.hardware.usb.UsbManager.EXTRA_ACCESSORY, accessory))
        }.onFailure { log.log("updated while plugged into the car: couldn't connect again (${it.javaClass.simpleName})") }
    }
}

/** After the phone restarts: start the helper on our own once there's Wi-Fi (see [CarShell.autoStart]). */
class CarShellBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        // Logged so a log shows whether the phone let us run after a restart (Xiaomi won't without Autostart).
        dev.caraalink.diagnostics.DiagnosticLogger(context, "car-shell").log("phone restarted: car apps will start once there's Wi-Fi")
        CarShellStartJob.schedule(context.applicationContext)
    }
}

/** Runs [CarShell.autoStart] when Wi-Fi is up; tries again later if it couldn't. */
class CarShellStartJob : android.app.job.JobService() {
    override fun onStartJob(params: android.app.job.JobParameters): Boolean {
        val app = applicationContext
        Thread {
            val done = runCatching { CarShell.autoStart(app) }.getOrDefault(false)
            jobFinished(params, !done)
        }.start()
        return true
    }

    override fun onStopJob(params: android.app.job.JobParameters) = true

    companion object {
        private const val JOB_ID = 47231

        fun schedule(context: Context) {
            if (!dev.caraalink.settings.AppSettings.carApps(context) || !CarShell.isPaired(context)) return
            val job = android.app.job.JobInfo.Builder(JOB_ID, android.content.ComponentName(context, CarShellStartJob::class.java))
                // Wireless debugging only works on Wi-Fi.
                .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_UNMETERED)
                .setBackoffCriteria(30_000L, android.app.job.JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            context.getSystemService(android.app.job.JobScheduler::class.java)?.schedule(job)
        }
    }
}
