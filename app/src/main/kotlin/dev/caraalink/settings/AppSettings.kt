package dev.caraalink.settings

import dev.caraalink.wireless.RememberedCar
import android.content.Context
import androidx.preference.PreferenceManager

/**
 * Typed reads over the preferences declared in res/xml/root_preferences.xml.
 * Nothing in the capture/protocol pipeline consumes these yet — they're wired
 * up as that code lands (see claude/roadmap.md Phase 2/3). Keys here must
 * stay in sync with root_preferences.xml.
 */
object AppSettings {

    enum class ResolutionMode { AUTO, CUSTOM }
    enum class AaAudioRoute { BT_PREFERRED, DEVICE_ONLY, PHONE_DIRECT }
    enum class CarOrientation { AUTO, LANDSCAPE, PORTRAIT }
    enum class AaFillMode { FIT, FILL }

    private fun prefs(context: Context) =
        PreferenceManager.getDefaultSharedPreferences(context)

    fun setupComplete(context: Context): Boolean = prefs(context).getBoolean("setup_complete", false)
    fun setSetupComplete(context: Context, value: Boolean) = prefs(context).edit().putBoolean("setup_complete", value).apply()
    fun devModeConfirmed(context: Context): Boolean = prefs(context).getBoolean("dev_mode_confirmed", false)
    fun setDevModeConfirmed(context: Context, value: Boolean) = prefs(context).edit().putBoolean("dev_mode_confirmed", value).apply()
    fun batterySkipped(context: Context): Boolean = prefs(context).getBoolean("battery_skipped", false)
    fun setBatterySkipped(context: Context) = prefs(context).edit().putBoolean("battery_skipped", true).apply()
    fun musicSkipped(context: Context): Boolean = prefs(context).getBoolean("music_skipped", false)
    fun setMusicSkipped(context: Context) = prefs(context).edit().putBoolean("music_skipped", true).apply()
    fun carConnectedOnce(context: Context): Boolean = prefs(context).getBoolean("car_connected_once", false)
    fun setCarConnectedOnce(context: Context) = prefs(context).edit().putBoolean("car_connected_once", true).apply()

    fun supportHelped(context: Context): Boolean = prefs(context).getBoolean("support_helped", false)
    fun setSupportHelped(context: Context) = prefs(context).edit().putBoolean("support_helped", true).apply()
    fun supported(context: Context): Boolean = prefs(context).getBoolean("support_supported", false)
    fun setSupported(context: Context) = prefs(context).edit().putBoolean("support_supported", true).apply()
    fun supportPopupShownAt(context: Context): Long = prefs(context).getLong("support_popup_shown_at", 0L)
    fun setSupportPopupShownAt(context: Context, at: Long) = prefs(context).edit().putLong("support_popup_shown_at", at).apply()
    fun supportCarPageShownAt(context: Context): Long = prefs(context).getLong("support_car_page_shown_at", 0L)
    fun setSupportCarPageShownAt(context: Context, at: Long) = prefs(context).edit().putLong("support_car_page_shown_at", at).apply()

    /** Developer tools: as if Android Auto just worked and no ask was ever shown. */
    fun resetSupportAsks(context: Context) = prefs(context).edit()
        .putBoolean("support_helped", true).putBoolean("support_supported", false)
        .putLong("support_popup_shown_at", 0L).putLong("support_car_page_shown_at", 0L).apply()

    fun wirelessCar(context: Context): RememberedCar? {
        val p = prefs(context)
        val address = p.getString("wireless_car_address", null) ?: return null
        return RememberedCar(p.getString("wireless_car_name", null) ?: address, address)
    }

    fun setWirelessCar(context: Context, car: RememberedCar?) = prefs(context).edit()
        .putString("wireless_car_name", car?.name).putString("wireless_car_address", car?.address).apply()

    fun resolutionMode(context: Context): ResolutionMode =
        when (prefs(context).getString("video_resolution_mode", "auto")) {
            "custom" -> ResolutionMode.CUSTOM
            else -> ResolutionMode.AUTO
        }

    /** Only meaningful when [resolutionMode] is CUSTOM; null falls back to AUTO behavior. */
    fun customResolution(context: Context): Pair<Int, Int>? {
        val w = prefs(context).getString("video_resolution_custom_width", null)?.toIntOrNull()
        val h = prefs(context).getString("video_resolution_custom_height", null)?.toIntOrNull()
        return if (w != null && h != null) w to h else null
    }

    /**
     * Shape of the actual head unit panel -- picks which AA resolution set
     * is valid. Defaults to AUTO, which goes by what the car itself reported
     * in its `CONFIG_CAPTURE` ([dev.caraalink.link.CarScreenInfo]); the
     * manual landscape/portrait options stay for when that hasn't happened
     * yet (e.g. the on-phone preview before ever connecting to a car) or the
     * car is wrong/unavailable.
     */
    fun carOrientation(context: Context): CarOrientation =
        when (prefs(context).getString("car_orientation", "auto")) {
            "landscape" -> CarOrientation.LANDSCAPE
            "portrait" -> CarOrientation.PORTRAIT
            else -> CarOrientation.AUTO
        }

    fun frameRate(context: Context): Int =
        prefs(context).getString("video_frame_rate", "30")?.toIntOrNull() ?: 30

    fun videoBitrateKbps(context: Context): Int =
        prefs(context).getString("video_bitrate_kbps", "6000")?.toIntOrNull() ?: 6000

    /**
     * Auto-detect replicates the exact formula CarDisplay.attach() already
     * uses for the car's own virtual display -- scaled off the video's own
     * [width]x[height], not the phone's screen density (that sized the car
     * home screen correctly; the phone's own density has nothing to do with
     * how big things render on the car's panel). Manual is a straight AA
     * `density` value.
     */
    fun videoDpi(context: Context, width: Int, height: Int): Int {
        if (videoDpiAuto(context)) {
            val base = minOf(width, height) / 720f * 213
            return (base * aaSize(context).scale).toInt().coerceIn(120, 320)
        }
        return manualVideoDpi(context)
    }

    /**
     * How big Android Auto's UI draws on the car: scales the auto DPI. On a
     * real car a HIGHER declared density made AA's UI look SMALLER (see
     * SettingsActivity.updateDpiSummary), so "larger" lowers the DPI.
     */
    enum class AaSize(val key: String, val scale: Float) {
        SMALL("small", 1.15f), NORMAL("normal", 1.0f), LARGE("large", 0.87f), XLARGE("xlarge", 0.75f),
    }

    fun aaSize(context: Context): AaSize {
        val key = prefs(context).getString("aa_size", AaSize.NORMAL.key)
        return AaSize.values().firstOrNull { it.key == key } ?: AaSize.NORMAL
    }

    fun setAaSize(context: Context, size: AaSize) = prefs(context).edit().putString("aa_size", size.key).apply()

    /**
     * For phones that heat up or lag: Android Auto at 720p/30, and the
     * video to the car capped at 24 fps with a lower bitrate.
     */
    fun performanceMode(context: Context): Boolean = prefs(context).getBoolean("performance_mode", false)

    fun setPerformanceMode(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("performance_mode", on).apply()

    /** Look of the car's home screen. AUTO = Sky by day, Night after dark. */
    enum class DashTheme(val key: String) { AUTO("auto"), NIGHT("night"), SKY("sky"), MINT("mint"), GALAXY("galaxy") }

    fun dashTheme(context: Context): DashTheme =
        prefs(context).getString("dash_theme", null).let { k -> DashTheme.values().firstOrNull { it.key == k } } ?: DashTheme.AUTO

    fun setDashTheme(context: Context, theme: DashTheme) =
        prefs(context).edit().putString("dash_theme", theme.key).apply()

    /** The driver's own photo of their car, shown on the car's home screen. */
    fun carPhoto(context: Context): java.io.File = java.io.File(context.filesDir, "car_photo.jpg")

    /** Weather on the car's home screen: sends a rounded location (~1 km) to Open-Meteo. */
    fun dashWeather(context: Context): Boolean = prefs(context).getBoolean("dash_weather", true)

    /** Notices on the car screen: null until the driver answers the question the car asks the first time. */
    fun carNotices(context: Context): Boolean? =
        if (prefs(context).contains("car_notices")) prefs(context).getBoolean("car_notices", true) else null

    fun setCarNotices(context: Context, on: Boolean) = prefs(context).edit().putBoolean("car_notices", on).apply()

    /** The car screen a little darker at night, so it doesn't dazzle. */
    fun nightDim(context: Context): Boolean = prefs(context).getBoolean("night_dim", true)

    fun setNightDim(context: Context, on: Boolean) = prefs(context).edit().putBoolean("night_dim", on).apply()

    /** Car apps home: a dark clock after a while untouched and parked; a tap brings the screen back. */
    fun screenSaver(context: Context): Boolean = prefs(context).getBoolean("screen_saver", true)

    fun setScreenSaver(context: Context, on: Boolean) = prefs(context).edit().putBoolean("screen_saver", on).apply()

    /** Minutes parked and untouched before the screen saver: one of [SCREEN_SAVER_CHOICES]. */
    fun screenSaverMinutes(context: Context): Int =
        prefs(context).getInt("screen_saver_min", 10).takeIf { it in SCREEN_SAVER_CHOICES } ?: 10

    fun setScreenSaverMinutes(context: Context, minutes: Int) = prefs(context).edit().putInt("screen_saver_min", minutes).apply()

    val SCREEN_SAVER_CHOICES = listOf(5, 10, 15, 30)

    /** Turn Developer options off after leaving the car, so bank apps open; back on at the car. */
    /** The helper resets the USB when the car never asks for the phone (like replugging the cable). */
    fun usbKick(context: Context): Boolean = prefs(context).getBoolean("usb_kick", true)

    fun setUsbKick(context: Context, on: Boolean) = prefs(context).edit().putBoolean("usb_kick", on).apply()

    /** Android 12 and older sleep the car screen with the phone's: keep the phone's on (dimmed) while at the car. */
    val screenAwakeApplies: Boolean get() = android.os.Build.VERSION.SDK_INT < 33

    fun screenAwake(context: Context): Boolean = prefs(context).getBoolean("screen_awake", true)

    fun setScreenAwake(context: Context, on: Boolean) = prefs(context).edit().putBoolean("screen_awake", on).apply()

    fun debugGuard(context: Context): Boolean = prefs(context).getBoolean("debug_guard", false)

    fun setDebugGuard(context: Context, on: Boolean) = prefs(context).edit().putBoolean("debug_guard", on).apply()

    /** Turn the accessibility touch service off after leaving the car, so bank apps open; back on at the car. */
    fun touchGuard(context: Context): Boolean = prefs(context).getBoolean("touch_guard", true)

    fun setTouchGuard(context: Context, on: Boolean) = prefs(context).edit().putBoolean("touch_guard", on).apply()

    fun setDashWeather(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("dash_weather", on).apply()

    /** Car apps mode: phone apps open on the car screen through the Wireless debugging helper. */
    fun carApps(context: Context): Boolean =
        prefs(context).getBoolean("car_apps", android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R)

    fun setCarApps(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean("car_apps", on).apply()

    /** True if the auto-DPI formula is in use; false means a manual value was set. */
    fun videoDpiAuto(context: Context): Boolean = prefs(context).getBoolean("video_dpi_auto", true)

    fun manualVideoDpi(context: Context): Int =
        prefs(context).getString("video_dpi_manual", "160")?.toIntOrNull() ?: 160

    fun verboseLogging(context: Context): Boolean =
        prefs(context).getBoolean("debug_verbose_logging", false)

    fun debugOverlay(context: Context): Boolean =
        prefs(context).getBoolean("debug_overlay", false)

    fun autoSaveCrashLog(context: Context): Boolean =
        prefs(context).getBoolean("auto_save_crash_log", true)

    /**
     * When on (default), `AaServiceDiscovery.configFromSettings()` computes
     * `width_margin`/`height_margin` automatically from the car's real
     * reported screen size (CarScreenInfo) vs. the chosen AA resolution's
     * aspect ratio, instead of leaving it at 0 (plain letterbox/pillarbox)
     * or requiring a manually-typed debug value. The per-side-vs-total
     * semantics of the wire field are still unconfirmed (claude/roadmap.md)
     * -- turn this off if a live test shows the crop going the wrong way.
     */
    fun aaAutoCrop(context: Context): Boolean =
        prefs(context).getBoolean("aa_auto_crop", true)

    /**
     * Separate from Custom resolution (which is an exact owner-typed WxH):
     * a one-tap "send AA a smaller frame" toggle. AA's own adaptive bitrate
     * is out of our control (confirmed: no bitrate field in its
     * VideoConfiguration proto at all -- see AaServiceDiscovery docs), so
     * the one lever left for blockiness is fewer pixels per frame at the
     * same bitrate. Only applies to the plain auto-resolution path --
     * Custom resolution still wins outright when it's set.
     */
    fun videoDownscale720p(context: Context): Boolean =
        prefs(context).getBoolean("video_downscale_720p", true)

    /** Moves every install once onto 720p at 30 fps, which tested much faster than 1080p at 60. */
    fun applyFastVideoDefaults(context: Context) {
        val p = prefs(context)
        if (p.getBoolean("fast_video_defaults", false)) return
        p.edit().putBoolean("video_downscale_720p", true).putString("video_frame_rate", "30")
            .putBoolean("fast_video_defaults", true).apply()
    }

    /**
     * AA only offers 9 fixed resolutions (see AaServiceDiscovery), none of
     * which matches CarbitLink's own 2.67:1 panel (confirmed: 1920x720) --
     * so AA's video can never exactly fill that screen no matter which of
     * the 9 is picked. FIT (default) letterboxes/pillarboxes so nothing is
     * ever cropped; FILL scales up to cover the whole panel at the cost of
     * clipping some of AA's UI off the top/bottom or sides.
     */
    fun aaFillMode(context: Context): AaFillMode =
        when (prefs(context).getString("aa_fill_mode", "fit")) {
            "fill" -> AaFillMode.FILL
            else -> AaFillMode.FIT
        }

    fun aaAudioRoute(context: Context): AaAudioRoute =
        when (prefs(context).getString("aa_audio_route", "phone_direct")) {
            "device_only" -> AaAudioRoute.DEVICE_ONLY
            "bt_preferred" -> AaAudioRoute.BT_PREFERRED
            else -> AaAudioRoute.PHONE_DIRECT
        }

    fun updateAutoCheck(context: Context): Boolean =
        prefs(context).getBoolean("update_auto_check", true)
}
