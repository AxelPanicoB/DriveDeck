package dev.caraalink.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import dev.caraalink.R

/**
 * QDLink/CarbitLink never carry music over the cable: it reaches the car's
 * speakers only over the phone's Bluetooth (A2DP). While a car session is
 * streaming, this warns the driver if no Bluetooth audio device is
 * connected, after a grace period (Bluetooth usually connects a few seconds
 * after the cable), and clears the warning as soon as one connects.
 * Detecting A2DP through AudioManager needs no Bluetooth permission.
 */
class BluetoothAudioWatch(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var active = false

    private val check = Runnable { if (active && !connected()) notifyMissing() }

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
            if (added.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }) dev.caraalink.link.CarBluetooth.onA2dpChanged(true)
            if (connected()) {
                handler.removeCallbacks(check)
                cancel()
            }
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            if (removed.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }) dev.caraalink.link.CarBluetooth.onA2dpChanged(false)
            if (active && !connected()) arm()
        }
    }

    /** Called when the car starts streaming; safe to call repeatedly. */
    fun start() {
        if (active) return
        active = true
        audio?.registerAudioDeviceCallback(callback, handler)
        arm()
    }

    fun stop() {
        if (!active) return
        active = false
        handler.removeCallbacks(check)
        audio?.unregisterAudioDeviceCallback(callback)
        cancel()
    }

    private fun arm() {
        handler.removeCallbacks(check)
        handler.postDelayed(check, GRACE_MS)
    }

    private fun connected(): Boolean =
        audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } == true

    private fun notifyMissing() {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.bt_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = context.getString(R.string.bt_missing_text)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(context.getString(R.string.bt_missing_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.bt_open_settings), open)
            .build()
        runCatching { notifications.notify(NOTIFICATION_ID, n) }
    }

    private fun cancel() = notifications.cancel(NOTIFICATION_ID)

    private companion object {
        const val CHANNEL_ID = "bt_audio"
        const val NOTIFICATION_ID = 5
        const val GRACE_MS = 20_000L
    }
}
