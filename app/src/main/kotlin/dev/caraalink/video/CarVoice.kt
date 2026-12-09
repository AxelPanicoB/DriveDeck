package dev.caraalink.video

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.Display
import dev.caraalink.R
import dev.caraalink.diagnostics.DiagnosticLogger
import dev.caraalink.service.CarNotices
import dev.caraalink.service.NowPlaying

/**
 * What the car screen's microphone and message buttons do, for both car
 * screens (the map home of car apps mode and the dashboard): voice commands,
 * reading a message aloud, answering it by voice, calling a contact.
 * The screen shows the cards through [Host].
 */
class CarVoice(
    private val context: Context,
    /** Strings in the car screen's language and size. */
    private val ui: Context,
    private val logger: DiagnosticLogger,
    private val host: Host,
) {
    interface Host {
        /** A short card: what the voice heard and did; [actions]: buttons under it, the last one stands out. */
        fun showCard(title: String, text: String, ms: Long = CARD_MS, actions: List<Pair<String, () -> Unit>> = emptyList())
        fun dropCard()
        /** Updates the card's text while the driver speaks. */
        fun hearing(text: String)
        fun openApp(app: CarApp)
        /** The song may have changed. */
        fun refresh()
        /** Contacts and calls aren't allowed yet: ask, on the car screen if it can. */
        fun askPermissions(needed: Array<String>)
        /** An app is about to open on the phone (assistant, navigation): car apps mode brings it over. */
        fun phoneLaunch() = Unit
    }

    private val main = Handler(Looper.getMainLooper())
    private var tts: android.speech.tts.TextToSpeech? = null
    private var recognizer: android.speech.SpeechRecognizer? = null

    /** The last message shown, for "lee el mensaje" and "responde". */
    var lastNotice: CarNotices.Notice? = null

    fun release() {
        tts?.shutdown()
        tts = null
        recognizer?.destroy()
        recognizer = null
    }

    /** Stops listening (the driver closed the card). */
    fun cancel() { recognizer?.cancel() }

    /** Reads the message out loud, through the car's speakers like the rest of the phone's sound. */
    fun readAloud(n: CarNotices.Notice) {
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

    /**
     * The microphone: says what to do ("abre Spotify", "navega a casa", "siguiente canción", "lee el mensaje")
     * and it happens. Long press, or a phone without speech recognition: Gemini instead.
     */
    fun listen() {
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(context)) return openAssistant()
        hear(ui.getString(R.string.car_voice_listening), ui.getString(R.string.car_voice_examples)) { command(it) }
    }

    /** Listens once, showing [title] and [hint] meanwhile, and hands over what was said. */
    private fun hear(title: String, hint: String, onText: (String) -> Unit) {
        logger.log("voice: listening")
        val r = recognizer ?: android.speech.SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        host.showCard(title, hint)
        r.setRecognitionListener(object : android.speech.RecognitionListener {
            override fun onReadyForSpeech(params: android.os.Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: android.os.Bundle?) = Unit
            override fun onPartialResults(partial: android.os.Bundle?) {
                heard(partial)?.let { host.hearing("“$it”") }
            }
            override fun onResults(results: android.os.Bundle?) {
                val said = heard(results)
                if (said == null) missed() else onText(said)
            }
            override fun onError(error: Int) {
                logger.log("voice: error $error")
                missed()
            }
        })
        runCatching {
            r.startListening(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault().toLanguageTag()))
        }.onFailure {
            logger.log("voice: can't listen ($it), Gemini instead")
            host.dropCard()
            openAssistant()
        }
    }

    private fun missed() = host.showCard(ui.getString(R.string.car_voice_missed), ui.getString(R.string.car_voice_examples), CARD_MS / 2)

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
            host.showCard(ui.getString(done), "“$said”", CARD_MS / 3)
            main.postDelayed({ host.refresh() }, 500)
        }
        val callee = after("llama a", "llamar a", "llamale a", "marca a", "marcale a", "call")
        val destination = after("navega a", "navegar a", "llevame a", "ir a", "vamos a", "como llego a", "navigate to", "take me to")
        val toOpen = after("abre", "abrir", "abreme", "inicia", "open", "pon", "ponme")
        when {
            Regex("\\b(siguiente|salta|next|skip)\\b").containsMatchIn(p) -> media(NowPlaying.Button.NEXT, R.string.car_voice_next)
            Regex("\\b(anterior|previous|regresa la cancion)\\b").containsMatchIn(p) -> media(NowPlaying.Button.PREVIOUS, R.string.car_voice_previous)
            Regex("\\b(pausa|pausar|deten|detener|para la musica|pause|stop)\\b").containsMatchIn(p) ->
                if (playing) media(NowPlaying.Button.PLAY_PAUSE, R.string.car_voice_paused) else host.dropCard()
            Regex("^(reproduce|continua|play|resume|pon (la )?musica)\\b").containsMatchIn(p) ->
                if (!playing) media(NowPlaying.Button.PLAY_PAUSE, R.string.car_voice_playing) else host.dropCard()
            callee != null && callee.isNotEmpty() -> call(callee, said)
            destination != null && destination.isNotEmpty() -> navigate(destination)
            Regex("\\b(responde|responder|contesta|contestar|reply)\\b").containsMatchIn(p) -> {
                val n = lastNotice?.takeIf { it.reply != null }
                if (n != null) replyByVoice(n)
                else host.showCard(ui.getString(R.string.car_voice_no_message), "“$said”", CARD_MS / 2)
            }
            Regex("\\b(lee|leer|leeme|read)\\b").containsMatchIn(p) -> {
                val n = lastNotice
                if (n != null) { host.dropCard(); readAloud(n) }
                else host.showCard(ui.getString(R.string.car_voice_no_message), "“$said”", CARD_MS / 2)
            }
            else -> {
                val name = toOpen ?: p
                val all = CarApps.allNow(context) ?: CarApps.loadAll(context)
                val app = all.firstOrNull { plain(it.label) == name } ?: all.firstOrNull { plain(it.label).startsWith(name) }
                    ?: all.firstOrNull { name.length >= 3 && plain(it.label).contains(name) }
                    ?: all.firstOrNull { plain(it.label).length >= 3 && name.contains(plain(it.label)) }
                if (app != null) {
                    host.showCard(ui.getString(R.string.car_voice_opening, app.label), "“$said”", CARD_MS / 3)
                    host.openApp(app)
                } else {
                    host.showCard(ui.getString(R.string.car_voice_unknown), "“$said” · " + ui.getString(R.string.car_voice_gemini_hint), CARD_MS)
                }
            }
        }
    }

    /** "Llama a …": the contact by that name, with a few seconds to cancel before it dials. */
    private fun call(who: String, said: String) {
        val needed = arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.CALL_PHONE)
        if (needed.any { context.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }) {
            logger.log("voice: asking for contacts and calls")
            host.askPermissions(needed)
            host.showCard(ui.getString(R.string.car_call_permission), "“$said”", CARD_MS)
            return
        }
        val found = findContact(who)
        if (found == null) {
            host.showCard(ui.getString(R.string.car_call_not_found, who), "“$said”", CARD_MS / 2)
            return
        }
        val (name, number) = found
        logger.log("voice: calling a contact")
        val dial = Runnable {
            host.dropCard()
            runCatching {
                // On the phone's screen: the car shows the call itself, over Bluetooth.
                context.startActivity(Intent(Intent.ACTION_CALL, android.net.Uri.fromParts("tel", number, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), onPhone())
            }.onFailure { logger.log("voice: call failed: $it") }
        }
        host.showCard(
            ui.getString(R.string.car_call_calling, name), number, CALL_DELAY_MS + 1_000,
            actions = listOf(
                ui.getString(R.string.car_call_cancel) to { main.removeCallbacks(dial); host.dropCard() },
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

    /** Navigation in Maps (or Waze). */
    private fun navigate(place: String) {
        val maps = CarApps.mapApp(context) ?: return host.showCard(ui.getString(R.string.car_voice_unknown), place, CARD_MS / 2)
        host.showCard(ui.getString(R.string.car_voice_navigating, place), maps.label, CARD_MS / 3)
        host.openApp(maps)
        val uri = if (maps.packageName == "com.waze") "https://waze.com/ul?q=${android.net.Uri.encode(place)}&navigate=yes"
            else "google.navigation:q=${android.net.Uri.encode(place)}"
        // Maps is already open: the request goes to it there (car apps mode brings it over if it opens on the phone).
        main.postDelayed({
            host.phoneLaunch()
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri)).setPackage(maps.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { logger.log("voice: navigation failed: $it") }
        }, 600)
    }

    /** Dictate an answer to [n], see it, then send it (or say it again). */
    fun replyByVoice(n: CarNotices.Notice) {
        val who = n.title.ifEmpty { n.app }
        hear(ui.getString(R.string.car_reply_dictate, who), n.text) { answer ->
            host.showCard(
                ui.getString(R.string.car_reply_confirm, who), "“$answer”", CARD_MS * 2,
                actions = listOf(
                    ui.getString(R.string.car_reply_again) to { replyByVoice(n) },
                    ui.getString(R.string.car_reply_send) to {
                        val sent = CarNotices.reply(context, n, answer)
                        logger.log("reply to ${n.packageName}: ${if (sent) "sent" else "failed"}")
                        host.showCard(ui.getString(if (sent) R.string.car_reply_sent else R.string.car_reply_failed), "“$answer”", CARD_MS / 3)
                    },
                ),
            )
        }
    }

    /** Opens the phone's assistant (Gemini); in car apps mode the app it opens comes to the car. */
    fun openAssistant() {
        logger.log("voice: assistant")
        host.phoneLaunch()
        // Gemini's own app when it's there: the general "assist" request opened Google's search (Circle to Search).
        val tries = listOfNotNull(
            context.packageManager.getLaunchIntentForPackage(GEMINI),
            Intent(Intent.ACTION_VOICE_COMMAND),
            Intent(Intent.ACTION_ASSIST),
        )
        // On the phone's own screen: started from the car it took over the whole car screen, with no way out.
        val opened = tries.any { intent ->
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), onPhone()); true }.getOrDefault(false)
        }
        if (!opened) logger.log("assistant: the phone has none to open")
    }

    companion object {
        const val CARD_MS = 10_000L
        const val CALL_DELAY_MS = 4_000L
        const val CALL_CARD_MS = 45_000L
        const val GEMINI = "com.google.android.apps.bard"

        fun onPhone(): android.os.Bundle = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()

        /** Lower case without accents, for matching what was said. */
        fun plain(text: String) = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").trim()
    }
}
