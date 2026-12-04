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

    /** Posts the code notification and opens Developer options for the driver. */
    fun begin(context: Context) {
        notify(context, context.getString(R.string.car_apps_pair_text), withReply = true)
        val dev = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(dev) }
    }

    fun notify(context: Context, text: String, withReply: Boolean = false) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.car_apps_channel), NotificationManager.IMPORTANCE_HIGH))
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_car)
            .setContentTitle(context.getString(R.string.car_apps_pair_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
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

/** After an update the helper still runs the old version; restart it now, so the car doesn't wait for it. */
class CarShellUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (!dev.caraalink.settings.AppSettings.carApps(app)) return
        val pending = goAsync()
        Thread {
            try {
                CarShell.isRunning(app)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/** After the phone restarts: start the helper on our own once there's Wi-Fi (see [CarShell.autoStart]). */
class CarShellBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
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
