package dev.caraalink.video

import android.app.Dialog
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.graphics.Rect
import android.view.Display
import dev.caraalink.diagnostics.DiagnosticLogger
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager

/**
 * Owns what the car sees. One private virtual display (never seen by DeX)
 * renders into the encoder's surface and shows Android Auto or a status screen.
 * All work happens on the main thread.
 */
class CarDisplay(
    private val context: Context,
    private val onOpenAa: () -> Unit,
) {
    enum class Mode { STATUS, AA, APP }

    private val main = Handler(Looper.getMainLooper())
    private val logger = DiagnosticLogger(context, "car-display")
    private var carDisplay: VirtualDisplay? = null
    /** Car apps mode: the helper's display, which we draw on but don't own. */
    private var external: Display? = null
    /** Car apps mode: opens a phone app on the car display (in the given area, or full screen), and sends it Back. */
    @Volatile var appLauncher: ((CarApp, Rect?) -> Unit)? = null
    @Volatile var appBack: (() -> Unit)? = null
    /** Car apps mode: closes the app windows on the car display, which always sit above our own screens. */
    @Volatile var appClear: (() -> Unit)? = null
    /** Car apps mode: brings [CarHostActivity] up (again) on the helper's display. */
    @Volatile var hostLauncher: (() -> Unit)? = null
    private var presentation: Dialog? = null
    /** Car apps mode: the Home/Back pill over a full-screen phone app, if the rail can't be shown. */
    private var appBar: Dialog? = null
    /** Car apps mode: the rail (always) and the home screen's column, floating over the apps. */
    private var home: CarHome? = null
    /** Car apps mode: a phone app (or the map) sits above our host activity. */
    private var covered = false
    @Volatile var mode = Mode.STATUS
        private set
    /** Last status screen shown; stays put while Android Auto is on screen. */
    @Volatile var screen = CarScreen.STARTING
        private set
    private var touchDownAt = 0L

    /** Point the car display at a (new) encoder surface of [w]x[h]. */
    fun attach(surface: Surface, w: Int, h: Int) = main.post {
        if (external != null) CarHostActivity.close()
        external = null
        val dpi = dpiFor(w, h)
        val existing = carDisplay
        if (existing == null) {
            val dm = context.getSystemService(DisplayManager::class.java)
            carDisplay = dm.createVirtualDisplay("CarAALink", w, h, dpi, surface, 0)
            if (carDisplay == null) logger.log("createVirtualDisplay returned null -- the car gets no picture")
        } else {
            existing.resize(w, h, dpi)
            existing.surface = surface
        }
        showCurrent()
    }

    /** Car apps mode: show everything on the helper's [display] instead of a display of our own. */
    fun attachExternal(display: Display) = main.post {
        carDisplay?.release()
        carDisplay = null
        if (external?.displayId != display.displayId) presentation?.dismiss()
        if (external?.displayId != display.displayId) presentation = null
        external = display
        showCurrent()
    }

    /** Car apps mode: our screens need [CarHostActivity] on the car display; open it and show them once it's up. */
    private fun ensureHost(display: Display): Boolean {
        if (CarHostActivity.on(display.displayId) != null) return true
        CarHostActivity.onReady = { main.post { if (external?.displayId == display.displayId) showCurrent() } }
        val launch = hostLauncher
        if (launch == null) logger.log("no way to open the car host activity") else launch()
        return false
    }

    /** Opens [app] on the car screen right of the rail, like Android Auto; full screen with a Home/Back pill if the rail can't show. */
    fun openApp(app: CarApp) = main.post {
        val display = external ?: return@post
        val launch = appLauncher ?: return@post
        logger.log("open app ${app.packageName}")
        mode = Mode.APP
        covered = true
        appBar?.dismiss()
        appBar = null
        val h = carHome(display)
        val railShown = try {
            h.showApp()
            true
        } catch (e: Exception) {
            logger.log("rail unavailable: $e")
            h.hide()
            false
        }
        if (railShown) {
            // Full screen under the rail: HyperOS minimizes and shuffles app windows, never full-screen apps.
            launch(app, null)
            return@post
        }
        launch(app, null)
        appBar = try {
            CarAppBar(context, display, onHome = { showStatus(screen) }, onBack = { appBack?.invoke() }).also { it.show() }
        } catch (e: Exception) {
            logger.log("home/back pill unavailable, use the car's keys: $e")
            null
        }
    }

    fun showStatus(screen: CarScreen) = main.post {
        this.screen = screen
        mode = Mode.STATUS
        appBar?.dismiss()
        appBar = null
        showCurrent()
    }

    /**
     * Shows a live Android Auto session at [videoWidth]x[videoHeight] (the
     * resolution actually negotiated with the phone -- see
     * AaServiceDiscovery.configFromSettings()). [onSurface]/[onTouch] wire
     * the decoder and touch forwarding; the caller (CarSession) owns the
     * actual AaSessionProbe/AaVideoDecoder/AaAudioPlayer.
     */
    fun showAa(
        videoWidth: Int,
        videoHeight: Int,
        widthMargin: Int = 0,
        heightMargin: Int = 0,
        onSurface: (Surface?) -> Unit,
        onTouch: (pointers: List<Triple<Int, Int, Int>>, actionIndex: Int, action: Int) -> Unit,
    ) = main.post {
        aaVideoSize = videoWidth to videoHeight
        aaMargin = widthMargin to heightMargin
        aaOnSurface = onSurface
        aaOnTouch = onTouch
        mode = Mode.AA
        showCurrent()
    }

    private var aaVideoSize: Pair<Int, Int>? = null
    private var aaMargin: Pair<Int, Int> = 0 to 0
    private var aaOnSurface: ((Surface?) -> Unit)? = null
    private var aaOnTouch: ((pointers: List<Triple<Int, Int, Int>>, actionIndex: Int, action: Int) -> Unit)? = null

    private fun showCurrent() {
        val display = carDisplay?.display ?: external ?: return
        if (carDisplay == null) {
            if (!ensureHost(display)) return
            if (mode == Mode.STATUS && screen == CarScreen.CLOSED && showMapHome(display)) return
            home?.hide()
            // Phone app windows cover our host activity; close them and bring it back on top.
            if (covered) {
                covered = false
                appClear?.invoke()
                hostLauncher?.invoke()
            }
        }
        presentation?.dismiss()
        presentation = try {
            when {
                mode == Mode.AA && aaVideoSize != null -> aaPresentation(display)
                else -> {
                    mode = Mode.STATUS
                    val apps = if (appLauncher != null && external != null) CarApps.load(context) else emptyList()
                    CarStatusPresentation(context, display, screen, onOpenAa, apps = apps, onOpenApp = { openApp(it) })
                }
            }.also { p ->
                // Car apps mode: Android won't take our presentations on the helper's display,
                // so the screen's content goes into our host activity there instead.
                val host = if (carDisplay == null) CarHostActivity.on(display.displayId) else null
                if (host != null) host.host(p) else p.show()
            }
        } catch (e: Exception) {
            logger.log("presentation failed: $e")
            null
        }
    }

    /** Car apps mode home: our rail and column, the map app live between them. */
    private fun showMapHome(display: Display): Boolean {
        val map = CarApps.mapApp(context) ?: return false
        val launch = appLauncher ?: return false
        val h = carHome(display)
        try {
            h.showHome()
        } catch (e: Exception) {
            logger.log("map home unavailable, showing the dashboard: $e")
            h.hide()
            return false
        }
        logger.log("map home with ${map.packageName}")
        // Behind the home screen: nothing, not the last screen we showed.
        presentation?.dismiss()
        presentation = null
        CarHostActivity.on(display.displayId)?.blank()
        covered = true
        launch(map, null)
        return true
    }

    private fun carHome(display: Display): CarHome =
        home?.takeIf { it.displayId == display.displayId } ?: run {
            home?.hide()
            CarHome(
                context, display,
                onOpenApp = { openApp(it) },
                onOpenAa = onOpenAa,
                onHome = { showStatus(screen) },
                onBack = { appBack?.invoke() },
            ).also { home = it }
        }

    private fun aaPresentation(display: Display): Dialog {
        val (w, h) = aaVideoSize!!
        val (wm, hm) = aaMargin
        return AaCarPresentation(
            context, display, w, h, wm, hm,
            onSurface = { s -> aaOnSurface?.invoke(s) },
            onTouch = { pointers, actionIndex, action -> aaOnTouch?.invoke(pointers, actionIndex, action) },
        )
    }

    /** Car touch in car-display pixels, delivered to whatever is on screen. */
    fun touch(action: Int, x: Float, y: Float) = main.post {
        val view = presentation?.window?.decorView ?: return@post
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownAt = now
        val ev = MotionEvent.obtain(touchDownAt, now, action, x, y, 0)
        view.dispatchTouchEvent(ev)
        ev.recycle()
    }

    /** Draws the current screen again, so a still picture still gives the encoder a fresh frame. */
    fun redraw() = main.post { presentation?.window?.decorView?.invalidate() }

    fun release() = main.post {
        presentation?.dismiss()
        presentation = null
        appBar?.dismiss()
        appBar = null
        home?.hide()
        home = null
        covered = false
        if (external != null) CarHostActivity.close()
        carDisplay?.release()
        carDisplay = null
        external = null
    }

    companion object {
        /** The car display's density: 213 dpi at 720 px tall, scaled, so the home screen is the same size on every car. */
        fun dpiFor(w: Int, h: Int) = (minOf(w, h) / 720f * 213).toInt().coerceIn(120, 320)
    }
}
