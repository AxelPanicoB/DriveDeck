package dev.caraalink.video

import android.content.ComponentName
import android.content.Context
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
