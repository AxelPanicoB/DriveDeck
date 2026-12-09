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

    // --- the full list, kept in memory ---
    // Loading every icon took over 10 s on a realme (ColorOS themes each one): on the main thread the car
    // screen froze, Android closed DriveDeck as not responding and the car connection dropped.

    @Volatile private var allCache: List<CarApp>? = null
    @Volatile private var allAt = 0L
    private val waiting = mutableListOf<(List<CarApp>) -> Unit>()
    private var loading = false
    private const val ALL_FRESH_MS = 10 * 60_000L

    /** The full list if it's in memory (a stale one is refreshed in the background); null: [loadAllAsync] first. */
    fun allNow(context: Context): List<CarApp>? {
        val list = allCache ?: return null
        if (android.os.SystemClock.elapsedRealtime() - allAt > ALL_FRESH_MS) loadAllAsync(context)
        return list
    }

    /** Loads the full list off the main thread; [done] runs on the main thread with it. */
    fun loadAllAsync(context: Context, done: ((List<CarApp>) -> Unit)? = null) {
        val app = context.applicationContext
        synchronized(waiting) {
            done?.let { waiting += it }
            if (loading) return
            loading = true
        }
        Thread({
            val list = runCatching { loadAll(app) }.getOrNull()
            if (list != null) {
                allCache = list
                allAt = android.os.SystemClock.elapsedRealtime()
            }
            val callbacks = synchronized(waiting) { loading = false; waiting.toList().also { waiting.clear() } }
            val result = list ?: allCache.orEmpty()
            if (callbacks.isNotEmpty()) {
                android.os.Handler(android.os.Looper.getMainLooper()).post { callbacks.forEach { it(result) } }
            }
        }, "car-apps").apply { isDaemon = true }.start()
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

    /** Ride apps, for drivers and riders: they open with the music apps offered beside them. */
    private val RIDE_APPS = setOf(
        "com.ubercab.driver", "com.ubercab", "com.didiglobal.driver", "com.didi.global.driver",
        "com.didiglobal.passenger", "sinet.startup.inDriver", "com.cabify.driver", "com.cabify.rider",
    )
    // By name too, for versions with another package; not "DiDi/Uber": DiDi Food and Uber Eats aren't rides.
    private val RIDE_NAMES = listOf("indrive", "cabify")

    fun isRideApp(app: CarApp) =
        app.packageName in RIDE_APPS || RIDE_NAMES.any { app.label.lowercase().startsWith(it) }

    /** Music apps people use in the car, in this order; the one playing [playing] goes first. */
    private val MUSIC_APPS = listOf(
        "com.spotify.music", "com.google.android.apps.youtube.music", "com.google.android.youtube",
        "com.amazon.mp3", "com.apple.android.music", "deezer.android.app", "com.soundcloud.android", "com.aspiro.tidal",
    )

    fun musicApps(context: Context, playing: String?): List<CarApp> =
        (listOfNotNull(playing) + MUSIC_APPS).distinct().mapNotNull { forPackage(context, it) }.take(6)

    /** The navigation app the car's home screen shows live behind everything: Maps, else Waze. */
    fun mapApp(context: Context): CarApp? =
        forPackage(context, "com.google.android.apps.maps") ?: forPackage(context, "com.waze")

    // --- the rail the driver picked (long press in the car's app drawer) ---

    const val RAIL_MAX = 6

    private fun prefs(context: Context) = context.getSharedPreferences("car_apps", Context.MODE_PRIVATE)

    /** Split screen: the first pane's share of the room, as the driver last left it. */
    fun splitRatio(context: Context): Float = prefs(context).getFloat("split_ratio", 0.5f)

    fun setSplitRatio(context: Context, ratio: Float) = prefs(context).edit().putFloat("split_ratio", ratio).apply()

    /** Split screen: the second pane goes on the left, as the driver last left it. */
    fun splitSwapped(context: Context): Boolean = prefs(context).getBoolean("split_swapped", false)

    fun setSplitSwapped(context: Context, swapped: Boolean) = prefs(context).edit().putBoolean("split_swapped", swapped).apply()

    // --- how often each app was opened on the car, for the drawer's "most used" row ---

    private fun uses(context: Context): Map<String, Int> =
        prefs(context).getString("uses", "").orEmpty().split(',').mapNotNull { e ->
            val (pkg, n) = e.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            n.toIntOrNull()?.let { pkg to it }
        }.toMap()

    fun noteOpened(context: Context, pkg: String) {
        val now = uses(context).toMutableMap()
        now[pkg] = (now[pkg] ?: 0) + 1
        prefs(context).edit().putString("uses", now.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()
    }

    // --- the app left open when the car went away, to open again on the next connection ---

    /** [pkg]: the app on screen when the car disconnected, null if it was the map home. */
    fun noteLeft(context: Context, pkg: String?, music: Boolean) =
        prefs(context).edit().putString("left", pkg).putBoolean("left_music", music)
            .putLong("left_at", System.currentTimeMillis()).apply()

    /** Whether music was playing when the car left, less than [maxAgeMs] ago. */
    fun musicWhenLeft(context: Context, maxAgeMs: Long): Boolean {
        val p = prefs(context)
        return p.getBoolean("left_music", false) && System.currentTimeMillis() - p.getLong("left_at", 0) <= maxAgeMs
    }

    /** The app to open again, if the car left with one on screen less than [maxAgeMs] ago. */
    fun left(context: Context, maxAgeMs: Long): CarApp? {
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong("left_at", 0) > maxAgeMs) return null
        return p.getString("left", null)?.let { forPackage(context, it) }
    }

    /** The [count] apps of [all] opened most on the car, most first. */
    fun mostUsed(context: Context, all: List<CarApp>, count: Int): List<CarApp> {
        val n = uses(context)
        return all.filter { (n[it.packageName] ?: 0) > 0 }.sortedByDescending { n[it.packageName] }.take(count)
    }

    /** The rail's apps as the driver arranged them, or null while they haven't. */
    private fun picked(context: Context): List<String>? =
        prefs(context).getString("rail", null)?.split(',')?.filter { it.isNotEmpty() }

    /** Packages on the car's rail, in order. */
    fun railPackages(context: Context): List<String> = picked(context) ?: defaultRail(context)

    /** Until the driver picks: the map, their music app, YouTube, then the ride apps. Same order every time. */
    private fun defaultRail(context: Context): List<String> {
        val music = MUSIC_APPS.filter { it != YOUTUBE }.firstOrNull { forPackage(context, it) != null }
        val youtube = YOUTUBE.takeIf { forPackage(context, it) != null }
        return (listOfNotNull(mapApp(context)?.packageName, music, youtube) + load(context).map { it.packageName })
            .distinct().take(RAIL_MAX)
    }

    private const val YOUTUBE = "com.google.android.youtube"

    /** Whether the driver arranged the rail themselves (else it follows what's playing too). */
    fun railPicked(context: Context) = picked(context) != null

    fun rail(context: Context): List<CarApp> = railPackages(context).mapNotNull { forPackage(context, it) }

    /** Puts [pkg] on the rail or takes it off; false when the rail already holds [max] (what the car shows). */
    fun toggleRail(context: Context, pkg: String, max: Int = RAIL_MAX): Boolean {
        val list = railPackages(context).toMutableList()
        if (pkg in list) list.remove(pkg) else if (list.size >= max.coerceAtMost(RAIL_MAX)) return false else list.add(pkg)
        prefs(context).edit().putString("rail", list.joinToString(",")).apply()
        return true
    }

    /**
     * Apps the driver wants upright, as on the phone (a calculator, a shop, a puzzle): on the car they get a
     * phone-shaped area in the middle instead of being stretched across the wide screen.
     */
    fun isVertical(context: Context, pkg: String?): Boolean = pkg != null && pkg in verticalPackages(context)

    /** Upright or across the screen again; returns whether [pkg] is upright now. */
    fun toggleVertical(context: Context, pkg: String): Boolean {
        val set = verticalPackages(context).toMutableSet()
        val now = if (pkg in set) { set.remove(pkg); false } else { set.add(pkg); true }
        prefs(context).edit().putString("vertical", set.joinToString(",")).apply()
        return now
    }

    private fun verticalPackages(context: Context): Set<String> =
        prefs(context).getString("vertical", null)?.split(',')?.filter { it.isNotBlank() }?.toSet() ?: VERTICAL_DEFAULT

    /** Calculators, and cameras: stretched across the car screen their buttons end up all over it. */
    private val VERTICAL_DEFAULT = setOf(
        "com.miui.calculator", "com.google.android.calculator", "com.sec.android.app.popupcalculator",
        "com.android.camera", "com.google.android.GoogleCamera", "com.sec.android.app.camera",
    )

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
