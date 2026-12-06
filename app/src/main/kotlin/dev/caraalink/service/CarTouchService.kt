package dev.caraalink.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import dev.caraalink.diagnostics.DiagnosticLogger

/**
 * Car apps mode on phones that refuse the helper's touches (Xiaomi without "USB debugging (Security
 * settings)"): the helper still works out where each car touch goes, and this service plays it on that
 * display as an accessibility gesture, which needs no INJECT_EVENTS. It watches nothing and reads no screen.
 *
 * Gestures are played, not injected: each finger is a stroke continued piece by piece while it moves,
 * one piece at a time (the next waits for the last to finish, with the moves in between joined up).
 */
class CarTouchService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private val logger by lazy { DiagnosticLogger(this, "car-touch") }

    /** The gesture in progress: its display, and each finger's open stroke and where it got to. */
    private var displayId = -1
    private val strokes = LinkedHashMap<Int, GestureDescription.StrokeDescription>()
    private val at = HashMap<Int, Pair<Float, Float>>()
    /** Where each finger has moved since the last piece went out. */
    private val pending = LinkedHashMap<Int, MutableList<Pair<Float, Float>>>()
    /** Fingers lifted while others stay down (pinch): their strokes end with the next piece. */
    private val lifting = HashSet<Int>()
    /** Fingers held still whose last piece moved a hair right (the next goes back left). */
    private val nudged = HashSet<Int>()
    /** This gesture so far, for one log line at its end: pieces sent, most fingers, pieces Android dropped. */
    private var pieces = 0
    private var mostFingers = 0
    private var dropped = 0
    private var gesturesLogged = 0
    private var playing = false
    private var ending = false
    private var lastSent = 0L
    /** Bumped by every new gesture, so a callback from the one before it is ignored. */
    private var gen = 0

    override fun onServiceConnected() {
        instance = this
        logger.log("on")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    /** One car touch event, already in [display]'s own coordinates. Any thread. */
    fun touch(display: Int, action: Int, ids: IntArray, xs0: FloatArray, ys0: FloatArray) = main.post {
        // A finger that slides out of its pane (split screen, the apps area) goes below 0 there, and Android
        // throws on a gesture with negative coordinates: keep it on the edge instead.
        val xs = FloatArray(xs0.size) { xs0[it].coerceAtLeast(0f) }
        val ys = FloatArray(ys0.size) { ys0[it].coerceAtLeast(0f) }
        try {
            play(display, action, ids, xs, ys)
        } catch (e: RuntimeException) {
            // A bad gesture must never take DriveDeck down: after a crash Android leaves this service off.
            if (failures++ < CANCELS_LOGGED) logger.log("gesture failed: ${e.javaClass.simpleName}: ${e.message}")
            reset()
        }
    }

    private var failures = 0

    private fun play(display: Int, action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) {
        when (action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_DOWN -> {
                reset()
                displayId = display
                for (i in ids.indices) pending[ids[i]] = mutableListOf(xs[i] to ys[i])
                pump()
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_UP -> {
                if (displayId < 0) return
                for (i in ids.indices) pending.getOrPut(ids[i]) { mutableListOf() }.add(xs[i] to ys[i])
                if (action and MotionEvent.ACTION_MASK == MotionEvent.ACTION_POINTER_UP) {
                    val index = (action and MotionEvent.ACTION_POINTER_INDEX_MASK) shr MotionEvent.ACTION_POINTER_INDEX_SHIFT
                    ids.getOrNull(index)?.let { lifting += it }
                }
                pump()
            }
            MotionEvent.ACTION_UP -> {
                if (displayId < 0) return
                for (i in ids.indices) pending.getOrPut(ids[i]) { mutableListOf() }.add(xs[i] to ys[i])
                ending = true
                pump()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
    }

    /** Car Back while a phone app is on the car screen. */
    fun back() = main.post { performGlobalAction(GLOBAL_ACTION_BACK) }

    private fun reset() {
        if (pieces > 0 && gesturesLogged++ < GESTURES_LOGGED) {
            logger.log("gesture on display $displayId: $pieces pieces, $mostFingers finger(s), $dropped dropped")
        }
        pieces = 0; mostFingers = 0; dropped = 0
        strokes.clear(); at.clear(); pending.clear(); lifting.clear(); nudged.clear()
        playing = false; ending = false; displayId = -1
        gen++
    }

    /** Sends the next piece of the gesture, unless one is still playing. */
    private fun pump() {
        if (playing || displayId < 0) return
        if (pending.values.all { it.isEmpty() } && !ending) return
        val builder = GestureDescription.Builder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) builder.setDisplayId(displayId)
        val now = SystemClock.uptimeMillis()
        // Each piece lasts about as long as the car took to send it, so a drag keeps its speed.
        val ms = (now - lastSent).coerceIn(MIN_PIECE_MS, MAX_PIECE_MS)
        val fingers = (strokes.keys + pending.keys).distinct().take(MAX_FINGERS)
        // What this piece does to the fingers, for the log if Android drops it: c continued, n new, e ending.
        val shape = fingers.joinToString("") { id ->
            (if (strokes[id] != null) "c" else "n") + (if (ending || id in lifting) "e" else "")
        }
        val next = LinkedHashMap<Int, GestureDescription.StrokeDescription>()
        for (id in fingers) {
            val moves = pending[id].orEmpty()
            val start = at[id] ?: moves.firstOrNull() ?: continue
            val path = Path().apply { moveTo(start.first, start.second) }
            moves.forEach { (x, y) -> path.lineTo(x, y) }
            var end = moves.lastOrNull() ?: start
            // A finger held still still needs a path with some length; nudge it back and forth a hair.
            // The next piece must start exactly where this one ended, or Android drops the whole gesture.
            if (moves.isEmpty() || moves.all { it == start }) {
                val dx = if (nudged.remove(id)) -NUDGE else NUDGE.also { nudged += id }
                val x = start.first + dx
                // Never off the left edge: Android refuses a path with negative coordinates.
                end = (if (x < 0f) start.first + NUDGE else x) to start.second
                path.lineTo(end.first, end.second)
            }
            val more = !ending && id !in lifting
            val previous = strokes[id]
            val stroke = if (previous != null) previous.continueStroke(path, 0, ms, more)
            else GestureDescription.StrokeDescription(path, 0, ms, more)
            builder.addStroke(stroke)
            if (more) next[id] = stroke else at.remove(id)
            if (more) at[id] = end
        }
        pending.clear()
        lifting.clear()
        strokes.clear(); strokes.putAll(next)
        lastSent = now
        playing = true
        pieces++
        mostFingers = maxOf(mostFingers, fingers.size)
        val last = ending || next.isEmpty()
        val mine = gen
        val sent = runCatching {
            dispatchGesture(builder.build(), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { main.post { done(mine, last) } }
                override fun onCancelled(g: GestureDescription?) {
                    main.post {
                        if (mine == gen) {
                            dropped++
                            if (dropsLogged++ < DROPS_LOGGED) logger.log("dropped piece $pieces [$shape] after ${ms}ms")
                            // Its fingers are up now: the next piece puts them down again rather than continue.
                            strokes.clear()
                        }
                        done(mine, last)
                    }
                }
            }, null)
        }.getOrElse { logger.log("gesture refused: ${it.javaClass.simpleName}"); false }
        if (!sent) {
            if (refusals++ < CANCELS_LOGGED) logger.log("gesture not sent on display $displayId")
            reset()
        }
    }

    private var refusals = 0
    private var dropsLogged = 0

    private fun done(of: Int, wasLast: Boolean) {
        if (of != gen) return
        playing = false
        try {
            if (wasLast) reset() else pump()
        } catch (e: RuntimeException) {
            if (failures++ < CANCELS_LOGGED) logger.log("gesture failed: ${e.javaClass.simpleName}: ${e.message}")
            reset()
        }
    }

    companion object {
        @Volatile var instance: CarTouchService? = null
            private set

        private const val MIN_PIECE_MS = 8L
        private const val MAX_PIECE_MS = 60L
        private const val MAX_FINGERS = 2
        private const val CANCELS_LOGGED = 5
        private const val GESTURES_LOGGED = 60
        private const val DROPS_LOGGED = 30
        private const val NUDGE = 0.01f

        /** Gestures on a display other than the phone's own need Android 11. */
        val supported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        /** Whether the driver turned DriveDeck on in Accessibility (the service may still be connecting). */
        fun enabled(context: Context): Boolean {
            val on = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val me = "${context.packageName}/${CarTouchService::class.java.name}"
            return on.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }
}
