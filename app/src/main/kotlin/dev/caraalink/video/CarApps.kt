package dev.caraalink.video

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable

/** A phone app the car's home screen can open on the car display. */
class CarApp(val packageName: String, val component: ComponentName, val label: String, val icon: Drawable)

object CarApps {

    /** Driving apps, in the order they get a place on the home screen; only installed ones show. */
    private val CANDIDATES = listOf(
        "com.google.android.apps.maps",
        "com.waze",
        "com.ubercab.driver",
        "com.didiglobal.driver",
        "com.didi.global.driver",
        "sinet.startup.inDriver",
        "com.spotify.music",
        "com.google.android.youtube",
        "com.google.android.apps.youtube.music",
        "com.ubercab",
        "com.didiglobal.passenger",
    )

    const val MAX = 5

    /** Every app with a launcher icon, by name, for the car's app drawer. */
    fun loadAll(context: Context): List<CarApp> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .mapNotNull { info ->
                runCatching {
                    val a = info.activityInfo
                    CarApp(a.packageName, ComponentName(a.packageName, a.name), info.loadLabel(pm).toString(), info.loadIcon(pm))
                }.getOrNull()
            }
            .sortedBy { it.label.lowercase() }
    }

    /** The app [packageName] as something the car can open, if it has a launcher entry. */
    fun forPackage(context: Context, packageName: String): CarApp? {
        val pm = context.packageManager
        val launch = pm.getLaunchIntentForPackage(packageName) ?: return null
        val component = launch.component ?: launch.resolveActivity(pm) ?: return null
        return runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            CarApp(packageName, component, pm.getApplicationLabel(info).toString(), pm.getApplicationIcon(info))
        }.getOrNull()
    }

    /** The navigation app the car's home screen shows live behind everything: Maps, else Waze. */
    fun mapApp(context: Context): CarApp? =
        forPackage(context, "com.google.android.apps.maps") ?: forPackage(context, "com.waze")

    fun load(context: Context): List<CarApp> {
        val pm = context.packageManager
        return CANDIDATES.mapNotNull { pkg ->
            val launch = pm.getLaunchIntentForPackage(pkg) ?: return@mapNotNull null
            val component = launch.component ?: launch.resolveActivity(pm) ?: return@mapNotNull null
            runCatching {
                val info = pm.getApplicationInfo(pkg, 0)
                CarApp(pkg, component, pm.getApplicationLabel(info).toString(), pm.getApplicationIcon(info))
            }.getOrNull()
        }.take(MAX)
    }
}
