package dev.caraalink.link

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * QDLink's `BT_ADDR` / `BT_RESULT` exchange (5A5A, msgType 0), from qdauto's
 * protocol notes (docs/protocol/04-wire-spec.md §6.8, facts only):
 * the car sends its Bluetooth MAC and asks the phone to make sure A2DP is
 * connected to it, because music never travels over the cable. The phone
 * answers `BT_RESULT {Result}`: 2 = connected to that car, 0 = not connected,
 * 1 = no A2DP / pairing failed, 3 = an A2DP device disconnected.
 *
 * Like QDLink, when the car isn't connected this tries A2DP's hidden
 * `connect(device)` by reflection. Recent Android versions usually refuse it
 * to normal apps (it needs a system permission); that is logged and the
 * driver still gets the Bluetooth warning notification.
 */
object CarBluetooth {

    const val RESULT_NOT_CONNECTED = 0
    const val RESULT_NO_A2DP = 1
    const val RESULT_CONNECTED = 2
    const val RESULT_DISCONNECTED = 3

    /** Where unsolicited results go while a QDLink session is up; null otherwise. */
    @Volatile var resultSink: ((Int) -> Unit)? = null

    @Volatile var carMac: String? = null
        private set

    private fun canUseBluetooth(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Any Bluetooth audio output connected; needs no permission. */
    fun anyA2dp(context: Context): Boolean =
        context.getSystemService(AudioManager::class.java)
            ?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } == true

    /**
     * Handles the car's BT_ADDR. [reply] gets the immediate BT_RESULT; a
     * reflection connect attempt (if needed and allowed) runs asynchronously
     * and reports through [log].
     */
    @SuppressLint("MissingPermission")
    fun onBtAddr(context: Context, mac: String, needAutoConnect: Boolean, log: (String) -> Unit, reply: (Int) -> Unit) {
        carMac = mac.uppercase()
        val app = context.applicationContext
        if (!canUseBluetooth(app)) {
            // Without BLUETOOTH_CONNECT we can't tell which device it is; any A2DP is almost always the car.
            val r = if (anyA2dp(app)) RESULT_CONNECTED else RESULT_NOT_CONNECTED
            log("BT_ADDR $carMac: no BLUETOOTH_CONNECT permission, any-A2DP check -> $r")
            reply(r)
            return
        }
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            log("BT_ADDR $carMac: Bluetooth adapter missing or off")
            reply(RESULT_NOT_CONNECTED)
            return
        }
        val ok = adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                val a2dp = proxy as BluetoothA2dp
                try {
                    val connected = a2dp.connectedDevices.any { it.address.equals(carMac, ignoreCase = true) }
                    if (connected) {
                        log("BT_ADDR $carMac: car already connected over A2DP")
                        reply(RESULT_CONNECTED)
                        return
                    }
                    reply(RESULT_NOT_CONNECTED)
                    val device = runCatching { adapter.getRemoteDevice(carMac) }.getOrNull()
                    if (device == null || device.bondState != BluetoothDevice.BOND_BONDED) {
                        log("BT_ADDR $carMac: car not paired with this phone (bond=${device?.bondState}); pair it once in Bluetooth settings")
                        return
                    }
                    if (!needAutoConnect) {
                        log("BT_ADDR $carMac: paired but not connected; car didn't ask to auto-connect")
                        return
                    }
                    val attempt = runCatching {
                        BluetoothA2dp::class.java.getMethod("connect", BluetoothDevice::class.java).invoke(a2dp, device)
                    }
                    log("BT_ADDR $carMac: A2DP connect attempt -> ${attempt.exceptionOrNull()?.let { "refused: ${it.cause ?: it}" } ?: "returned ${attempt.getOrNull()}"}")
                } catch (e: Exception) {
                    log("BT_ADDR $carMac: A2DP check failed: $e")
                } finally {
                    adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy)
                }
            }

            override fun onServiceDisconnected(profile: Int) = Unit
        }, BluetoothProfile.A2DP)
        if (!ok) {
            log("BT_ADDR $carMac: no A2DP profile proxy")
            reply(RESULT_NO_A2DP)
        }
    }

    /** From BluetoothAudioWatch: tell the car when its audio link comes and goes, like QDLink does. */
    fun onA2dpChanged(connected: Boolean) {
        resultSink?.invoke(if (connected) RESULT_CONNECTED else RESULT_DISCONNECTED)
    }
}
