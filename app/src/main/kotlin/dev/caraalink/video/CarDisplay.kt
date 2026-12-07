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
    /** Car apps mode: tells the helper where the apps area is on the car screen (null: not showing). */
    @Volatile var appsArea: ((Rect?) -> Unit)? = null
    /** Car apps mode: whether touches on the apps area go to the apps (not while our drawer covers it). */
    @Volatile var appsTouch: ((Boolean) -> Unit)? = null
    /** Car apps mode: a spot over the apps area whose touches stay with our screen (a notice), null for none. */
    @Volatile var touchHole: ((Rect?) -> Unit)? = null
    /** Car apps mode: the assistant was asked from the car, so the app it opens goes to the car. */
    @Volatile var followPhone: (() -> Unit)? = null
    /** Split screen: opens a phone app in the second pane, and tells the helper where that pane is (null: closed). */
    @Volatile var splitLauncher: ((CarApp) -> Unit)? = null
    @Volatile var splitArea: ((Rect?) -> Unit)? = null
    /** Split screen: opens as soon as the second pane is up. */
    private var pendingSplit: CarApp? = null
    private var presentation: Dialog? = null
    /** Car apps mode: our car screen with the rail, the apps area and the home column. */
    private var home: CarHome? = null

    /** A touch from the car, anywhere on its screen: keeps the screen saver away. */
    fun touched() { home?.touched() }
    /** Car apps mode: opens as soon as the apps area is up. */
    private var pendingApp: CarApp? = null
    @Volatile var mode = Mode.STATUS
        private set
    /** Last status screen shown; stays put while Android Auto is on screen. */
    @Volatile var screen = CarScreen.STARTING
        private set
    /** This connection: the phone refused car apps mode's touches (Xiaomi's security switch), so the car says that instead of asking for Android Auto. */
    @Volatile var touchBlocked = false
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

    /** Opens [app] on the car screen right of the rail, in the apps area, like Android Auto. */
    fun openApp(app: CarApp) = main.post {
        val display = external ?: return@post
        if (appLauncher == null) return@post
        val host = CarHostActivity.on(display.displayId) ?: return@post logger.log("open app ${app.packageName}: car screen not up")
        logger.log("open app ${app.packageName}")
        mode = Mode.APP
        presentation?.dismiss()
        presentation = null
        val h = carHome(display)
        host.show(h.root)
        h.showApp(app.packageName)
        launchInArea(app)
    }

    /** Split screen: [app] in a second pane next to the app that's open. */
    fun openSplit(app: CarApp) = main.post {
        val h = home ?: return@post
        if (splitLauncher == null || mode != Mode.APP) return@post
        logger.log("open split ${app.packageName}")
        h.showSplit()
        if (h.splitReady) splitLauncher?.invoke(app) else pendingSplit = app
    }

    private fun onSplitArea(area: Rect?) {
        splitArea?.invoke(area)
        if (area != null) pendingSplit?.let {
            pendingSplit = null
            splitLauncher?.invoke(it)
        }
    }

    private fun launchInArea(app: CarApp) {
        if (home?.appsReady == true) appLauncher?.invoke(app, null) else pendingApp = app
    }

    private fun onAppsArea(area: Rect?) {
        appsArea?.invoke(area)
        if (area != null) pendingApp?.let {
            pendingApp = null
            appLauncher?.invoke(it, null)
        }
    }

    fun showStatus(screen: CarScreen) = main.post {
        this.screen = screen
        mode = Mode.STATUS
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
        }
        presentation?.dismiss()
        presentation = try {
            when {
                mode == Mode.AA && aaVideoSize != null -> aaPresentation(display)
                else -> {
                    mode = Mode.STATUS
                    val apps = if (appLauncher != null && external != null) CarApps.load(context) else emptyList()
                    CarStatusPresentation(context, display, screen, onOpenAa, apps = apps, onOpenApp = { openApp(it) }, touchBlocked = touchBlocked)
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
        if (appLauncher == null) return false
        val host = CarHostActivity.on(display.displayId) ?: return false
        presentation?.dismiss()
        presentation = null
        val h = carHome(display)
        host.show(h.root)
        h.showHome()
        logger.log("map home with ${map.packageName}")
        launchInArea(map)
        return true
    }

    private fun carHome(display: Display): CarHome =
        home?.takeIf { it.displayId == display.displayId } ?: run {
            home?.hide()
            CarHome(
                context, display,
                onOpenApp = { openApp(it) },
                onHome = { showStatus(screen) },
                onBack = { appBack?.invoke() },
                onAppsArea = { onAppsArea(it) },
                onAppsTouch = { appsTouch?.invoke(it) },
                onOpenSplit = { openSplit(it) },
                onSplitArea = { onSplitArea(it) },
                // Split screen opened from the map home: the map is now the main pane's app.
                onSplitStart = { mode = Mode.APP },
                onTouchHole = { touchHole?.invoke(it) },
                onAssistant = { followPhone?.invoke() },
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

    /** Several fingers at once, in car-display pixels (pinch zoom on our own screens). */
    fun touch(action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) = main.post {
        val view = presentation?.window?.decorView ?: return@post
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) touchDownAt = now
        val props = Array(ids.size) { i -> MotionEvent.PointerProperties().apply { id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(ids.size) { i -> MotionEvent.PointerCoords().apply { x = xs[i]; y = ys[i]; pressure = 1f; size = 1f } }
        val ev = MotionEvent.obtain(touchDownAt, now, action, ids.size, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        view.dispatchTouchEvent(ev)
        ev.recycle()
    }

    /** Draws the current screen again, so a still picture still gives the encoder a fresh frame. */
    fun redraw() = main.post { presentation?.window?.decorView?.invalidate() }

    fun release() = main.post {
        presentation?.dismiss()
        presentation = null
        home?.hide()
        home = null
        pendingApp = null
        pendingSplit = null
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
