package dev.caraalink.shell

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import dev.caraalink.diagnostics.DiagnosticLogger

/**
 * Bank apps refuse to open while Developer options are on. When the user asks for it, DriveDeck turns them
 * off after leaving the car and back on when the car is plugged in again. It really switches them off
 * (WRITE_SECURE_SETTINGS, granted by the helper), it doesn't hide anything from other apps.
 */
object DebugGuard {
    private const val DEV = Settings.Global.DEVELOPMENT_SETTINGS_ENABLED
    private const val ADB = Settings.Global.ADB_ENABLED
    private const val ADB_WIFI = "adb_wifi_enabled"

    fun canToggle(context: Context) =
        context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** True while debugging is off because DriveDeck turned it off. */
    fun isOff(context: Context) = prefs(context).getBoolean("off", false)

    /** Leaving the car: turns Developer options off, remembering what was on. */
    fun offAfterCar(context: Context) {
        if (!dev.caraalink.settings.AppSettings.debugGuard(context) || !canToggle(context) || isOff(context)) return
        val resolver = context.contentResolver
        if (Settings.Global.getInt(resolver, DEV, 0) != 1) return
        val adb = Settings.Global.getInt(resolver, ADB, 0) == 1
        val wifi = Settings.Global.getInt(resolver, ADB_WIFI, 0) == 1
        prefs(context).edit().putBoolean("off", true).putBoolean("adb", adb).putBoolean("wifi", wifi).commit()
        val r = runCatching {
            Settings.Global.putInt(resolver, ADB_WIFI, 0)
            Settings.Global.putInt(resolver, ADB, 0)
            Settings.Global.putInt(resolver, DEV, 0)
        }
        log(context, "debugging off after the car (usb was ${if (adb) "on" else "off"}, wireless ${if (wifi) "on" else "off"}): ${r.exceptionOrNull()?.message ?: "ok"}")
        if (r.isFailure) restore(context)
    }

    /** At the car, or when the user starts the car apps: puts back what [offAfterCar] turned off. */
    fun restore(context: Context) {
        if (!isOff(context)) return
        val p = prefs(context)
        val resolver = context.contentResolver
        val r = runCatching {
            Settings.Global.putInt(resolver, DEV, 1)
            if (p.getBoolean("adb", false)) Settings.Global.putInt(resolver, ADB, 1)
            if (p.getBoolean("wifi", false)) Settings.Global.putInt(resolver, ADB_WIFI, 1)
        }
        p.edit().putBoolean("off", false).commit()
        log(context, "debugging back on: ${r.exceptionOrNull()?.message ?: "ok"}")
    }

    private fun log(context: Context, msg: String) = DiagnosticLogger(context, "debug-guard").log(msg)

    private fun prefs(context: Context) = context.getSharedPreferences("debug_guard", Context.MODE_PRIVATE)
}
