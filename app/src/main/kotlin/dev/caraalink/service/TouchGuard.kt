package dev.caraalink.service

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.settings.AppSettings

/**
 * Bank apps (Nu and others) refuse to open while an app they don't know has an accessibility service on.
 * DriveDeck's touch service is only needed at the car: it really turns it off after leaving the car and
 * back on when the car is plugged in again. Nothing is hidden: while it's on, any app can see it.
 * Turning it back on needs WRITE_SECURE_SETTINGS (granted by the helper); without it nothing is touched.
 */
object TouchGuard {

    fun canToggle(context: Context) =
        context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** True while the touch service is off because DriveDeck turned it off. */
    fun isOff(context: Context) = prefs(context).getBoolean("off", false)

    private fun me(context: Context) = "${context.packageName}/${CarTouchService::class.java.name}"

    private fun services(context: Context): List<String> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').filter { it.isNotBlank() }

    /** Leaving the car: turns the touch service off, if the driver had it on. */
    fun offAfterCar(context: Context) {
        if (!AppSettings.touchGuard(context) || !canToggle(context) || isOff(context)) return
        if (!CarTouchService.enabled(context)) return
        val me = me(context)
        val rest = services(context).filterNot { it.equals(me, ignoreCase = true) }
        // Remembered first: if writing fails halfway, the next car still turns it back on.
        prefs(context).edit().putBoolean("off", true).commit()
        val r = runCatching {
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, rest.joinToString(":"))
        }
        log(context, "touch service off after the car: ${r.exceptionOrNull()?.message ?: "ok"}")
        if (r.isFailure) prefs(context).edit().putBoolean("off", false).commit()
    }

    /** At the car (or when the driver turns this option off): puts the touch service back on. */
    fun restore(context: Context) {
        if (!isOff(context)) return
        val me = me(context)
        val r = runCatching {
            val now = services(context)
            if (now.none { it.equals(me, ignoreCase = true) }) {
                Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (now + me).joinToString(":"))
            }
            Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }
        prefs(context).edit().putBoolean("off", false).commit()
        log(context, "touch service back on: ${r.exceptionOrNull()?.message ?: "ok"}")
    }

    private fun log(context: Context, msg: String) = DiagnosticLogger(context, "touch-guard").log(msg)

    private fun prefs(context: Context) = context.getSharedPreferences("touch_guard", Context.MODE_PRIVATE)
}
