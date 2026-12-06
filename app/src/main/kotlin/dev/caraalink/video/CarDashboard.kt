package dev.caraalink.video

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import dev.caraalink.R
import dev.caraalink.aa.NightMode
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.service.CarNotices
import dev.caraalink.service.NavNotice
import dev.caraalink.service.NowPlaying
import dev.caraalink.settings.AppSettings
import dev.caraalink.settings.AppSettings.DashTheme
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * The car's home screen while Android Auto isn't showing: the driver's car
 * photo with the way back into Android Auto, and cards for the clock,
 * weather, music and phone battery, in one of a few colour themes. Also what
 * works without car apps mode: the microphone, messages and app calls as cards
 * (read aloud, answer by voice), and the next turn while Maps or Waze navigates.
 * Call [start] when it's on screen and [stop] when it leaves.
 */
class CarDashboard(
    private val context: Context,
    /** Amber message for the driver (title, body), or null when all is well. */
    private val alert: Pair<Int, Int>?,
    /** Extra view under the alert, e.g. the ⋮ → menu hint. */
    private val hint: View?,
    private val onOpenAa: (() -> Unit)?,
    /** Car apps mode: phone apps to offer under the photo, and what a tap does. */
    private val apps: List<CarApp> = emptyList(),
    private val onOpenApp: (CarApp) -> Unit = {},
) {
    private class Palette(
        val bgTop: Int, val bgBottom: Int, val heroTop: Int, val heroBottom: Int,
        val card: Int, val text: Int, val muted: Int, val accent: Int, val button: Int, val buttonText: Int,
    )

    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val locations = context.getSystemService(LocationManager::class.java)
    private val logger = DiagnosticLogger(context, "car-dashboard")
    private val p = palette(resolveTheme())

    private lateinit var speed: TextView
    private lateinit var bluetooth: TextView
    private lateinit var songTitle: TextView
    private lateinit var songArtist: TextView
    private lateinit var playButton: TextView
    private lateinit var weatherTemp: TextView
    private lateinit var weatherText: TextView
    private lateinit var batteryLevel: TextView
    private lateinit var batteryState: TextView
    private lateinit var batteryFill: View
    private lateinit var batteryRest: View
    private var lastFix = 0L
    private lateinit var frame: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var navArrow: ImageView
    private lateinit var navTitle: TextView
    private lateinit var navText: TextView
    private var shownStep: NavNotice.Step? = null

    // --- cards: messages, calls, what the voice heard ---
    private var notice: View? = null
    private var cardText: TextView? = null
    private var shownKey: String? = null
    private val dropLater = Runnable { dropCard() }
    private val noticeListener: (CarNotices.Notice) -> Unit = { n -> main.post { onNotice(n) } }
    private val noticeRemoved: (String) -> Unit = { key -> main.post { if (key == shownKey) dropCard() } }

    private val voice = CarVoice(context.applicationContext, context, logger, object : CarVoice.Host {
        override fun showCard(title: String, text: String, ms: Long, actions: List<Pair<String, () -> Unit>>) =
            this@CarDashboard.showCard(title, text, null, ms, actions)
        override fun dropCard() = this@CarDashboard.dropCard()
        override fun hearing(text: String) { cardText?.text = text }
        override fun openApp(app: CarApp) = this@CarDashboard.openApp(app)
        override fun refresh() = this@CarDashboard.refresh()
        override fun askPermissions(needed: Array<String>) {
            val host = runCatching { CarHostActivity.on(context.getSystemService(android.view.WindowManager::class.java).defaultDisplay.displayId) }.getOrNull()
            if (host != null) return host.requestPermissions(needed, 7)
            // No window of ours on the car screen: DriveDeck's permissions open on the phone.
            runCatching {
                context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), CarVoice.onPhone())
            }
        }
    })

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            main.postDelayed(this, TICK_MS)
        }
    }

    private val gps = LocationListener { onLocation(it) }

    fun build(): View {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(14), dp(22), dp(18))
        }

        // Header: title on the left, Bluetooth audio on the right.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label(context.getString(R.string.dash_title), 17f, p.text, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { gravity = Gravity.CENTER_VERTICAL })
        (header.getChildAt(0) as TextView).gravity = Gravity.START or Gravity.CENTER_VERTICAL
        bluetooth = label("", 14f, p.text, bold = true).apply {
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = round(p.card, 16)
        }
        header.addView(micButton(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(MIC)).apply { marginEnd = dp(10) })
        header.addView(bluetooth)
        root.addView(header)

        val body = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        body.addView(hero(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f))
        body.addView(grid(), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(14) })
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })

        frame = FrameLayout(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.bgTop, p.bgBottom))
            addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        refresh()
        return frame
    }

    /** Voice commands; held down, the phone's assistant. */
    private fun micButton() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(16), 0, dp(18), 0)
        background = round(p.button, MIC / 2)
        isClickable = true
        addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(p.buttonText)
        }, LinearLayout.LayoutParams(dp(26), dp(26)))
        addView(label(context.getString(R.string.dash_voice), 16f, p.buttonText, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
        setOnClickListener {
            logger.log("mic tapped")
            voice.listen()
        }
        setOnLongClickListener {
            voice.openAssistant()
            true
        }
    }

    /** The next turn while Maps or Waze navigates on the phone: over the photo, under the speed. */
    private fun navBanner() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(10), dp(16), dp(10))
        background = round(0xF2202938.toInt(), 20)
        visibility = View.GONE
        navArrow = ImageView(context)
        addView(navArrow, LinearLayout.LayoutParams(dp(56), dp(56)))
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0) }
        navTitle = label("", 22f, Color.WHITE, bold = true).apply { gravity = Gravity.START; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        navText = label("", 15f, CARD_MUTED).apply { gravity = Gravity.START; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        words.addView(navTitle)
        words.addView(navText)
        addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun refreshNav() {
        val step = NavNotice.current
        if (step === shownStep) return
        if ((step == null) != (shownStep == null)) logger.log(if (step == null) "nav card off" else "nav card on (${step.packageName})")
        shownStep = step
        nav.visibility = if (step == null) View.GONE else View.VISIBLE
        if (step == null) return
        navArrow.setImageDrawable(step.arrow ?: runCatching { context.packageManager.getApplicationIcon(step.packageName) }.getOrNull())
        navTitle.text = step.title.ifEmpty { step.text }
        navText.text = if (step.title.isEmpty()) "" else step.text
        navText.visibility = if (navText.text.isEmpty()) View.GONE else View.VISIBLE
    }

    /** In car apps mode on the car; otherwise on the phone, whose sound goes to the car. */
    private fun openApp(app: CarApp) {
        if (apps.isNotEmpty()) return onOpenApp(app)
        logger.log("opening ${app.packageName} on the phone")
        runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), CarVoice.onPhone())
        }.onFailure { logger.log("open failed: $it") }
    }

    private fun onNotice(n: CarNotices.Notice) {
        if (n.isCall) return showCall(n)
        when (AppSettings.carNotices(context)) {
            false -> return
            null -> askNotices(n)
            true -> showNotice(n)
        }
    }

    /** A call from an app (WhatsApp...): who, and its own buttons (answer, decline, hang up). Stays while it rings. */
    private fun showCall(n: CarNotices.Notice) {
        logger.log("call notice from ${n.packageName}")
        val answer = Regex("(?i)contest|respond|acept|answer|accept")
        val actions = n.call.map { a ->
            a.title.toString() to {
                val ok = CarNotices.press(context, a)
                logger.log("call notice: ${if (ok) "pressed" else "failed"}")
                dropCard()
            }
        }.sortedBy { if (answer.containsMatchIn(it.first)) 1 else 0 }
        showCard(who(n), n.text, appIcon(n.packageName), CarVoice.CALL_CARD_MS, actions)
        shownKey = n.key
    }

    private fun askNotices(n: CarNotices.Notice) {
        logger.log("notice: asking whether to show notices")
        showCard(
            context.getString(R.string.car_notices_ask), context.getString(R.string.car_notices_ask_hint), appIcon(n.packageName), CarVoice.CARD_MS * 2,
            actions = listOf(
                context.getString(R.string.car_notices_no) to {
                    AppSettings.setCarNotices(context, false)
                    logger.log("notices: driver said no")
                    dropCard()
                },
                context.getString(R.string.car_notices_yes) to {
                    AppSettings.setCarNotices(context, true)
                    logger.log("notices: driver said yes")
                    showNotice(n)
                },
            ),
        )
    }

    private fun showNotice(n: CarNotices.Notice) {
        logger.log("notice from ${n.packageName}")
        voice.lastNotice = n
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (n.reply != null) actions += ("🎤 " + context.getString(R.string.car_notice_reply)) to { voice.replyByVoice(n) }
        actions += ("🔊 " + context.getString(R.string.car_notice_read)) to {
            main.removeCallbacks(dropLater)
            main.postDelayed(dropLater, CarVoice.CARD_MS)
            voice.readAloud(n)
        }
        showCard(who(n), n.text, appIcon(n.packageName), CarVoice.CARD_MS, actions)
        shownKey = n.key
    }

    private fun who(n: CarNotices.Notice) = listOf(n.app, n.title).filter { it.isNotEmpty() }.distinct().joinToString(" · ")

    private fun appIcon(pkg: String) = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()

    /** A card at the top of the screen; [actions]: buttons under it, the last one stands out. No [icon]: the microphone. */
    private fun showCard(title: String, text: String, icon: android.graphics.drawable.Drawable?, ms: Long, actions: List<Pair<String, () -> Unit>> = emptyList()) {
        dropCard()
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = round(0xF2202938.toInt(), 20)
            setPadding(dp(18), dp(14), dp(14), dp(14))
            isClickable = true
            elevation = dp(10).toFloat()
        }
        val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(ImageView(context).apply {
            if (icon != null) setImageDrawable(icon) else { setImageResource(R.drawable.ic_mic); setColorFilter(CARD_ACCENT) }
        }, LinearLayout.LayoutParams(dp(36), dp(36)))
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
        words.addView(oneLine(label(title, 18f, Color.WHITE, bold = true).apply { gravity = Gravity.START }))
        cardText = label(text, 15f, CARD_MUTED).apply { gravity = Gravity.START; maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        words.addView(cardText)
        head.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(label("✕", 18f, Color.WHITE, bold = true).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CARD_BUTTON) }
            isClickable = true
            setOnClickListener {
                voice.cancel()
                dropCard()
            }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        box.addView(head)
        if (actions.isNotEmpty()) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
            actions.forEachIndexed { i, (text, onClick) ->
                val strong = i == actions.lastIndex
                row.addView(label(text, 17f, if (strong) Color.BLACK else Color.WHITE, bold = true).apply {
                    background = round(if (strong) CARD_ACCENT else CARD_BUTTON, 24)
                    setPadding(dp(22), 0, dp(22), 0)
                    isClickable = true
                    setOnClickListener { onClick() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(50)).apply { marginStart = dp(10) })
            }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        val w = minOf(dp(CARD_WIDTH), frame.width.takeIf { it > 0 }?.minus(dp(40)) ?: dp(CARD_WIDTH))
        frame.addView(box, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
            .apply { topMargin = dp(12) })
        notice = box
        main.postDelayed(dropLater, ms)
    }

    private fun dropCard() {
        shownKey = null
        main.removeCallbacks(dropLater)
        notice?.let { frame.removeView(it) }
        notice = null
        cardText = null
    }

    /** The big card: the car photo, GPS speed in the corner, Android Auto (or what to do) at the bottom. */
    private fun hero(): View {
        val card = FrameLayout(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(p.heroTop, p.heroBottom)).apply {
                cornerRadius = dp(24).toFloat()
            }
            clipToOutline = true
        }
        val photo = loadPhoto()
        if (photo != null) {
            card.addView(ImageView(context).apply {
                setImageBitmap(photo)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            val empty = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            empty.addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_car)
                setColorFilter(p.accent)
                alpha = 0.85f
            }, LinearLayout.LayoutParams(dp(150), dp(150)))
            empty.addView(label(context.getString(R.string.dash_photo_hint), 14f, p.muted))
            card.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply { topMargin = dp(40) })
        }

        speed = label("-- km/h", 20f, p.text, bold = true).apply {
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = round(p.card, 18)
        }
        card.addView(speed, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START).apply { setMargins(dp(14), dp(14), 0, 0) })
        nav = navBanner()
        card.addView(nav, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP).apply { setMargins(dp(14), dp(72), dp(14), 0) })

        val bottom = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
            .apply { setMargins(dp(14), 0, dp(14), dp(14)) }
        if (alert != null) {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(18), dp(12), dp(18), dp(12))
                background = round(ALERT_BG, 18)
            }
            box.addView(label(context.getString(alert.first), 20f, AMBER, bold = true))
            box.addView(label(context.getString(alert.second), 14f, Color.WHITE))
            hint?.let { box.addView(it) }
            card.addView(box, bottom)
        } else if (onOpenAa != null) {
            val aa = label(context.getString(if (apps.isEmpty()) R.string.car_open_aa else R.string.dash_aa_short), 20f, p.buttonText, bold = true).apply {
                setPadding(dp(18), dp(16), dp(18), dp(16))
                background = round(p.button, 30)
                isClickable = true
                setOnClickListener {
                    logger.log("open Android Auto tapped")
                    onOpenAa.invoke()
                }
            }
            if (apps.isEmpty()) {
                card.addView(aa, bottom)
            } else {
                // Apps first (thumb's reach from the driver's seat), Android Auto at the end.
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = round(withAlpha(p.card, 0xE6), 30)
                }
                for (app in apps) row.addView(appTile(app), LinearLayout.LayoutParams(dp(60), dp(60)).apply { marginEnd = dp(10) })
                row.addView(aa, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(row, bottom)
            }
        }
        return card
    }

    private fun appTile(app: CarApp) = ImageView(context).apply {
        setImageDrawable(app.icon)
        contentDescription = app.label
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = round(withAlpha(Color.WHITE, 0x26), 18)
        isClickable = true
        setOnClickListener {
            logger.log("app tapped: ${app.packageName}")
            onOpenApp(app)
        }
    }

    /** Clock and weather on top, music and battery below. */
    private fun grid(): View {
        val clock = card().apply {
            addView(TextClock(context).apply {
                format12Hour = "h:mm a"
                format24Hour = "HH:mm"
                textSize = 40f
                setTextColor(p.text)
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
            })
            addView(TextClock(context).apply {
                format12Hour = "EEEE d 'de' MMMM"
                format24Hour = "EEEE d 'de' MMMM"
                textSize = 15f
                setTextColor(p.muted)
            })
        }
        val weather = card().apply {
            weatherTemp = label("--°", 40f, p.text, bold = true).apply { gravity = Gravity.START; includeFontPadding = false }
            weatherText = label("", 15f, p.muted).apply { gravity = Gravity.START }
            addView(weatherTemp)
            addView(weatherText)
        }
        val music = card(center = true).apply {
            songTitle = oneLine(label(context.getString(R.string.dash_music), 17f, p.text, bold = true))
            songArtist = oneLine(label("", 13f, p.muted))
            addView(songTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(songArtist, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val buttons = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            buttons.addView(mediaButton("⏮", NowPlaying.Button.PREVIOUS))
            playButton = mediaButton("▶", NowPlaying.Button.PLAY_PAUSE)
            buttons.addView(playButton, LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON)).apply { marginStart = dp(16); marginEnd = dp(16) })
            buttons.addView(mediaButton("⏭", NowPlaying.Button.NEXT))
            addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        val battery = card().apply {
            addView(label(context.getString(R.string.dash_battery), 14f, p.muted).apply { gravity = Gravity.START })
            batteryLevel = label("--", 36f, p.text, bold = true).apply { gravity = Gravity.START; includeFontPadding = false }
            addView(batteryLevel)
            val bar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                background = round(withAlpha(p.text, 0x33), 6)
                clipToOutline = true
            }
            batteryFill = View(context).apply { background = round(p.accent, 6) }
            batteryRest = View(context)
            bar.addView(batteryFill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f))
            bar.addView(batteryRest, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)).apply { topMargin = dp(10) })
            batteryState = label("", 13f, p.muted).apply { gravity = Gravity.START }
            addView(batteryState, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        fun row(a: View, b: View) = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
            addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = dp(14) })
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(row(clock, weather), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(row(music, battery), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.15f).apply { topMargin = dp(14) })
        }
    }

    private fun card(center: Boolean = false) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = if (center) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
        setPadding(dp(20), dp(14), dp(20), dp(14))
        background = round(p.card, 22)
    }

    private fun mediaButton(symbol: String, button: NowPlaying.Button) = label(symbol, 24f, p.buttonText, bold = true).apply {
        layoutParams = LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.button) }
        isClickable = true
        setOnClickListener {
            val how = runCatching { NowPlaying.press(context, button) }.getOrElse { "failed: $it" }
            logger.log("media $button -> $how")
            // The player takes a moment to change state.
            main.postDelayed({ refresh() }, 500)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        main.removeCallbacks(tick)
        main.post(tick)
        CarNotices.listener = noticeListener
        CarNotices.removed = noticeRemoved
        CarNotices.wake(context)
        runCatching {
            if (locations?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, gps, Looper.getMainLooper())
            }
        }
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        runCatching { locations?.removeUpdates(gps) }
        dropCard()
        // Only ours: the map home may have taken them over already.
        if (CarNotices.listener === noticeListener) CarNotices.listener = null
        if (CarNotices.removed === noticeRemoved) CarNotices.removed = null
        voice.release()
    }

    private fun onLocation(fix: Location) {
        lastFix = SystemClock.elapsedRealtime()
        dev.caraalink.service.ParkedCar.fix = fix
        speed.text = if (fix.hasSpeed()) "${(fix.speed * 3.6f).roundToInt()} km/h" else "-- km/h"
    }

    private fun refresh() {
        // A GPS that stopped reporting (tunnel, parking garage) shouldn't leave an old speed up.
        if (SystemClock.elapsedRealtime() - lastFix > STALE_MS) speed.text = "-- km/h"
        refreshNav()

        val bt = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } == true
        bluetooth.text = context.getString(if (bt) R.string.dash_bt_on else R.string.dash_bt_off)
        bluetooth.setTextColor(if (bt) p.text else AMBER)

        val track = runCatching { NowPlaying.current(context) }.getOrNull()
        val playing = track?.playing ?: (audio?.isMusicActive == true)
        setIfChanged(songTitle, track?.title ?: context.getString(R.string.dash_music))
        setIfChanged(songArtist, track?.artist ?: context.getString(if (playing) R.string.dash_playing else R.string.dash_paused))
        playButton.text = if (playing) "❚❚" else "▶"

        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = status?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && s > 0) l * 100 / s else null
        }
        val charging = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
        batteryLevel.text = if (level == null) "--" else "$level %"
        batteryLevel.setTextColor(if (level != null && level <= 15 && !charging) AMBER else p.text)
        batteryState.text = context.getString(if (charging) R.string.dash_charging else R.string.dash_on_battery)
        (batteryFill.layoutParams as LinearLayout.LayoutParams).weight = (level ?: 0) / 100f
        (batteryRest.layoutParams as LinearLayout.LayoutParams).weight = 1f - (level ?: 0) / 100f
        batteryFill.requestLayout()

        if (AppSettings.dashWeather(context)) {
            DashWeather.refreshIfStale(context) { main.post { refresh() } }
            val w = DashWeather.latest
            weatherTemp.text = if (w == null) "--°" else "${DashWeather.symbol(w.code, w.isDay)} ${w.tempC}°C"
            weatherText.text = context.getString(if (w == null) R.string.weather_loading else DashWeather.describe(w.code))
        } else {
            weatherTemp.text = "--°"
            weatherText.text = context.getString(R.string.weather_off)
        }
    }

    private fun resolveTheme(): DashTheme {
        val chosen = AppSettings.dashTheme(context)
        if (chosen != DashTheme.AUTO) return chosen
        val night = NightMode.current(context) ?: Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it >= 19 || it < 7 }
        return if (night) DashTheme.NIGHT else DashTheme.SKY
    }

    private fun palette(theme: DashTheme) = when (theme) {
        DashTheme.SKY -> Palette(
            c("#BFE4F8"), c("#E9F6FF"), c("#9ED4F2"), c("#D9F0C8"),
            c("#D9FFFFFF"), c("#0F2F45"), c("#4E6C80"), c("#1E88E5"), c("#7CB342"), Color.WHITE,
        )
        DashTheme.MINT -> Palette(
            c("#0D3634"), c("#185A53"), c("#22766C"), c("#0F3E3A"),
            c("#24FFFFFF"), c("#F1FFFB"), c("#A9D8CE"), c("#B9F6CA"), c("#B9F6CA"), c("#0D3634"),
        )
        DashTheme.GALAXY -> Palette(
            c("#170D30"), c("#3A1D63"), c("#5B2A92"), c("#21104A"),
            c("#22FFFFFF"), c("#F6EEFF"), c("#C6B3E3"), c("#E1B3FF"), c("#CDA8F5"), c("#1B1036"),
        )
        else -> Palette(
            c("#0A0D14"), c("#111827"), c("#1A2433"), c("#0C111B"),
            c("#1E293B"), c("#E8EEF6"), c("#94A3B8"), c("#60A5FA"), c("#1D4ED8"), Color.WHITE,
        )
    }

    /** The driver's car photo, scaled down to roughly the card's size. */
    private fun loadPhoto() = runCatching {
        val file = AppSettings.carPhoto(context)
        if (!file.exists()) return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 1000) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()

    /** Long song names scroll instead of wrapping out of the card. */
    private fun oneLine(view: TextView) = view.apply {
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.MARQUEE
        marqueeRepeatLimit = -1
        isSelected = true
    }

    /** Re-setting the same text would restart the marquee every tick. */
    private fun setIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(context).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun round(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha shl 24)

    private fun c(hex: String) = Color.parseColor(hex)

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private companion object {
        const val TICK_MS = 2_000L
        const val STALE_MS = 5_000L
        const val BUTTON = 54
        const val MIC = 48
        const val CARD_WIDTH = 620
        val CARD_MUTED = Color.parseColor("#A9B4C2")
        val CARD_BUTTON = Color.parseColor("#F2334155")
        val CARD_ACCENT = Color.parseColor("#60A5FA")
        val ALERT_BG = Color.parseColor("#E62A1F08")
        val AMBER = Color.parseColor("#FBBF24")
    }
}
