package dev.caraalink.video

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import dev.caraalink.R
import kotlin.math.roundToInt

/**
 * The car's home screen while Android Auto isn't showing: clock and date,
 * GPS speed, phone battery, Bluetooth audio state and media buttons, plus
 * either the "open Android Auto" button or what the driver must do on the
 * phone. Everything is read from the phone itself; nothing needs the
 * network. Call [start] when it's on screen and [stop] when it leaves.
 */
class CarDashboard(
    private val context: Context,
    /** Amber message for the driver (title, body), or null when all is well. */
    private val alert: Pair<Int, Int>?,
    /** Extra view under the alert, e.g. the ⋮ → menu hint. */
    private val hint: View?,
    private val onOpenAa: (() -> Unit)?,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val locations = context.getSystemService(LocationManager::class.java)

    private lateinit var speed: TextView
    private lateinit var battery: TextView
    private lateinit var bluetooth: TextView
    private lateinit var playState: TextView
    private lateinit var songTitle: TextView
    private lateinit var playButton: TextView
    private var lastFix = 0L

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
            setPadding(dp(36), dp(24), dp(36), dp(24))
        }

        // Top bar: date on the left, Bluetooth and battery on the right.
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextClock(context).apply {
            format12Hour = "EEEE d 'de' MMMM"
            format24Hour = "EEEE d 'de' MMMM"
            textSize = 22f
            setTextColor(MUTED)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bluetooth = chip()
        battery = chip()
        top.addView(bluetooth)
        top.addView(battery, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
        root.addView(top)

        // Middle: big clock, speed card, music card.
        val middle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        middle.addView(TextClock(context).apply {
            format12Hour = "h:mm"
            format24Hour = "HH:mm"
            textSize = 110f
            setTextColor(TEXT)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            includeFontPadding = false
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f))
        middle.addView(speedCard(), LinearLayout.LayoutParams(0, dp(CARD_H), 0.8f).apply { marginEnd = dp(20) })
        middle.addView(musicCard(), LinearLayout.LayoutParams(0, dp(CARD_H), 1.2f))
        root.addView(middle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Bottom: what the driver has to do, or the way back into Android Auto.
        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        if (alert != null) {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(24), dp(14), dp(24), dp(14))
                background = round(ALERT_BG, 18)
            }
            box.addView(label(context.getString(alert.first), 24f, AMBER, bold = true))
            box.addView(label(context.getString(alert.second), 17f, TEXT))
            hint?.let { box.addView(it) }
            bottom.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        } else if (onOpenAa != null) {
            bottom.addView(label(context.getString(R.string.car_open_aa), 26f, Color.WHITE, bold = true).apply {
                setPadding(dp(56), dp(20), dp(56), dp(20))
                background = round(BRAND, 40)
                isClickable = true
                setOnClickListener { onOpenAa.invoke() }
            })
        }
        root.addView(bottom)

        refresh()
        return FrameLayout(context).apply {
            setBackgroundColor(BACKGROUND)
            addView(root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun speedCard() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = round(SURFACE, 24)
        speed = label("--", 72f, ACCENT, bold = true).apply { includeFontPadding = false }
        addView(speed)
        addView(label(context.getString(R.string.dash_kmh), 20f, MUTED))
    }

    private fun musicCard() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = round(SURFACE, 24)
        setPadding(dp(20), 0, dp(20), 0)
        songTitle = oneLine(label(context.getString(R.string.dash_music), 22f, TEXT, bold = true))
        addView(songTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        playState = oneLine(label("", 17f, MUTED))
        addView(playState, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        buttons.addView(mediaButton("⏮", KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        playButton = mediaButton("⏯", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        buttons.addView(playButton, LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON)).apply { marginStart = dp(24); marginEnd = dp(24) })
        buttons.addView(mediaButton("⏭", KeyEvent.KEYCODE_MEDIA_NEXT))
        addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
    }

    private fun mediaButton(symbol: String, key: Int) = label(symbol, 30f, Color.WHITE, bold = true).apply {
        layoutParams = LinearLayout.LayoutParams(dp(BUTTON), dp(BUTTON))
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BRAND) }
        isClickable = true
        setOnClickListener {
            val now = SystemClock.uptimeMillis()
            audio?.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, key, 0))
            audio?.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, key, 0))
            // The player takes a moment to change state.
            main.postDelayed({ refresh() }, 600)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        main.removeCallbacks(tick)
        main.post(tick)
        runCatching {
            if (locations?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true) {
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, gps, Looper.getMainLooper())
            }
        }
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        runCatching { locations?.removeUpdates(gps) }
    }

    private fun onLocation(fix: Location) {
        lastFix = SystemClock.elapsedRealtime()
        speed.text = if (fix.hasSpeed()) (fix.speed * 3.6f).roundToInt().toString() else "--"
    }

    private fun refresh() {
        // A GPS that stopped reporting (tunnel, parking garage) shouldn't leave an old speed up.
        if (SystemClock.elapsedRealtime() - lastFix > STALE_MS) speed.text = "--"

        val status = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = status?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (l >= 0 && s > 0) l * 100 / s else null
        }
        val charging = status?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } == true
        battery.text = if (level == null) "🔋 --" else "${if (charging) "⚡" else "🔋"} $level%"
        battery.setTextColor(if (level != null && level <= 15 && !charging) AMBER else TEXT)

        val bt = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } == true
        bluetooth.text = context.getString(if (bt) R.string.dash_bt_on else R.string.dash_bt_off)
        bluetooth.setTextColor(if (bt) ACCENT else AMBER)

        val track = dev.caraalink.service.NowPlaying.current(context)
        val playing = track?.playing == true || audio?.isMusicActive == true
        val state = context.getString(if (playing) R.string.dash_playing else R.string.dash_paused)
        setIfChanged(songTitle, track?.title ?: context.getString(R.string.dash_music))
        setIfChanged(playState, track?.artist ?: state)
        playButton.text = if (playing) "⏸" else "▶"
    }

    /** Long song names scroll instead of wrapping out of the card. */
    private fun oneLine(view: TextView) = view.apply {
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
        marqueeRepeatLimit = -1
        isSelected = true
    }

    /** Re-setting the same text would restart the marquee every tick. */
    private fun setIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    private fun chip() = label("", 18f, TEXT, bold = true).apply {
        setPadding(dp(16), dp(8), dp(16), dp(8))
        background = round(SURFACE, 20)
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

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private companion object {
        const val TICK_MS = 2_000L
        const val STALE_MS = 5_000L
        const val CARD_H = 210
        const val BUTTON = 64
        val BACKGROUND = Color.parseColor("#0A0E12")
        val SURFACE = Color.parseColor("#121A20")
        val ALERT_BG = Color.parseColor("#2A1F08")
        val ACCENT = Color.parseColor("#5EEAD4")
        val BRAND = Color.parseColor("#0D9488")
        val MUTED = Color.parseColor("#8AA3A8")
        val TEXT = Color.parseColor("#E8F1F2")
        val AMBER = Color.parseColor("#FBBF24")
    }
}
