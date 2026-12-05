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
    /** The drawer picks the app for the second pane, not the main one. */
    private var pickingSplit = false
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
        dropMusicPicker()
        layoutPanes()
    }

    /** Sizes and places the panes: the main one right of the rail, then (split) the bar and the second one. */
    private fun layoutPanes() {
        val room = width - railWidth - if (appMode) 0 else columnWidth
        val bar = dp(DIVIDER)
        val first = if (splitOn) ((room - bar) * ratio).roundToInt() else room
        apps.layoutParams = (apps.layoutParams as FrameLayout.LayoutParams).apply {
            leftMargin = railWidth
            width = first
            topMargin = callTop
        }
        val on = splitOn && appMode
        divider.visibility = if (on) View.VISIBLE else View.GONE
        split.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            divider.translationX = 0f
            divider.layoutParams = (divider.layoutParams as FrameLayout.LayoutParams).apply { leftMargin = railWidth + first; width = bar; topMargin = callTop }
            split.layoutParams = (split.layoutParams as FrameLayout.LayoutParams).apply {
                leftMargin = railWidth + first + bar
                width = room - first - bar
                topMargin = callTop
            }
        }
        splitButton.setImageResource(if (splitOn) R.drawable.ic_split_close else R.drawable.ic_split)
        splitButton.visibility = if (appMode) View.VISIBLE else View.GONE
        follow(appsCorners, apps)
        follow(splitCorners, split)
        musicPicker?.let { p ->
            if (split.visibility == View.VISIBLE) { follow(p, split); p.post { musicPickerTouch() } } else dropMusicPicker()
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
        appMode = app
        if (!app) splitOn = false
        columnView.visibility = if (app) View.GONE else View.VISIBLE
        layoutPanes()
        bottomButton.text = if (app) "⌂" else "▦"
        dev.caraalink.service.CarNotices.listener = { n -> main.post { onNotice(n) } }
        dev.caraalink.service.CarNotices.removed = { key -> main.post { if (key == shownKey) dropNotice() } }
        dev.caraalink.service.CarNotices.wake(context)
        if (!running) {
            if (!resumed) {
                resumed = true
                main.postDelayed({ resumeOnConnect() }, RESUME_DELAY_MS)
            }
            running = true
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
        dev.caraalink.service.CarNotices.listener = null
        dev.caraalink.service.CarNotices.removed = null
        tts?.shutdown()
        tts = null
        recognizer?.destroy()
        recognizer = null
    }

    // --- notices from the phone ---

    private var notice: View? = null
    private var tts: android.speech.tts.TextToSpeech? = null
    private val dropNoticeLater = Runnable { dropNotice() }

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
            if (n.reply != null) action("🎤 " + ui.getString(R.string.car_notice_reply)) { replyByVoice(n) }
            action("🔊 " + ui.getString(R.string.car_notice_read), strong = true) { readAloud(n) }
        }
        card.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })

        if (!ask) lastNotice = n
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

    /** Reads the message out loud, through the car's speakers like the rest of the phone's sound. */
    private fun readAloud(n: dev.caraalink.service.CarNotices.Notice) {
        main.removeCallbacks(dropNoticeLater)
        main.postDelayed(dropNoticeLater, NOTICE_MS)
        val say = ui.getString(R.string.car_notice_spoken, n.title.ifEmpty { n.app }, n.text)
        logger.log("notice: reading aloud")
        val ready = tts
        if (ready != null) {
            ready.speak(say, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "notice")
            return
        }
        var engine: android.speech.tts.TextToSpeech? = null
        engine = android.speech.tts.TextToSpeech(context) { status ->
            if (status == android.speech.tts.TextToSpeech.SUCCESS) {
                engine?.language = java.util.Locale.getDefault()
                engine?.speak(say, android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "notice")
            } else {
                logger.log("notice: no voice to read with ($status)")
            }
        }
        tts = engine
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

    // --- voice commands ---

    private var recognizer: android.speech.SpeechRecognizer? = null
    private var lastNotice: dev.caraalink.service.CarNotices.Notice? = null

    /**
     * The mic on the rail: says what to do ("abre Spotify", "navega a casa", "siguiente canción", "lee el mensaje")
     * and it happens on the car. Long press, or a phone without speech recognition: Gemini instead.
     */
    private fun listen() {
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(context)) return openAssistant()
        hear(ui.getString(R.string.car_voice_listening), ui.getString(R.string.car_voice_examples)) { command(it) }
    }

    /** Listens once, showing [title] and [hint] meanwhile, and hands over what was said. */
    private fun hear(title: String, hint: String, onText: (String) -> Unit) {
        logger.log("voice: listening")
        val r = recognizer ?: android.speech.SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        showCard(title, hint, R.drawable.ic_mic)
        r.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            override fun onPartialResults(partial: android.os.Bundle?) {
                heard(partial)?.let { cardText?.text = "“$it”" }
            }
            override fun onResults(results: android.os.Bundle?) {
                val said = heard(results)
                if (said == null) showCard(ui.getString(R.string.car_voice_missed), ui.getString(R.string.car_voice_examples), R.drawable.ic_mic, NOTICE_MS / 2)
                else onText(said)
            }
            override fun onError(error: Int) {
                logger.log("voice: error $error")
                showCard(ui.getString(R.string.car_voice_missed), ui.getString(R.string.car_voice_examples), R.drawable.ic_mic, NOTICE_MS / 2)
            }
        })
        runCatching {
            r.startListening(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault().toLanguageTag()))
        }.onFailure {
            logger.log("voice: can't listen ($it), Gemini instead")
            dropNotice()
            openAssistant()
        }
    }

    private fun heard(bundle: android.os.Bundle?) =
        bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    /** Does what was said. */
    private fun command(said: String) {
        val p = plain(said)
        logger.log("voice: \"$said\"")
        fun after(vararg starts: String) = starts.firstOrNull { p.startsWith("$it ") }?.let { p.removePrefix("$it ").trim() }
        val playing = runCatching { NowPlaying.current(context)?.playing }.getOrNull() == true
        fun media(button: NowPlaying.Button, done: Int) {
            NowPlaying.press(context, button)
            showCard(ui.getString(done), "“$said”", R.drawable.ic_mic, NOTICE_MS / 3)
            main.postDelayed({ refresh() }, 500)
        }
        val callee = after("llama a", "llamar a", "llamale a", "marca a", "marcale a", "call")
        val destination = after("navega a", "navegar a", "llevame a", "ir a", "vamos a", "como llego a", "navigate to", "take me to")
        val toOpen = after("abre", "abrir", "abreme", "inicia", "open", "pon", "ponme")
        when {
            Regex("\\b(siguiente|salta|next|skip)\\b").containsMatchIn(p) -> media(NowPlaying.Button.NEXT, R.string.car_voice_next)
            Regex("\\b(anterior|previous|regresa la cancion)\\b").containsMatchIn(p) -> media(NowPlaying.Button.PREVIOUS, R.string.car_voice_previous)
            Regex("\\b(pausa|pausar|deten|detener|para la musica|pause|stop)\\b").containsMatchIn(p) ->
                if (playing) media(NowPlaying.Button.PLAY_PAUSE, R.string.car_voice_paused) else dropNotice()
            Regex("^(reproduce|continua|play|resume|pon (la )?musica)\\b").containsMatchIn(p) ->
                if (!playing) media(NowPlaying.Button.PLAY_PAUSE, R.string.car_voice_playing) else dropNotice()
            callee != null && callee.isNotEmpty() -> call(callee, said)
            destination != null && destination.isNotEmpty() -> navigate(destination)
            Regex("\\b(responde|responder|contesta|contestar|reply)\\b").containsMatchIn(p) -> {
                val n = lastNotice?.takeIf { it.reply != null }
                if (n != null) replyByVoice(n)
                else showCard(ui.getString(R.string.car_voice_no_message), "“$said”", R.drawable.ic_mic, NOTICE_MS / 2)
            }
            Regex("\\b(lee|leer|leeme|read)\\b").containsMatchIn(p) -> {
                val n = lastNotice
                if (n != null) { dropNotice(); readAloud(n) }
                else showCard(ui.getString(R.string.car_voice_no_message), "“$said”", R.drawable.ic_mic, NOTICE_MS / 2)
            }
            else -> {
                val name = toOpen ?: p
                val all = CarApps.loadAll(context)
                val app = all.firstOrNull { plain(it.label) == name } ?: all.firstOrNull { plain(it.label).startsWith(name) }
                    ?: all.firstOrNull { name.length >= 3 && plain(it.label).contains(name) }
                    ?: all.firstOrNull { plain(it.label).length >= 3 && name.contains(plain(it.label)) }
                if (app != null) {
                    showCard(ui.getString(R.string.car_voice_opening, app.label), "“$said”", R.drawable.ic_mic, NOTICE_MS / 3)
                    openCounted(app)
                } else {
                    showCard(ui.getString(R.string.car_voice_unknown), "“$said” · " + ui.getString(R.string.car_voice_gemini_hint), R.drawable.ic_mic, NOTICE_MS)
                }
            }
        }
    }

    /** "Llama a …": the contact by that name, with a few seconds to cancel before it dials. */
    private fun call(who: String, said: String) {
        val needed = arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.CALL_PHONE)
        if (needed.any { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }) {
            logger.log("voice: asking for contacts and calls")
            // The question shows on the car screen itself: answer there, then say it again.
            val host = CarHostActivity.on(display.displayId)
            if (host != null) host.requestPermissions(needed, 7)
            showCard(ui.getString(R.string.car_call_permission), "“$said”", R.drawable.ic_mic, NOTICE_MS)
            return
        }
        val found = findContact(who)
        if (found == null) {
            showCard(ui.getString(R.string.car_call_not_found, who), "“$said”", R.drawable.ic_mic, NOTICE_MS / 2)
            return
        }
        val (name, number) = found
        logger.log("voice: calling a contact")
        val dial = Runnable {
            dropNotice()
            runCatching {
                // On the phone's screen: the car shows the call itself, over Bluetooth.
                val onPhone = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
                context.startActivity(Intent(Intent.ACTION_CALL, android.net.Uri.fromParts("tel", number, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), onPhone)
            }.onFailure { logger.log("voice: call failed: $it") }
        }
        showCard(
            ui.getString(R.string.car_call_calling, name), number, R.drawable.ic_mic, CALL_DELAY_MS + 1_000,
            actions = listOf(
                ui.getString(R.string.car_call_cancel) to { main.removeCallbacks(dial); dropNotice() },
                ui.getString(R.string.car_call_now) to { main.removeCallbacks(dial); dial.run() },
            ),
        )
        main.postDelayed(dial, CALL_DELAY_MS)
    }

    /** The best match for [spoken] among the phone's contacts with a number: (name, number). */
    private fun findContact(spoken: String): Pair<String, String>? {
        // "Llama a mi amor": the contact is "Amor".
        val want = plain(spoken).removePrefix("mi ").removePrefix("mis ").trim()
        val rows = mutableListOf<Triple<String, String, Boolean>>()
        runCatching {
            context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER,
                    android.provider.ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
                ),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val number = c.getString(1) ?: continue
                    rows += Triple(name, number, c.getInt(2) != 0)
                }
            }
        }.onFailure { logger.log("voice: contacts unreadable: $it") }
        // Exact name first, then a name that starts with it, then one with it as a whole word, then anywhere.
        fun score(name: String): Int {
            val n = plain(name).replace(Regex("[^\\p{L}\\p{N} ]"), "").trim()
            return when {
                n == want -> 4
                n.startsWith("$want ") || n.startsWith(want) -> 3
                n.split(' ').contains(want) -> 2
                want.length >= 3 && n.contains(want) -> 1
                else -> 0
            }
        }
        return rows.map { it to score(it.first) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Triple<String, String, Boolean>, Int>> { it.second }.thenByDescending { it.first.third })
            .firstOrNull()?.first?.let { it.first to it.second }
    }

    /** Navigation in Maps (or Waze), on the car. */
    private fun navigate(place: String) {
        val maps = CarApps.mapApp(context) ?: return showCard(ui.getString(R.string.car_voice_unknown), place, R.drawable.ic_mic, NOTICE_MS / 2)
        showCard(ui.getString(R.string.car_voice_navigating, place), maps.label, R.drawable.ic_mic, NOTICE_MS / 3)
        openCounted(maps)
        val uri = if (maps.packageName == "com.waze") "https://waze.com/ul?q=${android.net.Uri.encode(place)}&navigate=yes"
            else "google.navigation:q=${android.net.Uri.encode(place)}"
        // Maps is already on the car: the request goes to it there (and if it opens on the phone, the helper brings it over).
        main.postDelayed({
            onAssistant()
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri)).setPackage(maps.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { logger.log("voice: navigation failed: $it") }
        }, 600)
    }

    private var cardText: TextView? = null

    /** A short card where notices go: what the voice heard and did. */
    /** Dictate an answer to [n], see it, then send it (or say it again). */
    private fun replyByVoice(n: dev.caraalink.service.CarNotices.Notice) {
        val who = n.title.ifEmpty { n.app }
        hear(ui.getString(R.string.car_reply_dictate, who), n.text) { answer ->
            showCard(
                ui.getString(R.string.car_reply_confirm, who), "“$answer”", R.drawable.ic_mic, NOTICE_MS * 2,
                actions = listOf(
                    ui.getString(R.string.car_reply_again) to { replyByVoice(n) },
                    ui.getString(R.string.car_reply_send) to {
                        val sent = dev.caraalink.service.CarNotices.reply(context, n, answer)
                        logger.log("reply to ${n.packageName}: ${if (sent) "sent" else "failed"}")
                        showCard(ui.getString(if (sent) R.string.car_reply_sent else R.string.car_reply_failed), "“$answer”", R.drawable.ic_mic, NOTICE_MS / 3)
                    },
                ),
            )
        }
    }

    /** [actions]: buttons under the text, the last one stands out. */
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
            recognizer?.cancel()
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

    /** Over the apps area, at its top and centred: the map stays in sight below it. Its touches are ours. */
    private fun placeCard(card: View, ms: Long) {
        val pane = apps.layoutParams as FrameLayout.LayoutParams
        val w = minOf(dp(NOTICE_WIDTH), pane.width - dp(24))
        val left = pane.leftMargin + (pane.width - w) / 2
        root.addView(card, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = left; topMargin = callTop + dp(12) })
        nightShade.bringToFront()
        notice = card
        card.post {
            if (notice === card) onTouchHole(Rect(card.left, card.top, card.right, card.bottom))
        }
        main.postDelayed(dropNoticeLater, ms)
    }

    // --- voice assistant ---

    /** Opens the phone's assistant (Gemini); the app it opens comes to the car. */
    private fun openAssistant() {
        logger.log("rail: assistant")
        onAssistant()
        // Gemini's own app when it's there: the general "assist" request opened Google's search (Circle to Search).
        val tries = listOfNotNull(
            context.packageManager.getLaunchIntentForPackage(GEMINI),
            Intent(Intent.ACTION_VOICE_COMMAND),
            Intent(Intent.ACTION_ASSIST),
        )
        // On the phone's own screen: started from here it took over the whole car screen, with no way out.
        val onPhone = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
        val opened = tries.any { intent ->
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), onPhone); true }.getOrDefault(false)
        }
        if (!opened) logger.log("assistant: the phone has none to open")
    }

    private fun build(): FrameLayout {
        val root = FrameLayout(ui).apply { setBackgroundColor(BG) }
        apps = SurfaceView(ui)
        apps.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                CarSurfaceProvider.appsSurface = holder.surface
                appsReady = true
                val top = (apps.layoutParams as FrameLayout.LayoutParams).topMargin
                onAppsArea(Rect(railWidth, top, railWidth + w, top + h))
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
        shortcuts = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        rail.addView(shortcuts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f).apply { topMargin = dp(6) })
        // Only as many shortcuts as fit the rail's room (short car screens).
        shortcuts.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) v.post { fitShortcuts() }
        }
        rail.addView(iconButton(R.drawable.ic_mic) { listen() }.apply {
            setOnLongClickListener { openAssistant(); true }
        }, square(56).apply { bottomMargin = dp(10) })
        splitButton = iconButton(R.drawable.ic_split) {
            if (splitOn) {
                closeSplit()
            } else {
                logger.log("rail: split screen, pick an app")
                openDrawer(forSplit = true)
            }
        }.apply { visibility = View.GONE }
        rail.addView(splitButton, square(56).apply { bottomMargin = dp(10) })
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

    /** The bar between the panes: drag it to give one side more room; the panes follow when it's let go. */
    @SuppressLint("ClickableViewAccessibility")
    private fun divider(): FrameLayout {
        val bar = FrameLayout(ui).apply {
            setBackgroundColor(BG)
            visibility = View.GONE
        }
        bar.addView(View(ui).apply { background = round(MUTED, 3) },
            FrameLayout.LayoutParams(dp(6), dp(72), Gravity.CENTER))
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

    private fun openDrawer(forSplit: Boolean = false) {
        if (drawer != null) return
        pickingSplit = forSplit
        logger.log(if (forSplit) "app drawer opened for the split screen" else "app drawer opened")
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
        root.addView(page, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        nightShade.bringToFront()
        drawer = page
    }

    private val query = StringBuilder()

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
        setOnLongClickListener {
            if (CarApps.toggleRail(context, app.packageName)) {
                logger.log("rail edited: ${app.packageName}")
                mark()
                shownShortcuts = ""
                refreshShortcuts()
                hint?.text = ui.getString(R.string.car_rail_hint)
            } else {
                hint?.text = ui.getString(R.string.car_rail_full, CarApps.RAIL_MAX)
            }
            true
        }
        addView(ImageView(ui).apply { setImageDrawable(app.icon) }, square(64))
        addView(oneLine(label(app.label, 13f, TEXT)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        setOnClickListener {
            val forSplit = pickingSplit
            logger.log("drawer${if (forSplit) " (split)" else ""}: ${app.packageName}")
            closeDrawer()
            CarApps.noteOpened(context, app.packageName)
            if (forSplit) { splitTipSeen(); onOpenSplit(app) } else openMain(app)
        }
    }

    // --- live data ---

    private fun onLocation(fix: Location) {
        lastFix = SystemClock.elapsedRealtime()
        DashWeather.fix = fix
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
        if (CarApps.musicWhenLeft(context, RESUME_APP_MS)) {
            val now = runCatching { NowPlaying.current(context) }.getOrNull()
            if (now?.playing != true) {
                logger.log("connected again: music was playing when the car left, playing it")
                runCatching { NowPlaying.press(context, NowPlaying.Button.PLAY_PAUSE) }
            }
        }
    }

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
        if (CarApps.isRideApp(app)) main.postDelayed({ offerMusic() }, OFFER_MUSIC_DELAY_MS)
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
        val page = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(BG)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            isClickable = true
        }
        val head = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(label(ui.getString(R.string.car_split_music), 18f, TEXT, bold = true).apply { gravity = Gravity.START },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(roundButton("✕", CARD, TEXT, 20f) {
            logger.log("ride app: no music beside it")
            closeSplit()
        }, square(48))
        page.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val grid = LinearLayout(ui).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        choices.chunked(MUSIC_PER_ROW).forEach { row ->
            val line = LinearLayout(ui).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
            row.forEach { app ->
                val tile = LinearLayout(ui).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = round(CARD, 16)
                    setPadding(dp(10), dp(12), dp(10), dp(10))
                    isClickable = true
                    setOnClickListener {
                        logger.log("ride app: music beside it: ${app.packageName}")
                        dropMusicPicker()
                        CarApps.noteOpened(context, app.packageName)
                        onOpenSplit(app)
                    }
                }
                tile.addView(ImageView(ui).apply { setImageDrawable(app.icon) }, square(56))
                tile.addView(oneLine(label(app.label, 13f, TEXT)), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
                line.addView(tile, LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
            }
            grid.addView(line)
        }
        page.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) })
        root.addView(page, FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT))
        musicPicker = page
        follow(page, split)
        nightShade.bringToFront()
        page.post { musicPickerTouch() }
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

    private fun refresh() {
        if (!running) return
        refreshShortcuts()
        refreshNight()
        refreshCall()
        checkPhone()
        if (SystemClock.elapsedRealtime() - lastFix > STALE_MS) speed.text = "-- km/h"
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
        val wanted = if (CarApps.railPicked(context)) CarApps.rail(context) else buildList {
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
                        openCounted(app)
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
        for (i in 0 until shortcuts.childCount) shortcuts.getChildAt(i).visibility = if (i < slots) View.VISIBLE else View.GONE
    }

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
        const val DIVIDER = 24
        const val CORNER = 20
        const val MIN_RATIO = 0.3f
        const val SHORTCUTS = 6
        const val TICK_MS = 2_000L
        const val STALE_MS = 5_000L
        val BG = Color.parseColor("#FF0B0F16")
        const val PER_ROW = 8
        const val KEY_DEL = "\u0000del"
        const val NOTICE_MS = 10_000L
        const val RESUME_DELAY_MS = 3_000L
        const val RESUME_APP_MS = 2 * 60 * 60_000L
        const val HOT_C = 44f
        const val HOT_REPEAT_MS = 15 * 60_000L
        const val LOW_LEVEL = 15
        const val WARN_MS = 12_000L
        const val GEMINI = "com.google.android.apps.bard"
        const val CALL_DELAY_MS = 4_000L
        const val CALL_CARD_MS = 45_000L
        /** How much of the screen's height the car's call bar takes (from photos of the Emgrand's). */
        const val CALL_BAR_PERCENT = 20
        const val NOTICE_WIDTH = 560
        val CARD = Color.parseColor("#F21B2230")
        val TEXT = Color.parseColor("#F1F5F9")
        val MUTED = Color.parseColor("#A9B4C2")
        val ACCENT = Color.parseColor("#60A5FA")
        /** After the ride app opens, so the split comes once it's on screen. */
        const val OFFER_MUSIC_DELAY_MS = 1_500L
        const val MUSIC_PER_ROW = 3
        const val SPLIT_TIP_SEEN = "split_tip_seen"
        val AMBER = Color.parseColor("#FBBF24")
    }
}
