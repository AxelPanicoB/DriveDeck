package dev.caraalink.video

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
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
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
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
 * Car apps mode screen, like Android Auto's: a rail always on the left (clock,
 * speed, app shortcuts, all apps / home), the phone apps right of it in an
 * area of their own (the helper's apps display, drawn into [apps]), and on the
 * home screen a column on the right (music with its cover, weather, battery).
 * Lives inside [CarHostActivity]; the app drawer opens over everything.
 */
class CarHome(
    private val context: Context,
    private val display: Display,
    private val onOpenApp: (CarApp) -> Unit,
    private val onHome: () -> Unit,
    private val onBack: () -> Unit,
    /** Where the apps area sits on the car screen now, or null once it's gone. */
    private val onAppsArea: (Rect?) -> Unit,
    /** Touches on the apps area: to the apps, or (false) to us while the drawer covers them. */
    private val onAppsTouch: (Boolean) -> Unit,
    /** Split screen: open this app in the second pane. */
    private val onOpenSplit: (CarApp) -> Unit = {},
    /** Split screen: where the second pane sits now, or null once it's closed. */
    private val onSplitArea: (Rect?) -> Unit = {},
    /** Split screen started from the map home: from now on it's like an app is open. */
    private val onSplitStart: () -> Unit = {},
    /** Where our notice sits over the apps area (its touches are ours), or null once it's gone. */
    private val onTouchHole: (Rect?) -> Unit = {},
    /** The voice assistant was opened from the car: the app it opens on the phone should come to the car. */
    private val onAssistant: () -> Unit = {},
) {
    private val main = Handler(Looper.getMainLooper())
    private val logger = DiagnosticLogger(context, "car-home")
    private val ui = context.createDisplayContext(display)
    private val locations = context.getSystemService(LocationManager::class.java)
    private var drawer: View? = null
    /** A phone app is open: the rail has Back and Home, and there's no column. */
    private var appMode = false
    private var running = false

    private lateinit var speed: TextView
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
    private lateinit var columnView: View
    private lateinit var apps: SurfaceView
    /** Split screen: the second pane, the bar between the panes, and the rail button that opens or closes it. */
    private lateinit var split: SurfaceView
    private lateinit var divider: FrameLayout
    private lateinit var splitButton: ImageView
    private var splitOn = false
    /** The first pane's share of the room the two panes have, as the driver last left it. */
    private var ratio = CarApps.splitRatio(context)
    /** The drawer picks the app for this pane; null: the main one, as usual. */
    private var pickingPane: Pane? = null
    /** The second pane sits left of the main one (the driver swapped them). */
    private var swapped = CarApps.splitSwapped(context)
    /** The app in the second pane, for the split menu. */
    private var splitPkg: String? = null
    /** Split screen opened from the map home: closing it goes back there. */
    private var splitFromHome = false

    /** The two panes: the main one (the apps display) and the second one. */
    private enum class Pane { MAIN, SPLIT }
    private var lastFix = 0L
    private var shownArt: Bitmap? = null
    private var shownShortcuts = ""
    /** How many shortcuts the rail has room for on this car's screen: no more can be picked. */
    private var railSlots = CarApps.RAIL_MAX
    private var musicPackage: String? = null

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            saverTick()
            main.postDelayed(this, TICK_MS)
        }
    }
    private val gps = LocationListener { onLocation(it) }

    val displayId: Int get() = display.displayId
    val width: Int get() = display.mode.physicalWidth.takeIf { it > 0 } ?: 1760
    val height: Int get() = display.mode.physicalHeight.takeIf { it > 0 } ?: 720
    private val railWidth: Int get() = dp(RAIL)
    private val columnWidth: Int get() = minOf(dp(COLUMN), width * 2 / 5)

    /** Whether the apps area is up, so an app opened now shows at once. */
    var appsReady = false
        private set

    /** Whether the second pane is up, so an app opened there now shows at once. */
    var splitReady = false
        private set

    /** The whole screen; built once, put into the host activity each time it shows. */
    val root: FrameLayout by lazy { build() }

    /** The home screen: rail and column, the map between them. */
    fun showHome() {
        current = null
        setMode(app = false)
    }

    /** A phone app is open: only the rail, with Back and Home; the app takes the rest. */
    fun showApp(pkg: String? = null) {
        current = pkg
        setMode(app = true)
        // Same size, another place (upright app after upright app): the touches must follow.
        reportAreas()
    }

    /** The app on screen (main pane), null on the map home. */
    private var current: String? = null
    /** When music was last seen playing, to play it again on the next connection if it was on when the car left. */
    private var musicAt = 0L
    private var resumed = false

    /** Split screen: makes room for the second pane next to the app that's open. */
    fun showSplit() {
        if (!appMode) setMode(app = true)
        if (splitOn) return
        logger.log("split screen on, ${(ratio * 100).roundToInt()} %")
        splitOn = true
        layoutPanes()
    }

    /** Closes the second pane; the main app takes the room again. */
    fun closeSplit() {
        if (!splitOn) return
        logger.log("split screen off")
        splitOn = false
        splitPkg = null
        dropMusicPicker()
        layoutPanes()
        if (splitFromHome) {
            splitFromHome = false
            onHome()
        }
    }

    /** The rail's split button with no split yet: room for a second app, and the apps to put there. */
    private fun startSplit() {
        logger.log("rail: split screen")
        if (!appMode) {
            // From the map home: the map stays as the main pane's app.
            splitFromHome = true
            current = CarApps.mapApp(context)?.packageName
            onSplitStart()
        }
        showSplit()
        showPanePicker(Pane.SPLIT)
    }

    private fun paneView(pane: Pane): View = if (pane == Pane.MAIN) apps else split

    /** The pane on the left (or right) of the screen now. */
    private fun paneAt(left: Boolean) = if (left != swapped) Pane.MAIN else Pane.SPLIT

    /** The app in [pane], for its icon in the menu. */
    private fun paneApp(pane: Pane): String? = if (pane == Pane.MAIN) current else splitPkg

    /** Left and right trade places; each app keeps its size. Nothing is closed or opened again. */
    private fun swapPanes() {
        swapped = !swapped
        ratio = 1f - ratio
        CarApps.setSplitSwapped(context, swapped)
        CarApps.setSplitRatio(context, ratio)
        logger.log("split screen: sides swapped")
        layoutPanes()
        reportAreas()
    }

    /**
     * Tells the helper where the panes sit now. A move alone (same size) doesn't call surfaceChanged,
     * and the car's touches must follow the apps to their new side.
     */
    private fun reportAreas() {
        if (appsReady) {
            val lp = apps.layoutParams as FrameLayout.LayoutParams
            onAppsArea(Rect(lp.leftMargin, lp.topMargin, lp.leftMargin + lp.width, lp.topMargin + apps.height))
        }
        if (splitReady) {
            val lp = split.layoutParams as FrameLayout.LayoutParams
            onSplitArea(Rect(lp.leftMargin, lp.topMargin, lp.leftMargin + lp.width, lp.topMargin + split.height))
        }
    }

    /**
     * Sizes and places the panes right of the rail: alone, the main one takes the room; split, the left one
     * (main, or the second one once swapped), the bar, then the right one. [ratio] is the left one's share.
     */
    private fun layoutPanes() {
        val on = splitOn && appMode
        // An app the driver wants upright: phone-shaped in the middle, the music and weather column beside it.
        val upright = appMode && !on && CarApps.isVertical(context, current)
        columnView.visibility = if (!appMode || upright) View.VISIBLE else View.GONE
        val room = width - railWidth - if (appMode && !upright) 0 else columnWidth
        val bar = dp(DIVIDER)
        val leftW = if (on) ((room - bar) * ratio).roundToInt() else room
        val rightX = railWidth + leftW + bar
        val rightW = room - leftW - bar
        val mainLeft = !(on && swapped)
        val uprightW = minOf(room, ((height - callTop) * UPRIGHT_RATIO).roundToInt())
        apps.layoutParams = (apps.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = if (upright) railWidth + (room - uprightW) / 2 else if (mainLeft) railWidth else rightX
            width = if (upright) uprightW else if (!on) room else if (mainLeft) leftW else rightW
            topMargin = callTop
        }
        divider.visibility = if (on) View.VISIBLE else View.GONE
        split.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            divider.translationX = 0f
            divider.layoutParams = (divider.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = railWidth + leftW; width = bar; topMargin = callTop }
            split.layoutParams = (split.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = if (mainLeft) rightX else railWidth
                width = if (mainLeft) rightW else leftW
                topMargin = callTop
            }
        }
        // Lit while split: tapping it then opens the split menu.
        (splitButton.background as? GradientDrawable)?.setColor(if (on) SPLIT_ON else CARD)
        // Split: the split menu (change either side's app, swap, close, home).
        bottomButton.text = if (appMode && !on) "⌂" else "▦"
        follow(appsCorners, apps)
        follow(splitCorners, split)
        musicPicker?.let { p ->
            if (split.visibility == View.VISIBLE) { follow(p, paneView(pickerPane)); p.post { musicPickerTouch() } } else dropMusicPicker()
        }
    }

    /** Puts [mask] exactly over [pane]. */
    private fun follow(mask: View, pane: View) {
        val lp = pane.layoutParams as FrameLayout.LayoutParams
        mask.layoutParams = (mask.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = lp.leftMargin; width = lp.width; topMargin = lp.topMargin }
        mask.visibility = pane.visibility
    }

    /**
     * Rounds the corners of the app panes (Maps and the rest), friendlier than hard edges: an app shows on a
     * surface that can't be clipped, so this paints the background over its four corners instead.
     */
    private inner class Corners : View(ui) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = BG }
        private val path = android.graphics.Path()
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            path.reset()
            path.fillType = android.graphics.Path.FillType.EVEN_ODD
            path.addRect(0f, 0f, w.toFloat(), h.toFloat(), android.graphics.Path.Direction.CW)
            val r = dp(CORNER).toFloat()
            path.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, android.graphics.Path.Direction.CW)
        }
        override fun onDraw(canvas: android.graphics.Canvas) = canvas.drawPath(path, paint)
    }

    private lateinit var appsCorners: View
    private lateinit var splitCorners: View

    @SuppressLint("MissingPermission")
    private fun setMode(app: Boolean) {
        closeDrawer()
        dropSaver()
        appMode = app
        if (!app) {
            splitOn = false
            splitPkg = null
            splitFromHome = false
        }
        layoutPanes()
        bottomButton.text = if (app && !splitOn) "⌂" else "▦"
        dev.caraalink.service.CarNotices.listener = noticeListener
        dev.caraalink.service.CarNotices.removed = noticeRemoved
        dev.caraalink.service.CarNotices.wake(context)
        if (!running) {
            if (!resumed) {
                resumed = true
                main.postDelayed({ resumeOnConnect() }, RESUME_DELAY_MS)
            }
            running = true
            CarApps.loadAllAsync(context) // ready before the drawer opens
            main.removeCallbacks(tick)
            main.postDelayed(tick, TICK_MS)
            runCatching {
                if (locations?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                    locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, gps, Looper.getMainLooper())
                }
            }
        }
        shownArt = null
        refresh()
    }

    /** Stops the live updates (another car screen takes over). */
    fun hide() {
        if (running) CarApps.noteLeft(context, if (appMode) current else null, SystemClock.elapsedRealtime() - musicAt < TICK_MS * 3)
        running = false
        main.removeCallbacksAndMessages(null)
        runCatching { locations?.removeUpdates(gps) }
        closeDrawer()
        dropNotice()
        dropMusicPicker()
        dropSaver()
        // Only ours: the dashboard may have taken them over already.
        if (dev.caraalink.service.CarNotices.listener === noticeListener) dev.caraalink.service.CarNotices.listener = null
        if (dev.caraalink.service.CarNotices.removed === noticeRemoved) dev.caraalink.service.CarNotices.removed = null
        voice.release()
    }

    // --- screen saver ---

    /** Last touch on the car screen, anywhere (the map and the apps included). */
    private var touchedAt = SystemClock.elapsedRealtime()
    private var speedKmh = 0f
    /** Last time a fix said the car was moving. */
    private var movingAt = SystemClock.elapsedRealtime()
    private var saver: View? = null
    private var saverClock: TextView? = null
    private var saverDate: TextView? = null
    private var saverInfo: TextView? = null
    private var saverMovedAt = 0L

    /** Every touch from the car, wherever it goes. */
    fun touched() = main.post {
        touchedAt = SystemClock.elapsedRealtime()
        // Any touch wakes the screen: waiting for a clean tap on the clock missed touches that slid a little
        // or went to the map underneath, and drivers had to tap again and again.
        if (saver != null) {
            logger.log("screen saver off (touch)")
            dropSaver()
        }
    }

    /**
     * Parked, on the map home, nothing open over it and the screen untouched a while: a dark clock instead. The
     * car's own sleep still decides when its screen goes off; this only keeps a bright map from glaring until then.
     */
    private fun saverTick() {
        if (saver != null) {
            // A route started, an app opened, or the car moves again: the map is back.
            val moving = SystemClock.elapsedRealtime() - movingAt < SAVER_FIX_MS
            if (dev.caraalink.service.NavNotice.current != null || appMode || splitOn || moving) {
                logger.log("screen saver off (${if (moving) "moving" else "route or app on screen"})")
                dropSaver()
            } else {
                updateSaver()
            }
            return
        }
        if (!AppSettings.screenSaver(context) || appMode || splitOn || drawer != null || notice != null || musicPicker != null) return
        // A route on (Maps or Waze navigating): the map is the point, touched or not.
        if (dev.caraalink.service.NavNotice.current != null) return
        val now = SystemClock.elapsedRealtime()
        val idle = AppSettings.screenSaverMinutes(context) * 60_000L
        if (now - touchedAt < idle) return
        // Only parked for sure: a fresh location fix, and slow the whole time. Without a fix (no GPS yet, a tunnel)
        // the car may well be moving, and it came on while driving.
        if (now - lastFix > SAVER_FIX_MS || now - movingAt < idle) return
        logger.log("screen saver on (untouched ${(now - touchedAt) / 60_000} min)")
        val clock = label("", 120f, TEXT, bold = true)
        val date = label("", 24f, MUTED)
        val info = oneLine(label("", 18f, MUTED))
        val column = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(clock)
            addView(date)
            addView(info, LinearLayout.LayoutParams(dp(520), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })
        }
        val page = FrameLayout(ui).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            setOnClickListener {
                logger.log("screen saver off (tap)")
                dropSaver()
            }
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        saver = page; saverClock = clock; saverDate = date; saverInfo = info
        saverMovedAt = 0L
        // Its touches are ours: a tap wakes the screen instead of landing on the map underneath.
        page.post { if (saver === page) onTouchHole(Rect(0, 0, root.width, root.height)) }
        updateSaver()
    }

    private fun updateSaver() {
        val now = System.currentTimeMillis()
        saverClock?.text = android.text.format.DateFormat.getTimeFormat(ui).format(java.util.Date(now))
        saverDate?.text = android.text.format.DateUtils.formatDateTime(ui, now,
            android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_NO_YEAR)
        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = status?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val sc = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && sc > 0) l * 100 / sc else null
        }
        val song = runCatching { NowPlaying.current(context) }.getOrNull()?.takeIf { it.playing }
        val parts = listOfNotNull(level?.let { "🔋 $it%" }, song?.let { "♪ " + listOfNotNull(it.title, it.artist).joinToString(" · ") })
        val line = parts.joinToString("   ")
        saverInfo?.let { if (it.text.toString() != line) it.text = line }
        // A small drift every minute, so nothing sits on the same pixels for hours.
        val moved = SystemClock.elapsedRealtime()
        if (moved - saverMovedAt > SAVER_MOVE_MS) {
            saverMovedAt = moved
            (saverClock?.parent as? View)?.apply {
                translationX = ((-SAVER_DRIFT_DP..SAVER_DRIFT_DP).random()).let { dp(it).toFloat() }
                translationY = ((-SAVER_DRIFT_DP..SAVER_DRIFT_DP).random()).let { dp(it).toFloat() }
            }
        }
    }

    private fun dropSaver() {
        val page = saver ?: return
        saver = null; saverClock = null; saverDate = null; saverInfo = null
        touchedAt = SystemClock.elapsedRealtime()
        (page.parent as? ViewGroup)?.removeView(page)
        if (notice == null) onTouchHole(null)
        musicPickerTouch()
    }

    // --- notices from the phone ---

    private var notice: View? = null
    private val dropNoticeLater = Runnable { dropNotice() }
    private val noticeListener: (dev.caraalink.service.CarNotices.Notice) -> Unit = { n -> main.post { onNotice(n) } }
    private val noticeRemoved: (String) -> Unit = { key -> main.post { if (key == shownKey) dropNotice() } }

    private val voice = CarVoice(context, ui, logger, object : CarVoice.Host {
        override fun showCard(title: String, text: String, ms: Long, actions: List<Pair<String, () -> Unit>>) =
            this@CarHome.showCard(title, text, R.drawable.ic_mic, ms, actions)
        override fun dropCard() = dropNotice()
        override fun hearing(text: String) { cardText?.text = text }
        override fun openApp(app: CarApp) = openCounted(app)
        override fun refresh() = this@CarHome.refresh()
        override fun askPermissions(needed: Array<String>) {
            // The question shows on the car screen itself: answer there, then say it again.
            CarHostActivity.on(display.displayId)?.requestPermissions(needed, 7)
        }
        override fun phoneLaunch() = onAssistant()
    })

    /** Reads [n] aloud, keeping its card up a while longer. */
    private fun readAloud(n: dev.caraalink.service.CarNotices.Notice) {
        main.removeCallbacks(dropNoticeLater)
        main.postDelayed(dropNoticeLater, NOTICE_MS)
        voice.readAloud(n)
    }

    private fun onNotice(n: dev.caraalink.service.CarNotices.Notice) {
        if (!running) return
        if (n.isCall) return showCall(n)
        when (AppSettings.carNotices(context)) {
            false -> return
            null -> showNotice(n, ask = true)
            true -> showNotice(n, ask = false)
        }
    }

    private var shownKey: String? = null

    /** A call from an app (WhatsApp...): who, and its own buttons (answer, decline, hang up). Stays while it rings. */
    private fun showCall(n: dev.caraalink.service.CarNotices.Notice) {
        logger.log("call notice from ${n.packageName}")
        val answer = Regex("(?i)contest|respond|acept|answer|accept")
        val actions = n.call.map { a ->
            a.title.toString() to {
                val ok = dev.caraalink.service.CarNotices.press(context, a)
                logger.log("call notice: ${if (ok) "pressed" else "failed"}")
                dropNotice()
            }
        }.sortedBy { if (answer.containsMatchIn(it.first)) 1 else 0 }
        showCard(listOf(n.app, n.title).filter { it.isNotEmpty() }.distinct().joinToString(" · "), n.text, R.drawable.ic_mic, CALL_CARD_MS, actions)
        shownKey = n.key
    }

    /** A card at the top of the apps area; [ask]: first the question whether the driver wants these at all. */
    private fun showNotice(n: dev.caraalink.service.CarNotices.Notice, ask: Boolean) {
        dropNotice()
        logger.log(if (ask) "notice: asking whether to show notices" else "notice from ${n.packageName}")
        val card = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            background = round(0xF2202938.toInt(), 18)
            setPadding(dp(18), dp(14), dp(14), dp(14))
            isClickable = true
            elevation = dp(8).toFloat()
        }
        val head = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val icon = runCatching { context.packageManager.getApplicationIcon(n.packageName) }.getOrNull()
        head.addView(ImageView(ui).apply { setImageDrawable(icon) }, square(36))
        val words = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        if (ask) {
            words.addView(oneLine(label(ui.getString(R.string.car_notices_ask), 17f, TEXT, bold = true).apply { gravity = Gravity.START }))
            words.addView(oneLine(label(ui.getString(R.string.car_notices_ask_hint), 14f, MUTED).apply { gravity = Gravity.START }))
        } else {
            words.addView(oneLine(label(listOf(n.app, n.title).filter { it.isNotEmpty() }.distinct().joinToString(" · "), 16f, TEXT, bold = true)
                .apply { gravity = Gravity.START }))
            words.addView(label(n.text, 15f, MUTED).apply {
                gravity = Gravity.START
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }
        head.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(roundButton("✕", CARD, TEXT, 18f) { dropNotice() }, square(44))
        card.addView(head)
        val actions = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        fun action(text: String, strong: Boolean = false, onClick: () -> Unit) = actions.addView(
            label(text, 16f, if (strong) Color.BLACK else TEXT, bold = true).apply {
                background = round(if (strong) ACCENT else CARD, 22)
                setPadding(dp(20), 0, dp(20), 0)
                isClickable = true
                setOnClickListener { onClick() }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(10) },
        )
        if (ask) {
            action(ui.getString(R.string.car_notices_no)) {
                AppSettings.setCarNotices(context, false)
                logger.log("notices: driver said no")
                dropNotice()
            }
            action(ui.getString(R.string.car_notices_yes), strong = true) {
                AppSettings.setCarNotices(context, true)
                logger.log("notices: driver said yes")
                showNotice(n, ask = false)
            }
        } else {
            CarApps.forPackage(context, n.packageName)?.let { app ->
                action(ui.getString(R.string.car_notice_open)) {
                    dropNotice()
                    openCounted(app)
                }
            }
            if (n.reply != null) action("🎤 " + ui.getString(R.string.car_notice_reply)) { voice.replyByVoice(n) }
            action("🔊 " + ui.getString(R.string.car_notice_read), strong = true) { readAloud(n) }
        }
        card.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        if (!ask) voice.lastNotice = n
        placeCard(card, if (ask) NOTICE_MS * 2 else NOTICE_MS)
    }

    private fun dropNotice() {
        shownKey = null
        main.removeCallbacks(dropNoticeLater)
        notice?.let { (it.parent as? ViewGroup)?.removeView(it) }
        if (notice != null) onTouchHole(null)
        notice = null
        musicPickerTouch()
    }

    // --- night ---

    private lateinit var nightShade: View

    /** Darker at night: after sunset by the weather service when it knows, else 19:00 to 7:00. */
    private fun refreshNight() {
        val night = AppSettings.nightDim(context) && (DashWeather.latest?.let { !it.isDay } ?: run {
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            hour >= 19 || hour < 7
        })
        val want = if (night) View.VISIBLE else View.GONE
        if (nightShade.visibility != want) {
            nightShade.visibility = want
            logger.log(if (night) "night: screen dimmed" else "night: screen back to full")
        }
    }

    private var cardText: TextView? = null

    /** A short card where notices go: what the voice heard and did. [actions]: buttons under the text, the last one stands out. */
    private fun showCard(title: String, text: String, icon: Int, ms: Long = NOTICE_MS, actions: List<Pair<String, () -> Unit>> = emptyList()) {
        dropNotice()
        val card = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(0xF2202938.toInt(), 18)
            setPadding(dp(18), dp(14), dp(14), dp(14))
            isClickable = true
            elevation = dp(8).toFloat()
        }
        card.addView(ImageView(ui).apply {
            setImageResource(icon)
            setColorFilter(ACCENT)
        }, square(32))
        val words = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        words.addView(oneLine(label(title, 17f, TEXT, bold = true).apply { gravity = Gravity.START }))
        cardText = label(text, 14f, MUTED).apply { gravity = Gravity.START; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        words.addView(cardText)
        card.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(roundButton("✕", CARD, TEXT, 18f) {
            voice.cancel()
            dropNotice()
        }, square(44))
        if (actions.isEmpty()) return placeCard(card, ms)
        val box = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            background = card.background
            elevation = card.elevation
            isClickable = true
            setPadding(0, 0, dp(14), dp(14))
        }
        card.background = null
        card.elevation = 0f
        box.addView(card)
        val row = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        actions.forEachIndexed { i, (text, onClick) ->
            val strong = i == actions.lastIndex
            row.addView(label(text, 16f, if (strong) Color.BLACK else TEXT, bold = true).apply {
                background = round(if (strong) ACCENT else CARD, 22)
                setPadding(dp(20), 0, dp(20), 0)
                isClickable = true
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(10) })
        }
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        placeCard(box, ms)
    }

    /**
     * Over the apps area, at its top and centred: the map stays in sight below it. Its touches are ours.
     * Split: centred over both halves, not over whichever side the main app happens to be on.
     */
    private fun placeCard(card: View, ms: Long) {
        val pane = apps.layoutParams as FrameLayout.LayoutParams
        val (areaLeft, areaWidth) = if (splitOn && appMode) railWidth to (width - railWidth) else pane.leftMargin to pane.width
        val w = minOf(dp(NOTICE_WIDTH), areaWidth - dp(24))
        val left = areaLeft + (areaWidth - w) / 2
        root.addView(card, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = left; topMargin = callTop + dp(12) })
        nightShade.bringToFront()
        notice = card
        card.post {
            if (notice === card) onTouchHole(Rect(card.left, card.top, card.right, card.bottom))
        }
        main.postDelayed(dropNoticeLater, ms)
    }

    private fun build(): FrameLayout {
        val root = FrameLayout(ui).apply { setBackgroundColor(BG) }
        apps = SurfaceView(ui)
        apps.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                CarSurfaceProvider.appsSurface = holder.surface
                appsReady = true
                val left = (apps.layoutParams as FrameLayout.LayoutParams).leftMargin
                val top = (apps.layoutParams as FrameLayout.LayoutParams).topMargin
                onAppsArea(Rect(left, top, left + w, top + h))
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                appsReady = false
                CarSurfaceProvider.appsSurface = null
                onAppsArea(null)
            }
        })
        root.addView(apps, FrameLayout.LayoutParams(width - railWidth - columnWidth, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            leftMargin = railWidth
        })
        split = SurfaceView(ui).apply { visibility = View.GONE }
        split.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                CarSurfaceProvider.splitSurface = holder.surface
                splitReady = true
                val left = (split.layoutParams as FrameLayout.LayoutParams).leftMargin
                val top = (split.layoutParams as FrameLayout.LayoutParams).topMargin
                onSplitArea(Rect(left, top, left + w, top + h))
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                splitReady = false
                CarSurfaceProvider.splitSurface = null
                onSplitArea(null)
            }
        })
        root.addView(split, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        appsCorners = Corners()
        root.addView(appsCorners, FrameLayout.LayoutParams(width - railWidth - columnWidth, ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = railWidth })
        splitCorners = Corners().apply { visibility = View.GONE }
        root.addView(splitCorners, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        divider = divider()
        root.addView(divider, FrameLayout.LayoutParams(dp(DIVIDER), ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(rail(), FrameLayout.LayoutParams(railWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
        columnView = column()
        root.addView(columnView, FrameLayout.LayoutParams(columnWidth, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
        // Last, over everything: the night shade lets touches through to what's under it.
        nightShade = View(ui).apply { setBackgroundColor(0x66000000); visibility = View.GONE }
        root.addView(nightShade, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return root
    }

    /** Left rail: clock and speed, Android Auto, the apps in use, and all apps at the bottom. */
    private fun rail(): View {
        val rail = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(14), 0, dp(14))
            setBackgroundColor(BG)
        }
        // As big as the rail allows: "12:45" shrinks to fit, "9:05" stays large.
        rail.addView(TextClock(ui).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            setTextColor(TEXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(4), 0, dp(4), 0)
            setAutoSizeTextTypeUniformWithConfiguration(16, 30, 1, TypedValue.COMPLEX_UNIT_SP)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)))
        speed = label("--", 15f, MUTED).apply { gravity = Gravity.CENTER }
        rail.addView(speed)
        shortcuts = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        rail.addView(shortcuts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f).apply { topMargin = dp(6) })
        // Only as many shortcuts as fit the rail's room (short car screens).
        shortcuts.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) v.post { fitShortcuts() }
        }
        rail.addView(iconButton(R.drawable.ic_mic) { voice.listen() }.apply {
            setOnLongClickListener { voice.openAssistant(); true }
        }, square(56).apply { bottomMargin = dp(10) })
        // On the home too: the map goes to one side, the app picked to the other.
        splitButton = iconButton(R.drawable.ic_split) {
            if (splitOn) openSplitMenu() else startSplit()
        }
        rail.addView(splitButton, square(56).apply { bottomMargin = dp(10) })
        bottomButton = roundButton("▦", CARD, TEXT, 24f) {
            if (appMode && !splitOn) {
                logger.log("rail: home")
                onHome()
            } else if (appMode && splitOn) {
                // Split: its menu (change the left or right app, swap, close, home), not the bare app list.
                openSplitMenu()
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
        weather = label("--°", 34f, TEXT, bold = true).apply { gravity = Gravity.START }
        weatherText = oneLine(label("", 16f, MUTED).apply { gravity = Gravity.START })
        left.addView(weather)
        left.addView(weatherText)
        status.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Date over the battery: the clock is on the rail, the day wasn't anywhere.
        val right = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        right.addView(TextClock(ui).apply {
            format12Hour = DATE_FORMAT
            format24Hour = DATE_FORMAT
            textSize = 24f
            setTextColor(TEXT)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
            maxLines = 1
        })
        battery = label("--", 18f, MUTED).apply { gravity = Gravity.END }
        right.addView(battery)
        status.addView(right, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(10) })
        column.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.6f).apply { topMargin = dp(10) })
        return column
    }

    /** The bar between the panes: drag it to give one side more room; the panes follow when it's let go. */
    @SuppressLint("ClickableViewAccessibility")
    private fun divider(): FrameLayout {
        val bar = FrameLayout(ui).apply {
            setBackgroundColor(BG)
            visibility = View.GONE
        }
        // A grip you can see: tap it for the split menu, drag it to resize.
        bar.addView(label("⋮", 24f, TEXT, bold = true).apply { background = round(CARD, 14) },
            FrameLayout.LayoutParams(dp(28), dp(96), Gravity.CENTER))
        var startX = 0f
        bar.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startX = e.rawX
                    v.alpha = 0.6f
                }
                android.view.MotionEvent.ACTION_MOVE -> v.translationX = e.rawX - startX
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 1f
                    if (e.actionMasked == android.view.MotionEvent.ACTION_UP && kotlin.math.abs(v.translationX) < dp(TAP_SLOP)) {
                        v.translationX = 0f
                        openSplitMenu()
                        return@setOnTouchListener true
                    }
                    val room = width - railWidth - dp(DIVIDER)
                    val first = (v.layoutParams as FrameLayout.LayoutParams).leftMargin - railWidth + v.translationX
                    v.translationX = 0f
                    val next = (first / room).coerceIn(MIN_RATIO, 1f - MIN_RATIO)
                    if (kotlin.math.abs(next - ratio) > 0.01f) {
                        ratio = next
                        CarApps.setSplitRatio(context, ratio)
                        logger.log("split screen resized to ${(ratio * 100).roundToInt()} %")
                        layoutPanes()
                    }
                }
            }
            true
        }
        return bar
    }

    // --- app drawer ---

    private fun openDrawer(pane: Pane? = null) {
        if (drawer != null) return
        val all = CarApps.allNow(context) ?: run {
            logger.log("app drawer: loading the apps first")
            CarApps.loadAllAsync(context) { if (running && drawer == null) openDrawer(pane) }
            return
        }
        pickingPane = pane
        val forSplit = pane != null
        logger.log(if (forSplit) "app drawer opened for the split screen ($pane)" else "app drawer opened")
        // A full-screen shade with the list in a card inside it. The card starts right of the rail and
        // keeps off the edges: the tap that opened it (the rail's bottom button, or Home) used to land
        // on whatever app sat there and open it. Taps on apps are also ignored for a moment after opening.
        val shade = FrameLayout(ui).apply {
            // Fully opaque: the map and the rail showed through the old 95 % shade on the car.
            setBackgroundColor(0xFF0B0F16.toInt())
            isClickable = true
        }
        val page = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            background = round(MENU_BG, 24)
            setPadding(dp(22), dp(14), dp(22), dp(8))
        }
        shade.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT).apply {
            // Centred: the same space left and right (the opaque shade hides the rail anyway).
            val side = railWidth / 2 + dp(24)
            setMargins(side, dp(20), side, dp(20))
        })
        drawerOpenedAt = SystemClock.uptimeMillis()
        val head = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(label(ui.getString(if (forSplit) R.string.car_split_pick else R.string.car_all_apps), 22f, TEXT, bold = true).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(roundButton("✕", CARD, TEXT, 22f) { closeDrawer() }, square(56))
        page.addView(head)
        if (forSplit) splitTip()?.let { page.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(0, dp(6), 0, dp(10)) }) }
        hint = label(ui.getString(R.string.car_rail_hint), 14f, MUTED).apply { gravity = Gravity.START }
        page.addView(hint)
        val grid = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ui).apply { addView(grid) }
        val most = CarApps.mostUsed(context, all, PER_ROW)
        query.setLength(0)
        fun show() {
            grid.removeAllViews()
            val q = plain(query.toString())
            if (q.isEmpty()) {
                if (most.isNotEmpty()) {
                    grid.addView(section(ui.getString(R.string.car_most_used)))
                    addRows(grid, most)
                    grid.addView(section(ui.getString(R.string.car_all_apps)))
                }
                addRows(grid, all)
            } else {
                val found = all.filter { plain(it.label).startsWith(q) } +
                    all.filter { !plain(it.label).startsWith(q) && q in plain(it.label) }
                if (found.isEmpty()) grid.addView(label(ui.getString(R.string.car_search_none), 16f, MUTED).apply { setPadding(0, dp(24), 0, 0) })
                addRows(grid, found)
            }
            scroll.scrollTo(0, 0)
        }
        val searchText = label("", 18f, TEXT).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        fun showQuery() {
            searchText.text = if (query.isEmpty()) ui.getString(R.string.car_search_hint) else query.toString()
            searchText.setTextColor(if (query.isEmpty()) MUTED else TEXT)
        }
        showQuery()
        val keys = keyboard { key ->
            when (key) {
                KEY_DEL -> if (query.isNotEmpty()) query.setLength(query.length - 1)
                else -> query.append(key)
            }
            showQuery()
            show()
        }.apply { visibility = View.GONE }
        val bar = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(CARD, 14)
            setPadding(dp(16), 0, dp(16), 0)
            isClickable = true
            setOnClickListener { keys.visibility = if (keys.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        }
        bar.addView(ImageView(ui).apply { setImageResource(android.R.drawable.ic_menu_search); setColorFilter(MUTED) }, square(28))
        bar.addView(searchText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = dp(10) })
        page.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(8) })
        page.addView(keys)
        show()
        page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        page.isClickable = true
        onAppsTouch(false)
        root.addView(shade, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        nightShade.bringToFront()
        drawer = shade
    }

    private val query = StringBuilder()

    /** When the app list opened: a tap on an app this soon is the opening tap landing late, not a pick. */
    private var drawerOpenedAt = 0L

    private fun addRows(grid: LinearLayout, apps: List<CarApp>) {
        apps.chunked(PER_ROW).forEach { chunk ->
            val row = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL }
            chunk.forEach { app -> row.addView(drawerTile(app), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
            repeat(PER_ROW - chunk.size) { row.addView(View(ui), LinearLayout.LayoutParams(0, 1, 1f)) }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        }
    }

    private fun section(text: String) = label(text, 15f, MUTED, bold = true).apply {
        gravity = Gravity.START
        setPadding(0, dp(16), 0, 0)
    }

    /** Lowercase without accents, so "camara" finds "Cámara". */
    private fun plain(text: String) = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").trim()

    /** A letters-only keyboard of our own: the car screen has no phone keyboard to type with. */
    private fun keyboard(onKey: (String) -> Unit) = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(6), 0, 0)
        listOf("QWERTYUIOP", "ASDFGHJKLÑ", "ZXCVBNM").forEachIndexed { i, letters ->
            val row = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL }
            letters.forEach { c -> row.addView(key(c.toString()) { onKey(c.lowercase()) }, keyParams(1f)) }
            if (i == 2) {
                row.addView(key("␣") { onKey(" ") }, keyParams(1.5f))
                row.addView(key("⌫") { onKey(KEY_DEL) }, keyParams(1.5f))
            }
            addView(row)
        }
    }

    private fun key(text: String, onClick: () -> Unit) = label(text, 18f, TEXT, bold = true).apply {
        background = round(CARD, 10)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun keyParams(weight: Float) = LinearLayout.LayoutParams(0, dp(44), weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }

    private fun closeDrawer() {
        drawer?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            onAppsTouch(true)
        }
        drawer = null
    }

    private var hint: TextView? = null

    /**
     * The first time the split button opens the app list, a card saying what it's for: the list alone left
     * drivers wondering what to do. Gone for good once they tap Entendido or pick an app.
     */
    private fun splitTip(): View? {
        val prefs = context.getSharedPreferences("car_tips", Context.MODE_PRIVATE)
        if (prefs.getBoolean(SPLIT_TIP_SEEN, false)) return null
        val card = LinearLayout(ui).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(ACCENT and 0x00FFFFFF or 0x33000000, 16)
            setPadding(dp(16), dp(12), dp(12), dp(12))
        }
        card.addView(label(ui.getString(R.string.car_split_tip), 16f, TEXT).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(label(ui.getString(R.string.car_split_tip_ok), 16f, BG, bold = true).apply {
            background = round(ACCENT, 22)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            isClickable = true
            setOnClickListener {
                prefs.edit().putBoolean(SPLIT_TIP_SEEN, true).apply()
                (card.parent as? ViewGroup)?.removeView(card)
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
        logger.log("split screen: showing the how-to card")
        return card
    }

    /** Picking an app for the split shows the driver got it: no card next time. */
    private fun splitTipSeen() =
        context.getSharedPreferences("car_tips", Context.MODE_PRIVATE).edit().putBoolean(SPLIT_TIP_SEEN, true).apply()

    private fun drawerTile(app: CarApp): LinearLayout = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(4), dp(8), dp(4), dp(8))
        isClickable = true
        // Apps on the rail stand out; a long press puts an app on the rail or takes it off.
        fun mark() { background = round(if (app.packageName in CarApps.railPackages(context)) CARD else Color.TRANSPARENT, 18) }
        mark()
        // A long press: its options (on the rail or off it, upright or across the screen).
        setOnLongClickListener {
            closeDrawer()
            main.post { appOptions(app) }
            true
        }
        addView(ImageView(ui).apply { setImageDrawable(app.icon) }, square(64))
        addView(oneLine(label(app.label, 13f, TEXT)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        setOnClickListener {
            if (SystemClock.uptimeMillis() - drawerOpenedAt < DRAWER_GUARD_MS) {
                logger.log("drawer: tap right after opening ignored")
                return@setOnClickListener
            }
            val pane = pickingPane
            logger.log("drawer${if (pane != null) " ($pane)" else ""}: ${app.packageName}")
            closeDrawer()
            if (pane != null) {
                pickFor(pane, app)
            } else if (splitOn && appMode) {
                main.post { chooseSide(app) }
            } else {
                CarApps.noteOpened(context, app.packageName)
                openMain(app)
            }
        }
    }

    /** What a long press on an app in the list offers: the rail, and upright or across the screen. */
    private fun appOptions(app: CarApp) {
        logger.log("app options: ${app.packageName}")
        val onRail = app.packageName in CarApps.railPackages(context)
        val upright = CarApps.isVertical(context, app.packageName)
        splitCard(app.label) { option ->
            option(null, "★", ui.getString(if (onRail) R.string.car_rail_remove else R.string.car_rail_add)) {
                if (CarApps.toggleRail(context, app.packageName, railSlots)) {
                    logger.log("rail edited: ${app.packageName}")
                    shownShortcuts = ""
                    refreshShortcuts()
                } else {
                    showCard(ui.getString(R.string.car_rail_full, minOf(railSlots, CarApps.RAIL_MAX)), "", R.drawable.ic_help)
                }
            }
            option(null, if (upright) "▭" else "▯", ui.getString(if (upright) R.string.car_vertical_off else R.string.car_vertical_on)) {
                val now = CarApps.toggleVertical(context, app.packageName)
                logger.log("${app.packageName}: ${if (now) "upright" else "across the screen"}")
                if (current == app.packageName) {
                    layoutPanes()
                    reportAreas()
                }
            }
        }
    }

    // --- live data ---

    private fun onLocation(fix: Location) {
        lastFix = SystemClock.elapsedRealtime()
        dev.caraalink.service.ParkedCar.fix = fix
        speedKmh = if (fix.hasSpeed()) fix.speed * 3.6f else 0f
        if (speedKmh > SAVER_MAX_KMH) movingAt = lastFix
        speed.text = if (fix.hasSpeed()) "${(fix.speed * 3.6f).roundToInt()} km/h" else "-- km/h"
    }

    /**
     * Like Android Auto: back in the car, what was on comes back. The app that was open when the car left
     * (within [RESUME_APP_MS]: a stop for gas, not yesterday's trip), and the music if it was playing.
     */
    private fun resumeOnConnect() {
        if (!running) return
        val app = CarApps.left(context, RESUME_APP_MS)
        if (app != null && !appMode && current == null && app.packageName != CarApps.mapApp(context)?.packageName) {
            logger.log("connected again: opening ${app.packageName}, open when the car left")
            openMain(app)
        }
        if (CarApps.musicWhenLeft(context, RESUME_APP_MS)) resumeMusic(0)
    }

    /**
     * Plugging in pauses the music a moment later (the phone's connect sound, then the car switching its audio),
     * and a single early Play gets lost in that: try again a few times until it plays, with Play (not a toggle).
     */
    private fun resumeMusic(attempt: Int) {
        if (!running) return
        val now = runCatching { NowPlaying.current(context) }.getOrNull()
        if (now?.playing == true) {
            if (attempt > 0) logger.log("connected again: music playing (try $attempt)")
            return
        }
        if (attempt >= MUSIC_RETRIES_MS.size) return logger.log("connected again: music didn't start")
        val how = runCatching { NowPlaying.play(context) }.getOrElse { it.javaClass.simpleName }
        logger.log("connected again: music was playing when the car left, play -> $how (try ${attempt + 1})")
        val next = Runnable { resumeTry = null; resumeMusic(attempt + 1) }
        resumeTry = next
        main.postDelayed(next, MUSIC_RETRIES_MS[attempt])
    }

    /** The next Play try after connecting; dropped when the driver presses a music button. */
    private var resumeTry: Runnable? = null

    /**
     * The phone works hard on the car (screens, maps, charging, often in the sun): say so on the car screen
     * when it gets too hot or the battery runs low, before Android slows it down or it switches off.
     */
    private var hotWarnedAt = 0L
    private var lowWarnedAt = 101

    private fun checkPhone() {
        val s = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val temp = s.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f
        val l = s.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = s.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val level = if (l >= 0 && scale > 0) l * 100 / scale else null
        val charging = s.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (charging) lowWarnedAt = 101
        if (notice != null) return // don't cover a message: next time
        val now = SystemClock.elapsedRealtime()
        if (temp >= HOT_C && (hotWarnedAt == 0L || now - hotWarnedAt > HOT_REPEAT_MS)) {
            hotWarnedAt = now
            logger.log("phone hot: $temp C")
            showCard(ui.getString(R.string.car_phone_hot, temp.roundToInt()), ui.getString(R.string.car_phone_hot_hint), R.drawable.ic_battery, WARN_MS)
            return
        }
        if (level != null && !charging && level <= LOW_LEVEL && level <= lowWarnedAt - 5) {
            lowWarnedAt = level
            logger.log("phone battery low: $level %")
            showCard(ui.getString(R.string.car_phone_low, level), ui.getString(R.string.car_phone_low_hint), R.drawable.ic_battery, WARN_MS)
        }
    }

    private fun openCounted(app: CarApp) {
        CarApps.noteOpened(context, app.packageName)
        openMain(app)
    }

    // --- ride apps with music beside them ---

    /** Opens [app] in the main pane; a ride app (DiDi, Uber…) gets the music apps offered beside it. */
    private fun openMain(app: CarApp) {
        onOpenApp(app)
        protectedNotice(app)
        if (CarApps.isRideApp(app)) main.postDelayed({ offerMusic() }, OFFER_MUSIC_DELAY_MS)
    }

    /**
     * Netflix and the like protect their videos: Android shows them black on anything recorded, and the car
     * screen is. Say so, so it isn't taken for a fault; nothing tries to get around it.
     */
    private fun protectedNotice(app: CarApp) {
        if (app.packageName !in PROTECTED_VIDEO_APPS) return
        logger.log("protected video app opened: ${app.packageName}")
        showCard(ui.getString(R.string.car_protected_title, app.label), ui.getString(R.string.car_protected_text), R.drawable.ic_help, WARN_MS)
    }

    /** The music apps offered in the second pane, over its empty surface until one is picked. */
    private var musicPicker: View? = null

    private fun offerMusic() {
        if (!running || !appMode || splitOn || drawer != null) return
        val playing = musicPackage ?: runCatching { NowPlaying.current(context) }.getOrNull()?.packageName
        val choices = CarApps.musicApps(context, playing)
        if (choices.isEmpty()) return
        logger.log("ride app: offering music beside it: ${choices.joinToString { it.packageName }}")
        showSplit()
        showPanePicker(Pane.SPLIT, ui.getString(R.string.car_split_music), choices.take(PICK_APPS))
    }

    /** Which pane the picker sits on. */
    private var pickerPane = Pane.SPLIT

    /**
     * Over [pane], the apps to put there: [choices], or the most used ones (not the one already on the other
     * side), and "Todas" for the full list. ✕ with the second pane still empty closes the split again.
     */
    private fun showPanePicker(pane: Pane, title: String = ui.getString(R.string.car_split_pick), choices: List<CarApp>? = null) {
        dropMusicPicker()
        val other = paneApp(if (pane == Pane.MAIN) Pane.SPLIT else Pane.MAIN)
        val list = choices ?: run {
            val all = (CarApps.allNow(context) ?: run {
                logger.log("split screen: loading the apps for the picker first")
                CarApps.loadAllAsync(context) { if (running && splitOn) showPanePicker(pane, title) }
                return
            }).filter { it.packageName != other }
            (CarApps.mostUsed(context, all, PICK_APPS) + CarApps.railPackages(context).mapNotNull { p -> all.firstOrNull { it.packageName == p } } + all)
                .distinctBy { it.packageName }.take(PICK_APPS)
        }
        logger.log("split screen: picker on $pane: ${list.joinToString { it.packageName }}")
        val page = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(BG)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
        }
        val head = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(title, 18f, TEXT, bold = true).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(roundButton("✕", CARD, TEXT, 20f) {
            logger.log("split screen: picker on $pane closed")
            dropMusicPicker()
            if (splitPkg == null) closeSplit()
        }, square(48))
        page.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (choices == null) {
            page.addView(label(ui.getString(R.string.car_split_hint), 13f, MUTED).apply { gravity = Gravity.START },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        val grid = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        // The apps, then "Todas": the whole list for this pane.
        val tiles: List<CarApp?> = list + null
        tiles.chunked(MUSIC_PER_ROW).forEach { row ->
            val line = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            row.forEach { app ->
                val tile = LinearLayout(ui).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = round(CARD, 16)
                    setPadding(dp(10), dp(12), dp(10), dp(10))
                    isClickable = true
                    setOnClickListener {
                        if (app == null) openDrawer(pane) else pickFor(pane, app)
                    }
                }
                if (app == null) {
                    tile.addView(label("▦", 30f, TEXT, bold = true), square(56))
                    tile.addView(oneLine(label(ui.getString(R.string.car_split_all), 13f, TEXT)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
                } else {
                    tile.addView(ImageView(ui).apply { setImageDrawable(app.icon) }, square(56))
                    tile.addView(oneLine(label(app.label, 13f, TEXT)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
                }
                line.addView(tile, LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
            }
            grid.addView(line)
        }
        page.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        root.addView(page, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        musicPicker = page
        pickerPane = pane
        follow(page, paneView(pane))
        nightShade.bringToFront()
        page.post { musicPickerTouch() }
    }

    /** [app] goes into [pane]; the other pane's app stays as it is. */
    private fun pickFor(pane: Pane, app: CarApp) {
        logger.log("split screen: ${app.packageName} on $pane")
        dropMusicPicker()
        splitTipSeen()
        CarApps.noteOpened(context, app.packageName)
        if (pane == Pane.SPLIT) {
            splitPkg = app.packageName
            onOpenSplit(app)
            protectedNotice(app)
        } else {
            openMain(app)
        }
    }

    /** The middle bar's (or the lit rail button's) menu: change either side's app, swap sides, close, or home. */
    private fun openSplitMenu() {
        if (drawer != null || !splitOn) return
        logger.log("split screen menu")
        val left = paneAt(left = true)
        val right = paneAt(left = false)
        splitCard(ui.getString(R.string.car_split_menu)) { option ->
            option(paneApp(left), "◧", ui.getString(R.string.car_split_change_left)) { showPanePicker(left) }
            option(paneApp(right), "◨", ui.getString(R.string.car_split_change_right)) { showPanePicker(right) }
            option(null, "⇄", ui.getString(R.string.car_split_swap)) { swapPanes() }
            option(null, "✕", ui.getString(R.string.car_split_close)) { closeSplit() }
            option(null, "⌂", ui.getString(R.string.car_split_home)) { onHome() }
        }
    }

    /** An app picked from the full list while split: it takes the place of the app on the side the driver says. */
    private fun chooseSide(app: CarApp) {
        logger.log("split screen: where does ${app.packageName} go")
        val left = paneAt(left = true)
        val right = paneAt(left = false)
        splitCard(ui.getString(R.string.car_split_where, app.label)) { option ->
            option(paneApp(left), "◧", ui.getString(R.string.car_split_put_left)) { pickFor(left, app) }
            option(paneApp(right), "◨", ui.getString(R.string.car_split_put_right)) { pickFor(right, app) }
        }
    }

    /** A card of options over the split screen; each option shows its app's icon, or [symbol] without one. */
    private fun splitCard(title: String, fill: ((pkg: String?, symbol: String, text: String, onClick: () -> Unit) -> Unit) -> Unit) {
        val page = FrameLayout(ui).apply {
            setBackgroundColor(0xB3000000.toInt())
            isClickable = true
            setOnClickListener { closeDrawer() }
        }
        val card = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            background = round(MENU_BG, 24)
            setPadding(dp(18), dp(16), dp(18), dp(18))
            isClickable = true
        }
        val head = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(oneLine(label(title, 20f, TEXT, bold = true).apply { gravity = Gravity.START }),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(roundButton("✕", CARD, TEXT, 20f) { closeDrawer() }, square(48))
        card.addView(head)
        fill { pkg, symbol, text, onClick ->
            val row = LinearLayout(ui).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = round(CARD, 16)
                setPadding(dp(14), 0, dp(14), 0)
                isClickable = true
                setOnClickListener { closeDrawer(); onClick() }
            }
            val icon = pkg?.let { CarApps.forPackage(context, it)?.icon }
            row.addView(if (icon != null) ImageView(ui).apply { setImageDrawable(icon) } else label(symbol, 22f, TEXT, bold = true), square(36))
            row.addView(oneLine(label(text, 17f, TEXT, bold = true).apply { gravity = Gravity.START }),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(14) })
            card.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(60)).apply { topMargin = dp(10) })
        }
        page.addView(card, FrameLayout.LayoutParams(minOf(dp(MENU_WIDTH), width - railWidth - dp(32)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            leftMargin = railWidth / 2
        })
        onAppsTouch(false)
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        nightShade.bringToFront()
        drawer = page
    }

    /** Its touches are ours, not the empty pane's underneath (one hole at a time: a message card wins). */
    private fun musicPickerTouch() {
        val p = musicPicker ?: return
        if (notice == null && p.width > 0) onTouchHole(Rect(p.left, p.top, p.right, p.bottom))
    }

    private fun dropMusicPicker() {
        val p = musicPicker ?: return
        musicPicker = null
        (p.parent as? ViewGroup)?.removeView(p)
        if (notice == null) onTouchHole(null)
    }

    private fun openMusicApp() {
        if (!NowPlaying.hasAccess(context)) {
            // Without notification access we can't see the song: open that setting on the phone.
            logger.log("music card: no notification access, opening the setting on the phone")
            runCatching {
                context.startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        val pkg = musicPackage ?: runCatching { NowPlaying.current(context) }.getOrNull()?.packageName
            ?: return logger.log("music card: nothing playing, no app to open")
        val app = CarApps.forPackage(context, pkg) ?: return logger.log("music card: $pkg has no screen to open")
        logger.log("music card: open $pkg")
        openCounted(app)
    }

    /**
     * During a call (phone or WhatsApp) the car's own stereo draws its call bar over the top of the screen,
     * and nothing from the phone can hide it: move the apps down below it until the call ends.
     */
    private var callTop = 0
    private val audio by lazy { context.getSystemService(android.media.AudioManager::class.java) }

    private fun refreshCall() {
        val mode = audio?.mode
        val inCall = mode == android.media.AudioManager.MODE_IN_CALL || mode == android.media.AudioManager.MODE_IN_COMMUNICATION
        val want = if (inCall) height * CALL_BAR_PERCENT / 100 else 0
        if (want == callTop) return
        callTop = want
        logger.log(if (inCall) "call: apps moved below the car's call bar" else "call over: apps back to the top")
        layoutPanes()
    }

    /** The music app and whether it plays, as last written to the log. */
    private var musicNoted: String? = null

    /** Writes down when the music starts or stops (which app, never the song), to match against what was tapped. */
    private fun noteMusic() {
        val t = runCatching { NowPlaying.current(context) }.getOrNull()
        val state = t?.let { "${it.packageName} ${if (it.playing) "playing" else "paused"}" }
        if (state == musicNoted) return
        if (state != null || musicNoted != null) logger.log("music: ${state ?: "none"}")
        musicNoted = state
    }

    private fun refresh() {
        if (!running) return
        refreshShortcuts()
        refreshNight()
        refreshCall()
        checkPhone()
        if (SystemClock.elapsedRealtime() - lastFix > STALE_MS) speed.text = "-- km/h"
        noteMusic()
        if (appMode) return
        val track = runCatching { NowPlaying.shown(context) }.getOrNull()

        val access = NowPlaying.hasAccess(context)
        setIfChanged(musicTitle, track?.title ?: ui.getString(if (access) R.string.dash_music else R.string.car_music_no_access))
        setIfChanged(musicArtist, track?.artist ?: if (access) "" else ui.getString(R.string.car_music_no_access_hint))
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
        val track = runCatching { NowPlaying.shown(context) }.getOrNull()
        musicPackage = track?.packageName
        if (track?.playing == true) musicAt = SystemClock.elapsedRealtime()
        // Always the same apps in the same places, so the driver finds them without looking: the playing
        // app used to slip in second and push the rest down. Long-press one to change them.
        val wanted = CarApps.rail(context).distinctBy { it.packageName }.take(SHORTCUTS)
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
                        openCounted(app)
                    }
                    // Changing the favorites from the car: the app list, where a long press adds or removes.
                    setOnLongClickListener {
                        logger.log("rail: edit favorites")
                        closeDrawer()
                        openDrawer()
                        true
                    }
                }, square(56).apply { topMargin = dp(8) })
            }
            shortcuts.post { fitShortcuts() }
        }
    }

    // --- small builders ---

    /** Hides the shortcuts that don't fit the rail's room for them. */
    private fun fitShortcuts() {
        val slots = maxOf(1, shortcuts.height / dp(64))
        railSlots = slots
        for (i in 0 until shortcuts.childCount) shortcuts.getChildAt(i).visibility = if (i < slots) View.VISIBLE else View.GONE
    }

    private fun mediaButton(symbol: String, button: NowPlaying.Button, wide: Boolean = false) =
        label(symbol, 22f, if (wide) Color.BLACK else TEXT, bold = true).apply {
            background = if (wide) round(TEXT, 27) else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x33FFFFFF) }
            isClickable = true
            setOnClickListener {
                // The driver has the music now: stop playing it again on our own after connecting.
                if (resumeTry != null) logger.log("connected again: driver pressed $button, no more auto play")
                resumeTry?.let { main.removeCallbacks(it) }
                resumeTry = null
                // Play/pause does what the button shows, not a toggle: right after connecting the player flips
                // between paused and buffering, and a toggle then paused what the driver wanted playing.
                val how = runCatching {
                    if (button != NowPlaying.Button.PLAY_PAUSE) NowPlaying.press(context, button)
                    else if (text == "▶") NowPlaying.play(context).also { text = "❚❚" }
                    else NowPlaying.pause(context).also { text = "▶" }
                }.getOrElse { "failed: $it" }
                logger.log("media $button -> $how")
                main.postDelayed({ refresh() }, 500)
            }
        }

    private fun roundButton(text: String, bg: Int, fg: Int, size: Float, onClick: () -> Unit) = label(text, size, fg, bold = true).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(bg) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun iconButton(icon: Int, onClick: () -> Unit) = ImageView(ui).apply {
        setImageResource(icon)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CARD) }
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
        const val DIVIDER = 32
        const val CORNER = 20
        const val MIN_RATIO = 0.3f
        const val SHORTCUTS = 6
        /** "sáb 6 dic": in the phone's language. */
        const val DATE_FORMAT = "EEE d MMM"
        const val TICK_MS = 2_000L
        const val STALE_MS = 5_000L
        val BG = Color.parseColor("#FF0B0F16")
        const val PER_ROW = 8
        const val KEY_DEL = "\u0000del"
        const val NOTICE_MS = 10_000L
        const val RESUME_DELAY_MS = 3_000L
        const val RESUME_APP_MS = 2 * 60 * 60_000L
        /** After each Play on connecting, how long to wait before checking it took (and trying again). */
        private val MUSIC_RETRIES_MS = longArrayOf(3_000L, 4_000L, 6_000L, 8_000L)
        const val HOT_C = 44f
        const val HOT_REPEAT_MS = 15 * 60_000L
        const val LOW_LEVEL = 15
        const val WARN_MS = 12_000L
        const val CALL_CARD_MS = CarVoice.CALL_CARD_MS
        /** How much of the screen's height the car's call bar takes (from photos of the Emgrand's). */
        const val CALL_BAR_PERCENT = 20
        const val NOTICE_WIDTH = 560
        /** An upright app's width for its height: a phone's shape, a bit wider to use the car's room. */
        private const val UPRIGHT_RATIO = 0.62f
        /** Their videos are protected (black on the car); [protectedNotice] says so. */
        private val PROTECTED_VIDEO_APPS = setOf(
            "com.netflix.mediaclient", "com.disney.disneyplus", "com.amazon.avod.thirdpartyclient", "com.hbo.hbonow", "com.wbd.stream",
        )
        val CARD = Color.parseColor("#F21B2230")
        val TEXT = Color.parseColor("#F1F5F9")
        val MUTED = Color.parseColor("#A9B4C2")
        val ACCENT = Color.parseColor("#60A5FA")
        /** After the ride app opens, so the split comes once it's on screen. */
        const val OFFER_MUSIC_DELAY_MS = 1_500L
        const val MUSIC_PER_ROW = 3
        /** Apps offered in a pane's picker, with "Todas" after them: two rows of three. */
        const val PICK_APPS = 5
        /** Under this, a touch on the middle bar is a tap (the menu), not a drag. */
        const val TAP_SLOP = 10
        const val MENU_WIDTH = 440
        const val DRAWER_GUARD_MS = 450L
        val MENU_BG = Color.parseColor("#FF161C27")
        val SPLIT_ON = Color.parseColor("#6660A5FA")
        const val SPLIT_TIP_SEEN = "split_tip_seen"
        /** A fix older than this says nothing about moving (parked indoors, no GPS). */
        const val SAVER_FIX_MS = 30_000L
        const val SAVER_MAX_KMH = 5f
        const val SAVER_MOVE_MS = 60_000L
        const val SAVER_DRIFT_DP = 24
        val AMBER = Color.parseColor("#FBBF24")
    }
}
