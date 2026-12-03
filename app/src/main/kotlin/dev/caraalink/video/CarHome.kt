package dev.caraalink.video

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.service.NowPlaying
import dev.caraalink.settings.AppSettings
import kotlin.math.roundToInt

/**
 * Car apps mode frame, like Android Auto's: a rail always on the left (clock,
 * speed, app shortcuts, all apps / home), and on the home screen a column on
 * the right (music with its cover, weather and battery) with the navigation
 * app live between the two. Phone apps open in the space right of the rail.
 * These are overlay windows over the apps; the app drawer comes on demand.
 */
class CarHome(
    private val context: Context,
    private val display: Display,
    private val onOpenApp: (CarApp) -> Unit,
    private val onOpenAa: () -> Unit,
    private val onHome: () -> Unit,
    private val onBack: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val logger = DiagnosticLogger(context, "car-home")
    private val ui = context.createDisplayContext(display)
    private val locations = context.getSystemService(LocationManager::class.java)
    private var railWindow: Dialog? = null
    private var columnWindow: Dialog? = null
    private var drawer: Dialog? = null
    /** A phone app is open: the rail has Back and Home, and there's no column. */
    private var appMode = false

    private lateinit var speed: TextView
    private lateinit var topButton: TextView
    private lateinit var bottomButton: TextView
    private lateinit var shortcuts: LinearLayout
    private lateinit var musicArt: ImageView
    private lateinit var musicShade: View
    private lateinit var musicApp: ImageView
    private lateinit var musicTitle: TextView
    private lateinit var musicArtist: TextView
    private lateinit var playButton: TextView
    private lateinit var weather: TextView
    private lateinit var weatherText: TextView
    private lateinit var battery: TextView
    private var lastFix = 0L
    private var shownArt: Bitmap? = null
    private var shownShortcuts = ""
    private var musicPackage: String? = null

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, TICK_MS)
        }
    }
    private val gps = LocationListener { onLocation(it) }

    val showing: Boolean get() = railWindow != null
    val displayId: Int get() = display.displayId

    val width: Int get() = display.mode.physicalWidth.takeIf { it > 0 } ?: 1760
    val height: Int get() = display.mode.physicalHeight.takeIf { it > 0 } ?: 720
    /** Car pixels the rail takes on the left; apps go right of it. */
    val railWidth: Int get() = dp(RAIL)
    /** Car pixels the column takes on the right of the home screen. */
    val columnWidth: Int get() = minOf(dp(COLUMN), width * 2 / 5)

    /** The home screen: rail and column, the map between them. */
    fun showHome() = show(app = false)

    /** A phone app is open: only the rail, with Back and Home. */
    fun showApp() = show(app = true)

    @SuppressLint("MissingPermission")
    private fun show(app: Boolean) {
        closeDrawer()
        if (railWindow == null) {
            railWindow = overlay(rail(), Gravity.START or Gravity.TOP, railWidth, ViewGroup.LayoutParams.MATCH_PARENT)
            main.removeCallbacks(tick)
            main.postDelayed(tick, TICK_MS)
            runCatching {
                if (locations?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                    locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, gps, Looper.getMainLooper())
                }
            }
        }
        appMode = app
        if (app) {
            columnWindow?.let { runCatching { it.dismiss() } }
            columnWindow = null
        } else if (columnWindow == null) {
            columnWindow = overlay(column(), Gravity.END or Gravity.TOP, columnWidth, ViewGroup.LayoutParams.MATCH_PARENT)
            shownArt = null
        }
        // Back while an app is open; on the home screen nothing (no Android Auto needed here).
        topButton.text = "←"
        topButton.setTextColor(TEXT)
        (topButton.background as GradientDrawable).setColor(CARD)
        topButton.visibility = if (app) View.VISIBLE else View.GONE
        bottomButton.text = if (app) "⌂" else "▦"
        refresh()
    }

    /** Takes everything down (Android Auto or one of our screens takes the car display). */
    fun hide() {
        main.removeCallbacksAndMessages(null)
        runCatching { locations?.removeUpdates(gps) }
        closeDrawer()
        listOfNotNull(railWindow, columnWindow).forEach { runCatching { it.dismiss() } }
        railWindow = null
        columnWindow = null
        shownShortcuts = ""
        shownArt = null
    }

    // --- the windows ---

    private fun overlay(content: View, gravity: Int, width: Int, height: Int, focus: Boolean = false): Dialog {
        val d = object : Dialog(ui, 0) {}
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(content)
        d.setCancelable(false)
        d.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setFormat(PixelFormat.TRANSLUCENT)
            setLayout(width, height)
            setGravity(gravity)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN)
            if (!focus) addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        d.show()
        return d
    }

    /** Left rail: clock and speed, Android Auto, the apps in use, and all apps at the bottom. */
    private fun rail(): View {
        val rail = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(14), 0, dp(14))
            setBackgroundColor(BG)
        }
        rail.addView(TextClock(ui).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            textSize = 22f
            setTextColor(TEXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        speed = label("--", 13f, MUTED).apply { gravity = Gravity.CENTER }
        rail.addView(speed)
        topButton = roundButton("AA", ACCENT, Color.BLACK, 16f) {
            logger.log("rail: back")
            onBack()
        }
        rail.addView(topButton, square(56).apply { topMargin = dp(14) })
        shortcuts = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        rail.addView(shortcuts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f).apply { topMargin = dp(6) })
        bottomButton = roundButton("▦", CARD, TEXT, 24f) {
            if (appMode) {
                logger.log("rail: home")
                onHome()
            } else {
                openDrawer()
            }
        }
        rail.addView(bottomButton, square(56))
        return rail
    }

    /** Right column: the song (cover behind it, tap to open its app), then weather and battery. */
    private fun column(): View {
        val column = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(12), dp(14), dp(12))
            // Solid: the app last opened may still sit under here.
            setBackgroundColor(BG)
        }

        val music = FrameLayout(ui).apply {
            background = round(CARD, 22)
            clipToOutline = true
            // Anywhere on the card but its buttons opens the music app.
            isClickable = true
            setOnClickListener { openMusicApp() }
        }
        musicArt = ImageView(ui).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        music.addView(musicArt, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        musicShade = View(ui).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x66000000, 0xE6000000.toInt()))
        }
        music.addView(musicShade, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val info = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }
        val top = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener { openMusicApp() }
        }
        val titles = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        musicTitle = oneLine(label(ui.getString(R.string.dash_music), 19f, TEXT, bold = true))
        musicArtist = oneLine(label("", 14f, MUTED))
        titles.addView(musicTitle)
        titles.addView(musicArtist)
        top.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        musicApp = ImageView(ui)
        top.addView(musicApp, square(36).apply { marginStart = dp(10) })
        info.addView(top)
        info.addView(View(ui), LinearLayout.LayoutParams(1, 0, 1f))
        val buttons = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playButton = mediaButton("▶", NowPlaying.Button.PLAY_PAUSE, wide = true)
        buttons.addView(playButton, LinearLayout.LayoutParams(dp(110), dp(54)))
        buttons.addView(View(ui), LinearLayout.LayoutParams(0, 1, 1f))
        buttons.addView(mediaButton("⏮", NowPlaying.Button.PREVIOUS), square(54))
        buttons.addView(mediaButton("⏭", NowPlaying.Button.NEXT), square(54).apply { marginStart = dp(12) })
        info.addView(buttons)
        music.addView(info, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        column.addView(music, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.25f))

        val status = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = round(CARD, 22)
        }
        val left = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        weather = label("--°", 26f, TEXT, bold = true).apply { gravity = Gravity.START }
        weatherText = oneLine(label("", 13f, MUTED).apply { gravity = Gravity.START })
        left.addView(weather)
        left.addView(weatherText)
        status.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        battery = label("--", 20f, TEXT, bold = true)
        status.addView(battery)
        column.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.6f).apply { topMargin = dp(10) })
        return column
    }

    // --- app drawer ---

    private fun openDrawer() {
        if (drawer != null) return
        logger.log("app drawer opened")
        val all = CarApps.loadAll(context)
        val page = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF20B0F16.toInt())
            setPadding(dp(28), dp(16), dp(28), dp(8))
        }
        val head = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(label(ui.getString(R.string.car_all_apps), 22f, TEXT, bold = true).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(roundButton("✕", CARD, TEXT, 22f) { closeDrawer() }, square(56))
        page.addView(head)
        val perRow = 8
        val grid = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        all.chunked(perRow).forEach { chunk ->
            val row = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL }
            chunk.forEach { app -> row.addView(drawerTile(app), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
            repeat(perRow - chunk.size) { row.addView(View(ui), LinearLayout.LayoutParams(0, 1, 1f)) }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        }
        page.addView(ScrollView(ui).apply { addView(grid) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        drawer = overlay(page, Gravity.FILL, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, focus = true)
    }

    private fun closeDrawer() {
        drawer?.let { runCatching { it.dismiss() } }
        drawer = null
    }

    private fun drawerTile(app: CarApp) = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(4), dp(8), dp(4), dp(8))
        isClickable = true
        background = round(Color.TRANSPARENT, 18)
        addView(ImageView(ui).apply { setImageDrawable(app.icon) }, square(64))
        addView(oneLine(label(app.label, 13f, TEXT)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        setOnClickListener {
            logger.log("drawer: ${app.packageName}")
            closeDrawer()
            onOpenApp(app)
        }
    }

    // --- live data ---

    private fun onLocation(fix: Location) {
        lastFix = SystemClock.elapsedRealtime()
        speed.text = if (fix.hasSpeed()) "${(fix.speed * 3.6f).roundToInt()} km/h" else "-- km/h"
    }

    private fun openMusicApp() {
        val pkg = musicPackage ?: runCatching { NowPlaying.current(context) }.getOrNull()?.packageName
            ?: return logger.log("music card: nothing playing, no app to open")
        val app = CarApps.forPackage(context, pkg) ?: return logger.log("music card: $pkg has no screen to open")
        logger.log("music card: open $pkg")
        onOpenApp(app)
    }

    private fun refresh() {
        if (!showing) return
        refreshShortcuts()
        if (SystemClock.elapsedRealtime() - lastFix > STALE_MS) speed.text = "-- km/h"
        if (appMode) return

        val track = runCatching { NowPlaying.current(context) }.getOrNull()
        setIfChanged(musicTitle, track?.title ?: ui.getString(R.string.dash_music))
        setIfChanged(musicArtist, track?.artist ?: "")
        playButton.text = if (track?.playing == true) "❚❚" else "▶"
        val art = track?.art
        if (art !== shownArt) {
            shownArt = art
            musicArt.setImageBitmap(art)
            musicShade.visibility = if (art != null) View.VISIBLE else View.GONE
        }
        val appIcon = track?.packageName?.let { runCatching { context.packageManager.getApplicationIcon(it) }.getOrNull() }
        musicApp.setImageDrawable(appIcon)

        if (AppSettings.dashWeather(context)) {
            DashWeather.refreshIfStale(context) { main.post { refresh() } }
            val w = DashWeather.latest
            weather.text = if (w == null) "--°" else "${DashWeather.symbol(w.code, w.isDay)} ${w.tempC}°C"
            weatherText.text = ui.getString(if (w == null) R.string.weather_loading else DashWeather.describe(w.code))
        } else {
            weather.text = "--°"
            weatherText.text = ui.getString(R.string.weather_off)
        }

        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = status?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && s > 0) l * 100 / s else null
        }
        val charging = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
        battery.text = if (level == null) "--" else "${if (charging) "⚡" else "🔋"} $level %"
        battery.setTextColor(if (level != null && level <= 15 && !charging) AMBER else TEXT)
    }

    /** Shortcuts: the map app, what's playing, then the usual driving apps, five at most. */
    private fun refreshShortcuts() {
        val track = runCatching { NowPlaying.current(context) }.getOrNull()
        musicPackage = track?.packageName
        val wanted = buildList {
            CarApps.mapApp(context)?.let { add(it) }
            track?.packageName?.let { pkg -> CarApps.forPackage(context, pkg)?.let { add(it) } }
            addAll(CarApps.load(context))
        }.distinctBy { it.packageName }.take(SHORTCUTS)
        val key = wanted.joinToString(",") { it.packageName }
        if (key != shownShortcuts) {
            shownShortcuts = key
            shortcuts.removeAllViews()
            wanted.forEach { app ->
                shortcuts.addView(ImageView(ui).apply {
                    setImageDrawable(app.icon)
                    contentDescription = app.label
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    isClickable = true
                    setOnClickListener {
                        logger.log("rail: ${app.packageName}")
                        onOpenApp(app)
                    }
                }, square(56).apply { topMargin = dp(8) })
            }
        }
    }

    // --- small builders ---

    private fun mediaButton(symbol: String, button: NowPlaying.Button, wide: Boolean = false) =
        label(symbol, 22f, if (wide) Color.BLACK else TEXT, bold = true).apply {
            background = if (wide) round(TEXT, 27) else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
            isClickable = true
            setOnClickListener {
                val how = runCatching { NowPlaying.press(context, button) }.getOrElse { "failed: $it" }
                logger.log("media $button -> $how")
                main.postDelayed({ refresh() }, 500)
            }
        }

    private fun roundButton(text: String, bg: Int, fg: Int, size: Float, onClick: () -> Unit) = label(text, size, fg, bold = true).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(ui).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
    }

    private fun oneLine(view: TextView) = view.apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun setIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private fun square(sizeDp: Int) = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))

    private fun round(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ui.resources.displayMetrics).toInt()

    private companion object {
        const val RAIL = 84
        const val COLUMN = 400
        const val SHORTCUTS = 5
        const val TICK_MS = 2_000L
        const val STALE_MS = 5_000L
        val BG = Color.parseColor("#FF0B0F16")
        val CARD = Color.parseColor("#F21B2230")
        val TEXT = Color.parseColor("#F1F5F9")
        val MUTED = Color.parseColor("#A9B4C2")
        val ACCENT = Color.parseColor("#5EEAD4")
        val AMBER = Color.parseColor("#FBBF24")
    }
}
