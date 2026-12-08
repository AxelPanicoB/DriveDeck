package dev.caraalink.shell

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import dev.caraalink.video.CarVideoEncoder
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.lang.reflect.Method
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch

/**
 * The car display helper. DriveDeck starts it once per phone boot through
 * Wireless debugging, so it runs as the `shell` user (like `adb shell`), and
 * it keeps running without Wi-Fi until the phone restarts.
 *
 * As shell it may do what a normal app may not: make a trusted car-sized
 * display that other apps (Maps, YouTube...) can open on, and pass the car's
 * touches to them. It encodes that display to H.264 itself and sends the
 * stream to DriveDeck, which forwards it to the car as before.
 *
 * Only DriveDeck can talk to it: it listens on 127.0.0.1 and wants the token
 * DriveDeck gave it at start (in its environment, which other apps can't read).
 */
object CarShellServer {

    private lateinit var token: String
    private lateinit var main: Handler
    private lateinit var displays: DisplayManager

    private var display: VirtualDisplay? = null
    /** Phone apps open on this second display; DriveDeck draws it on the car screen next to its rail. */
    private var appsDisplay: VirtualDisplay? = null
    /** Where the apps display sits on the car screen; null while DriveDeck shows something else. */
    @Volatile private var appsArea: android.graphics.Rect? = null
    /** Split screen: a second apps display next to the first, and where it sits; null while the split is closed. */
    private var splitDisplay: VirtualDisplay? = null
    @Volatile private var splitArea: android.graphics.Rect? = null
    /** The pane touched last (true: the split one), which gets Back. */
    @Volatile private var splitFocused = false
    /** False while DriveDeck covers the apps area (its app drawer): touches there are for DriveDeck then. */
    @Volatile private var appsTouch = true
    /** Our notice over the apps area: its touches go to our screen, not the app under it. */
    @Volatile private var touchHole: android.graphics.Rect? = null
    /** Until when an app the assistant opens on the phone moves to the car. */
    @Volatile private var followUntil = 0L
    private var carDpi = 160
    private var encoder: CarVideoEncoder? = null
    @Volatile private var out: DataOutputStream? = null
    private var releaseDisplay: Runnable? = null

    @JvmStatic
    fun main(args: Array<String>) {
        // A crash goes to Android's log, which DriveDeck can't read: print it to our own file too (CarShell.LOG_FILE).
        val androids = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            System.err.println("helper crashed (Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL}):")
            e.printStackTrace()
            System.err.flush()
            androids?.uncaughtException(t, e)
        }
        token = System.getenv("AAB_TOKEN") ?: return
        val apk = System.getenv("CLASSPATH") ?: ""
        Looper.prepareMainLooper()
        main = Handler(Looper.myLooper()!!)
        displays = displayManager()
        val server = try {
            ServerSocket(CarShell.PORT, 1, InetAddress.getByName("127.0.0.1"))
        } catch (e: Exception) {
            System.err.println("port busy: $e")
            return
        }
        runCatching { File(CarShell.PID_FILE).writeText(android.os.Process.myPid().toString()) }
        // In the background: on slow phones these take seconds, and DriveDeck gives up waiting for our answer.
        Thread({
            // Lets DriveDeck float the Home/Back pill over phone apps on the car display.
            say("appops", "set", dev.caraalink.BuildConfig.APPLICATION_ID, "SYSTEM_ALERT_WINDOW", "allow")
            // Lets DriveDeck turn Wireless debugging on by itself after a phone restart, to start us again.
            say("pm", "grant", dev.caraalink.BuildConfig.APPLICATION_ID, "android.permission.WRITE_SECURE_SETTINGS")
        }, "car-shell-grants").start()
        // Floating windows we turned off for a car that left while we weren't running: give them back.
        apps.execute { restorePip() }
        apps.execute { allowAutostart() }
        Thread({ acceptLoop(server, apk) }, "car-shell-accept").start()
        // A car that never asks for the accessory gets the USB reset, like replugging the cable.
        UsbKick.busy = { out != null }
        UsbKick.start()
        Looper.loop()
    }

    /** Runs [cmd]; if it fails, what it said goes to our log file (CarShell.LOG_FILE), for the logs drivers send. */
    private fun say(vararg cmd: String) = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val said = p.inputStream.bufferedReader().readText().trim()
        val code = p.waitFor()
        if (code != 0 || said.isNotEmpty()) System.err.println("${cmd.take(2).joinToString(" ")}: exit $code ${said.take(500)}")
    }.onFailure { System.err.println("${cmd.first()}: $it") }

    private fun acceptLoop(server: ServerSocket, apk: String) {
        while (true) {
            val socket = try { server.accept() } catch (_: Exception) { continue }
            Thread({
                var output: DataOutputStream? = null
                try {
                    serve(socket, apk) { output = it }
                } catch (_: Exception) {
                } finally {
                    runCatching { socket.close() }
                    // Only the connection showing video stops it; a status check leaves the car alone.
                    if (output != null && out === output) {
                        out = null
                        onMain { stopVideo() }
                    }
                }
            }, "car-shell-client").start()
        }
    }

    private fun serve(socket: Socket, apk: String, onVideo: (DataOutputStream) -> Unit) {
        socket.tcpNoDelay = true
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
        socket.soTimeout = 5_000
        if (input.readUTF() != token) return
        socket.soTimeout = 0
        synchronized(output) {
            output.writeInt(CarShell.PROTOCOL)
            output.writeUTF(apk)
            output.flush()
        }
        while (true) {
            when (input.readByte().toInt()) {
                CarShell.OP_START -> {
                    val w = input.readInt(); val h = input.readInt(); val dpi = input.readInt()
                    val fps = input.readInt(); val bitRate = input.readInt(); val capFps = input.readBoolean()
                    out = output
                    relay = false
                    onVideo(output)
                    onMain { startVideo(w, h, dpi, fps, bitRate, capFps) }
                }
                CarShell.OP_KEYFRAME -> encoder?.requestKeyFrame()
                CarShell.OP_TOUCH -> {
                    val action = input.readInt(); val x = input.readFloat(); val y = input.readFloat()
                    touch(action, intArrayOf(0), floatArrayOf(x), floatArrayOf(y))
                }
                CarShell.OP_TOUCH_FINGERS -> {
                    val action = input.readInt()
                    val n = input.readUnsignedByte()
                    val ids = IntArray(n); val xs = FloatArray(n); val ys = FloatArray(n)
                    for (i in 0 until n) { ids[i] = input.readInt(); xs[i] = input.readFloat(); ys[i] = input.readFloat() }
                    if (n > 0) touch(action, ids, xs, ys)
                }
                CarShell.OP_KEY -> key(input.readInt())
                CarShell.OP_LAUNCH -> launch(input.readUTF())
                CarShell.OP_LAUNCH_AT -> {
                    val component = input.readUTF()
                    launch(component, IntArray(4) { input.readInt() })
                }
                CarShell.OP_CLEAR_APPS -> clearApps()
                CarShell.OP_APPS_TOUCH -> appsTouch = input.readBoolean()
                CarShell.OP_APPS_AREA -> {
                    val x = input.readInt(); val y = input.readInt(); val w = input.readInt(); val h = input.readInt()
                    onMain { setAppsArea(x, y, w, h) }
                }
                CarShell.OP_SPLIT_AREA -> {
                    val x = input.readInt(); val y = input.readInt(); val w = input.readInt(); val h = input.readInt()
                    onMain { setSplitArea(x, y, w, h) }
                }
                CarShell.OP_LAUNCH_SPLIT -> launchSplit(input.readUTF())
                CarShell.OP_TOUCH_HOLE -> {
                    val x = input.readInt(); val y = input.readInt(); val w = input.readInt(); val h = input.readInt()
                    touchHole = if (w > 0 && h > 0) android.graphics.Rect(x, y, x + w, y + h) else null
                }
                CarShell.OP_FOLLOW_PHONE -> followPhone()
                CarShell.OP_RELAY_TOUCH -> relay = input.readBoolean()
                CarShell.OP_USB_KICK -> UsbKick.enabled = input.readBoolean()
                CarShell.OP_CHECK_TOUCH -> {
                    // A lone CANCEL on the phone's own screen: nothing is touching it, so nothing acts on it.
                    val ok = canInject(android.view.Display.DEFAULT_DISPLAY)
                    synchronized(output) { output.writeByte(CarShell.MSG_TOUCH_CHECK); output.writeBoolean(ok); output.flush() }
                }
                CarShell.OP_STOP -> onMain { stopVideo() }
                CarShell.OP_RESTART -> restart(input.readUTF())
                CarShell.OP_PING -> synchronized(output) { output.writeByte(CarShell.MSG_PONG); output.flush() }
                else -> return
            }
        }
    }

    // --- display and video (main thread) ---

    private fun startVideo(w: Int, h: Int, dpi: Int, fps: Int, bitRate: Int, capFps: Boolean) {
        carDpi = dpi
        releaseDisplay?.let { main.removeCallbacks(it) }
        encoder?.release()
        val enc = CarVideoEncoder(w, h, fps, bitRate, ::onFrame, ::log, capFps)
        try {
            enc.start()
        } catch (e: Exception) {
            log("encoder start failed: $e")
            send { it.writeByte(CarShell.MSG_DISPLAY); it.writeInt(-1) }
            return
        }
        encoder = enc
        val existing = display
        val vd = if (existing != null) {
            existing.resize(w, h, dpi)
            existing.surface = enc.inputSurface
            existing
        } else {
            createDisplay(DISPLAY_NAME, w, h, dpi, enc.inputSurface)
        }
        display = vd
        vd?.display?.displayId?.let { if (!canInject(it)) send { o -> o.writeByte(CarShell.MSG_LOG); o.writeUTF(CarShell.INPUT_BLOCKED) } }
        send { it.writeByte(CarShell.MSG_DISPLAY); it.writeInt(vd?.display?.displayId ?: -1) }
    }

    private fun createDisplay(name: String, w: Int, h: Int, dpi: Int, surface: android.view.Surface): VirtualDisplay? {
        val trusted = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS
        return try {
            displays.createVirtualDisplay(name, w, h, dpi, surface, trusted)
        } catch (e: Exception) {
            log("trusted display refused, using a plain one: $e")
            runCatching {
                displays.createVirtualDisplay(name, w, h, dpi, surface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH)
            }.getOrNull()
        }
    }

    /** The car left: stop encoding now, and give the open apps back to the phone if it doesn't return soon. */
    private fun stopVideo() {
        audioNote("the car left")
        shown = null
        encoder?.release()
        encoder = null
        appsArea = null
        appsDisplay?.surface = null
        splitArea = null
        splitDisplay?.surface = null
        val vd = display ?: return
        vd.surface = null
        releaseDisplay?.let { main.removeCallbacks(it) }
        releaseDisplay = Runnable {
            if (out == null && display === vd) {
                // App windows would land on the phone's screen as small floating windows: close them
                // (their apps keep running). Without DESTROY_CONTENT_ON_REMOVAL the rest moves to the phone.
                val id = vd.display.displayId
                apps.execute {
                    tasks(id).filter { it.freeform }.forEach { run(listOf("am", "stack", "remove", it.id)) }
                    restorePip()
                    main.post {
                        if (out == null && display === vd) {
                            vd.release()
                            display = null
                            appsDisplay?.release()
                            appsDisplay = null
                            splitDisplay?.release()
                            splitDisplay = null
                            phoneLayout.clear()
                        }
                    }
                }
            }
        }.also { main.postDelayed(it, KEEP_DISPLAY_MS) }
    }

    private fun onFrame(data: ByteArray, isConfig: Boolean, isKey: Boolean) {
        send {
            it.writeByte(CarShell.MSG_FRAME)
            it.writeByte((if (isConfig) 1 else 0) or (if (isKey) 2 else 0))
            it.writeInt(data.size)
            it.write(data)
        }
    }

    private fun log(message: String) = send { it.writeByte(CarShell.MSG_LOG); it.writeUTF(message.take(1000)) }

    private fun send(write: (DataOutputStream) -> Unit) {
        val o = out ?: return
        try {
            synchronized(o) {
                write(o)
                o.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun onMain(block: () -> Unit) {
        val done = CountDownLatch(1)
        main.post { try { block() } finally { done.countDown() } }
        done.await()
    }

    // --- input ---

    private var downTime = 0L
    /** The phone refuses our touches: the app plays them through its accessibility service instead. */
    @Volatile private var relay = false
    /** Where the current gesture goes: display id and the offset to its own coordinates, fixed at touch down. */
    private var touchTarget: Triple<Int, Float, Float>? = null

    /** One touch event with every finger down ([ids], car coordinates); the first finger picks the window. */
    private fun touch(action: Int, ids: IntArray, carXs: FloatArray, carYs: FloatArray) {
        val now = SystemClock.uptimeMillis()
        val carX = carXs[0]
        val carY = carYs[0]
        if (action == MotionEvent.ACTION_DOWN) {
            downTime = now
            val area = appsArea
            val apps = appsDisplay?.display?.displayId
            val split = splitArea
            val splitId = splitDisplay?.display?.displayId
            val hole = touchHole
            touchTarget = if (hole != null && hole.contains(carX.toInt(), carY.toInt())) {
                display?.display?.displayId?.let { Triple(it, 0f, 0f) }
            } else if (appsTouch && split != null && splitId != null && split.contains(carX.toInt(), carY.toInt())) {
                splitFocused = true
                Triple(splitId, split.left.toFloat(), split.top.toFloat())
            } else if (appsTouch && area != null && apps != null && area.contains(carX.toInt(), carY.toInt())) {
                splitFocused = false
                Triple(apps, area.left.toFloat(), area.top.toFloat())
            } else {
                display?.display?.displayId?.let { Triple(it, 0f, 0f) }
            }
        }
        val (id, dx, dy) = touchTarget ?: return
        val n = ids.size
        if (relay) {
            send {
                it.writeByte(CarShell.MSG_TOUCH); it.writeInt(id); it.writeInt(action); it.writeByte(n)
                for (i in 0 until n) { it.writeInt(ids[i]); it.writeFloat(carXs[i] - dx); it.writeFloat(carYs[i] - dy) }
            }
            return
        }
        val props = Array(n) { i -> MotionEvent.PointerProperties().apply { this.id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(n) { i ->
            MotionEvent.PointerCoords().apply {
                this.x = carXs[i] - dx; this.y = carYs[i] - dy
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
                size = 1f
            }
        }
        val event = MotionEvent.obtain(downTime, now, action, n, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        inject(event, id)
        event.recycle()
    }

    private fun key(code: Int) {
        if (relay) return send { it.writeByte(CarShell.MSG_KEY); it.writeInt(code) }
        // Back and the like are for the phone app on screen, if one is.
        val split = if (splitFocused && splitArea != null) splitDisplay?.display?.displayId else null
        val id = split ?: (if (appsArea != null) appsDisplay?.display?.displayId else null) ?: display?.display?.displayId ?: return
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(now, now, action, code, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD)
            inject(event, id)
        }
    }

    private val injector: Pair<Any, Method>? by lazy {
        runCatching {
            val c = Class.forName("android.hardware.input.InputManagerGlobal")
            c.getMethod("getInstance").invoke(null)!! to c.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }.recoverCatching {
            val c = android.hardware.input.InputManager::class.java
            c.getDeclaredMethod("getInstance").invoke(null)!! to c.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }.getOrNull()
    }

    private val setDisplayId: Method? by lazy {
        runCatching { InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType) }.getOrNull()
    }

    /**
     * Whether the phone takes our touches: a lone CANCEL on our own new display, which nothing acts on.
     * Xiaomi refuses every injected touch until "USB debugging (Security settings)" is on; a car screen
     * that can't be touched is worse than the normal one, so the app falls back when this says no.
     */
    private fun canInject(displayId: Int): Boolean {
        val (manager, method) = injector ?: return false
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
        return try {
            setDisplayId?.invoke(event, displayId)
            method.invoke(manager, event, 0)
            true
        } catch (e: Exception) {
            val cause = e.cause ?: e
            log("touch check: $cause")
            cause !is SecurityException
        } finally {
            event.recycle()
        }
    }

    private fun inject(event: InputEvent, displayId: Int) {
        val (manager, method) = injector ?: return log("no input injector on this phone")
        try {
            setDisplayId?.invoke(event, displayId)
            method.invoke(manager, event, 0) // INJECT_INPUT_EVENT_MODE_ASYNC
        } catch (e: Exception) {
            log("input refused (Xiaomi: turn on USB debugging (Security settings)): ${e.cause ?: e}")
        }
    }

    // --- apps ---

    /** One at a time, in order: a launch and the resize after it shouldn't cross the next launch. */
    private val apps = java.util.concurrent.Executors.newSingleThreadExecutor()
    /** Bumped on every launch, so a newer one cuts short the checks on the window before it. */
    private val launches = java.util.concurrent.atomic.AtomicInteger()
    /** Apps already allowed to follow the car screen's orientation. */
    private val landscapeOk = mutableSetOf<String>()

    /** Opens [component] on the car display; with [bounds] (l, t, r, b) as a window there instead of full screen. */
    private fun launch(component: String, bounds: IntArray? = null) {
        val car = display?.display?.displayId ?: return
        // Phone apps go on the apps display while DriveDeck shows it; DriveDeck's own screens stay on the car display.
        val ours = component.startsWith(dev.caraalink.BuildConfig.APPLICATION_ID + "/")
        val id = (if (!ours && appsArea != null) appsDisplay?.display?.displayId else null) ?: car
        if (id != car) splitFocused = false
        val mine = launches.incrementAndGet()
        // Our own screen (no bounds) takes over: stop keeping an app window in place.
        shown = if (bounds != null) Shown(id, component, bounds, mine) else null
        apps.execute { open(id, component, bounds) { launches.get() != mine } }
        startWatch()
    }

    /** Split screen: opens [component] full screen on the second apps display. */
    private fun launchSplit(component: String) {
        val id = splitDisplay?.display?.displayId ?: return log("split: no second display for $component")
        splitFocused = true
        apps.execute { open(id, component, null) { false } }
        startWatch()
        audioNote("split: ${component.substringBefore('/')} opened")
    }

    /**
     * Drivers hear the music stop or skip for a moment when the split screen opens or the car leaves. Nothing
     * in DriveDeck asks for the audio, so a few seconds later write down who did: the phone's own record of
     * audio focus and of players starting and pausing (app names and times, nothing else).
     */
    private fun audioNote(why: String) {
        Thread({
            Thread.sleep(AUDIO_NOTE_DELAY_MS)
            val since = System.currentTimeMillis() - AUDIO_NOTE_DELAY_MS - AUDIO_NOTE_BEFORE_MS
            val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
            val lines = run(listOf("dumpsys", "audio")).lineSequence()
                .map { it.trim() }
                .filter { AUDIO_EVENT.containsMatchIn(it) }
                // Event lines start "12-07 18:20:01:123": keep the ones around what just happened.
                .filter { line -> (runCatching { stamp.parse("$year-" + line.take(14))?.time }.getOrNull() ?: 0L) >= since }
                .map { it.replace(AUDIO_NOISE, "").take(220) }
                .toList()
                .takeLast(AUDIO_NOTE_LINES)
            log("audio after $why: " + if (lines.isEmpty()) "no focus changes" else lines.joinToString(" | "))
        }, "audio-note").apply { isDaemon = true }.start()
    }

    /** The app window that should be on the car screen right now, and where. */
    private class Shown(val displayId: Int, val component: String, val bounds: IntArray, val launch: Int)
    @Volatile private var shown: Shown? = null
    @Volatile private var watching = false
    private val checkQueued = java.util.concurrent.atomic.AtomicBoolean()

    /**
     * Keeps the app window where it belongs: HyperOS minimizes or moves windows on its own
     * (opening Recents on the phone, for one), so every couple of seconds put it back.
     */
    private fun startWatch() {
        if (watching) return
        watching = true
        Thread({
            while (true) {
                Thread.sleep(WATCH_MS)
                val panes = appsDisplay != null || splitDisplay != null || display != null
                if ((shown != null || panes) && checkQueued.compareAndSet(false, true)) {
                    apps.execute {
                        try {
                            if (panes) callToPhone()
                            if (panes) navToCar()
                            check()
                        } finally { checkQueued.set(false) }
                    }
                }
            }
        }, "car-apps-watch").apply { isDaemon = true }.start()
    }

    /**
     * A call's in-call screen opens wherever the phone app last was, so with the phone app on the car it showed
     * up there (dark, over the app the driver had open). The car already shows the call over Bluetooth:
     * send that screen back to the phone.
     */
    private fun callToPhone() {
        // The assistant (Google, Gemini) belongs on the phone too: on the car screen it covered everything.
        display?.display?.displayId?.let { car ->
            tasks(car).filter { t -> t.packages.any { it in ASSISTANTS } }.forEach { t ->
                val moved = run(listOf("am", "display", "move-stack", t.id, "0"))
                log("assistant sent back to the phone: ${moved.ifEmpty { "ok" }}")
            }
        }
        val panes = listOfNotNull(appsDisplay?.display?.displayId, splitDisplay?.display?.displayId)
        for (id in panes) {
            tasks(id).filter { t -> t.activities.any { IN_CALL.containsMatchIn(it) } }.forEach { t ->
                val moved = run(listOf("am", "display", "move-stack", t.id, "0"))
                log("call screen sent to the phone: ${moved.ifEmpty { "ok" }}")
            }
        }
    }

    /**
     * Driver apps (DiDi, Uber, InDrive) and WhatsApp locations hand the route to Maps or Waze, which then
     * opened on the phone's screen (or pulled the car's Maps over to it). The route belongs on the car.
     */
    private fun navToCar() {
        val target = appsDisplay?.display?.displayId ?: return
        val top = tasks(0).firstOrNull() ?: return
        if (!top.visible || top.packages.none { it in NAV_APPS }) return
        if (top.activities.any { IN_CALL.containsMatchIn(it) }) return
        noPip(top.packages.first { it in NAV_APPS })
        val moved = run(listOf("am", "display", "move-stack", top.id, target.toString()))
        log("${top.packages.first()} opened on the phone: sent to the car ${moved.ifEmpty { "ok" }}")
    }

    private fun check() {
        val want = shown ?: return
        if (launches.get() != want.launch || display?.display?.displayId != want.displayId) return
        val pkg = want.component.substringBefore('/')
        val task = tasks(want.displayId).firstOrNull { pkg in it.packages }
        val asked = asked(want.bounds).joinToString(",")
        when {
            task == null || !task.visible || !task.freeform -> {
                log("$pkg left its place (${if (task == null) "gone" else "hidden"}), opening it again")
                open(want.displayId, want.component, want.bounds) { launches.get() != want.launch || shown !== want }
            }
            task.bounds != asked -> {
                log("$pkg moved to ${task.bounds}, putting it back")
                place(want.displayId, pkg, want.bounds) { launches.get() != want.launch || shown !== want }?.let { stuck ->
                    run(listOf("am", "stack", "remove", stuck))
                    open(want.displayId, want.component, want.bounds, retry = false) { launches.get() != want.launch || shown !== want }
                }
            }
        }
    }

    /** The bounds to ask for so the window fills [bounds]: HyperOS draws freeform windows at 70 %, from their top-left corner. */
    private fun asked(bounds: IntArray): List<Int> {
        val scale = if (Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) XIAOMI_FREEFORM_SCALE else 1f
        val (l, t, r, b) = bounds.toList()
        return listOf(l, t, l + ((r - l) / scale).toInt(), t + ((b - t) / scale).toInt())
    }

    private fun open(displayId: Int, component: String, bounds: IntArray?, retry: Boolean = true, superseded: () -> Boolean) {
        // No floating windows left behind: HyperOS shrinks them to mini windows over whatever comes next.
        val pkg = component.substringBefore('/')
        // Phone-only portrait apps (Uber, DiDi...) would sit in a narrow strip: let them take the car's landscape shape.
        if (pkg != dev.caraalink.BuildConfig.APPLICATION_ID && landscapeOk.add(pkg)) fillCar(pkg)
        fitDensity(displayId, pkg)
        tasks(displayId).filter { it.freeform && pkg !in it.packages }.forEach { run(listOf("am", "stack", "remove", it.id)) }
        if (pkg != dev.caraalink.BuildConfig.APPLICATION_ID) noPip(pkg)
        bringOver(displayId, pkg)
        val args = mutableListOf("am", "start", "--display", displayId.toString())
        // Full screen unless asked otherwise: HyperOS leaves full-screen apps alone (Recents on the phone minimizes windows).
        args += listOf("--windowingMode", if (bounds != null) "5" else "1")
        // NEW_TASK | RESET_TASK_IF_NEEDED | EXCLUDE_FROM_RECENTS: car apps stay out of the phone's Recents,
        // where swiping one away would close it on the car too. (Once the car leaves they drop behind the phone's
        // home screen, where Android closes hidden tasks when another app opens; the music comes back on connecting.)
        args += listOf("-f", "0x10a00000", "-n", component)
        log("launch $component: ${run(args).lines().lastOrNull().orEmpty()}")
        if (bounds == null) return
        val stuck = place(displayId, pkg, bounds, superseded) ?: return
        // A window HyperOS won't let go of (say one it shrank to a mini window): close it and open the app afresh, once.
        if (!retry || superseded()) return
        log("$pkg won't take its place, opening it again")
        run(listOf("am", "stack", "remove", stuck))
        Thread.sleep(300)
        open(displayId, component, bounds, retry = false, superseded = superseded)
    }

    /**
     * Phone-only portrait apps (Facebook, Instagram, Uber...) would sit in a narrow strip: let them take the
     * car's landscape shape. Android reads these overrides when an app's window is made, so a window the app
     * already has (Facebook and Instagram are nearly always open) stays a strip: close it here so it opens
     * afresh. Not when the app is playing (Spotify would stop); that one changes the next time it starts.
     */
    private fun fillCar(pkg: String) {
        // --no-kill: by default this closes the whole app, which stopped the music when Spotify opened.
        for (change in ORIENTATION_OVERRIDES) run(listOf("am", "compat", "enable", "--no-kill", change, pkg))
        if (playing(pkg)) return
        val old = tasks(null).filter { pkg in it.packages }
        if (old.isEmpty()) return
        old.forEach { run(listOf("am", "stack", "remove", it.id)) }
        log("$pkg reopened to fill the car screen")
        Thread.sleep(200)
    }

    /** Whether [pkg] has a media session playing right now. */
    private fun playing(pkg: String): Boolean =
        run(listOf("dumpsys", "media_session")).split(Regex("\n\\s*package=")).drop(1)
            .any { it.substringBefore('\n').trim() == pkg && PLAYING_STATE.containsMatchIn(it) }

    /** "state=3" on older Android, "state=PLAYING(3)" on newer (HyperOS on Android 16+): both mean playing. */
    private val PLAYING_STATE = Regex("""state=PlaybackState \{state=(PLAYING\()?3\b""")

    /**
     * Google Maps navigating (and other apps) shrink to a floating window when another app opens over them:
     * fine on the phone, in the way on the car. While the car is here they just go behind instead, still
     * running (navigation keeps going); [restorePip] gives the floating window back once the car leaves.
     */
    private fun noPip(pkg: String) {
        if (pkg in pipOff) return
        val now = run(listOf("appops", "get", pkg, "PICTURE_IN_PICTURE"))
        if ("ignore" in now || "deny" in now) return // the owner turned it off: leave it that way
        run(listOf("appops", "set", pkg, "PICTURE_IN_PICTURE", "ignore"))
        pipOff += pkg
        runCatching { File(PIP_FILE).writeText(pipOff.joinToString(",")) }
        log("floating window off for $pkg while on the car")
    }

    /**
     * Xiaomi (HyperOS/MIUI) blocks "autostart" for apps installed from an APK, and with it Android may not connect
     * DriveDeck's notification listener (song titles, notices on the car): every update left it disconnected.
     * Allow DriveDeck's own autostart, then have the listener connected again if the driver granted it.
     */
    private fun allowAutostart() {
        if (!Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true)) return
        val me = dev.caraalink.BuildConfig.APPLICATION_ID
        if ("ignore" in run(listOf("appops", "get", me, MIUI_AUTOSTART)) || "deny" in run(listOf("appops", "get", me, MIUI_AUTOSTART))) {
            run(listOf("appops", "set", me, MIUI_AUTOSTART, "allow"))
            log("autostart allowed for DriveDeck")
        }
        val listener = "$me/dev.caraalink.service.NowPlayingListener"
        val allowed = run(listOf("settings", "get", "secure", "enabled_notification_listeners"))
        if (listener in allowed) {
            run(listOf("cmd", "notification", "disallow_listener", listener))
            run(listOf("cmd", "notification", "allow_listener", listener))
        }
    }

    private fun restorePip() {
        val saved = runCatching { File(PIP_FILE).readText().split(',') }.getOrDefault(emptyList())
        (saved + pipOff).map { it.trim() }.filter { it.isNotEmpty() }.toSet().forEach {
            run(listOf("appops", "set", it, "PICTURE_IN_PICTURE", "default"))
        }
        pipOff.clear()
        runCatching { File(PIP_FILE).delete() }
    }

    /**
     * The driver asked the voice assistant (Gemini) from the car: it opens apps on the phone, so for a little
     * while move the first app that comes up there over to the car's apps area.
     */
    private fun followPhone() {
        val target = appsDisplay?.display?.displayId ?: return log("assistant: no apps area to send apps to")
        val start = tasks(0).firstOrNull()?.id
        val first = followUntil < System.currentTimeMillis()
        followUntil = System.currentTimeMillis() + FOLLOW_MS
        log("assistant asked from the car: watching the phone for an app")
        startWatch()
        if (!first) return
        Thread({
            var last = start
            while (System.currentTimeMillis() < followUntil) {
                Thread.sleep(600)
                val top = tasks(0).firstOrNull() ?: continue
                if (top.id == last) continue
                last = top.id
                if (top.packages.isEmpty() || top.packages.any { it in FOLLOW_SKIP || "launcher" in it }) continue
                // A call's screen stays on the phone (the car shows the call itself).
                if (top.activities.any { IN_CALL.containsMatchIn(it) } || top.packages.any { "dialer" in it || "incallui" in it }) continue
                val pkg = top.packages.first()
                followUntil = 0
                apps.execute {
                    noPip(pkg)
                    val moved = run(listOf("am", "display", "move-stack", top.id, target.toString()))
                    log("assistant opened $pkg: on the car ${moved.ifEmpty { "ok" }}")
                }
            }
        }, "follow-phone").apply { isDaemon = true }.start()
    }

    /** Apps whose floating window we turned off for the car (touched only on the [apps] thread). */
    private val pipOff = mutableSetOf<String>()

    /**
     * Split screen: an app lives on one display at a time, and starting it again only brings it up where it
     * already is. So when [pkg] sits on the other apps display, move it here (or close it there, if that's refused).
     */
    private fun bringOver(displayId: Int, pkg: String) {
        val panes = listOfNotNull(appsDisplay?.display?.displayId, splitDisplay?.display?.displayId)
        if (displayId !in panes) return
        for (other in panes) {
            if (other == displayId) continue
            val task = tasks(other).firstOrNull { pkg in it.packages } ?: continue
            val moved = run(listOf("am", "display", "move-stack", task.id, displayId.toString()))
            if (tasks(displayId).any { it.id == task.id }) {
                log("moved $pkg (task ${task.id}) to display $displayId")
            } else {
                log("move $pkg to display $displayId refused ($moved), closing it there")
                run(listOf("am", "stack", "remove", task.id))
                Thread.sleep(200)
            }
        }
    }

    /** Sizes [pkg]'s window on display [displayId] to [bounds] once its task shows up there; the task id if it won't stay there. */
    private fun place(displayId: Int, pkg: String, bounds: IntArray, superseded: () -> Boolean): String? {
        val asked = asked(bounds)
        val want = asked.joinToString(",")
        var task: AppTask? = null
        for (i in 0 until 20) {
            task = tasks(displayId).firstOrNull { it.packages.contains(pkg) }
            if (task != null) break
            Thread.sleep(150)
        }
        if (task == null) {
            log("placed $pkg: no task of it on display $displayId")
            return null
        }
        // HyperOS puts the window at a spot of its own once it finishes opening: keep checking for a few seconds.
        var resizes = 0
        var missed = 0
        for (i in 0 until 15) {
            if (superseded()) return null
            val now = tasks(displayId).firstOrNull { it.id == task.id }
            if (now == null) {
                log("placed $pkg: task ${task.id} went away")
                return null
            }
            if (now.bounds == want) {
                missed = 0
            } else {
                if (++missed > 3) break
                run(listOf("am", "task", "resize", task.id) + asked.map { it.toString() })
                resizes++
            }
            Thread.sleep(400)
        }
        val ok = missed == 0
        log("placed $pkg (task ${task.id}) at ${bounds.joinToString(",")}, resized $resizes times${if (ok) "" else ", but it moves back"}")
        return if (ok) null else task.id
    }

    /** Closes the app windows on the car display (their apps keep running), so our own screen is on top again. */
    private fun clearApps() {
        val id = display?.display?.displayId ?: return
        shown = null
        apps.execute {
            tasks(id).filter { it.freeform }.forEach { task ->
                val out = run(listOf("am", "stack", "remove", task.id))
                log("cleared task ${task.id} ${task.packages.firstOrNull().orEmpty()} $out".trim())
            }
        }
    }

    private class AppTask(val id: String, val freeform: Boolean, val visible: Boolean, val packages: MutableSet<String> = mutableSetOf()) {
        /** "pkg/.Activity" names */
        val activities = mutableSetOf<String>()
        /** "l,t,r,b" */
        var bounds: String? = null
    }

    /** The app tasks on [displayId], or on every display when it's null. */
    private fun tasks(displayId: Int?): List<AppTask> {
        val found = mutableListOf<AppTask>()
        var here = false
        for (line in run(listOf("dumpsys", "activity", "activities")).lineSequence()) {
            if (line.isNotEmpty() && !line[0].isWhitespace()) {
                here = if (displayId == null) line.startsWith("Display #") else line.startsWith("Display #$displayId ")
                continue
            }
            if (!here) continue
            if (line.startsWith("  * Task{")) {
                val id = TASK_ID.find(line)?.groupValues?.get(1) ?: continue
                found += AppTask(id, "mode=freeform" in line, " visible=true" in line).also { t ->
                    AFFINITY.find(line)?.let { t.packages += it.groupValues[1] }
                }
            } else {
                val task = found.lastOrNull() ?: continue
                if (task.bounds == null && line.startsWith("    mBounds=")) {
                    BOUNDS.find(line)?.let { m -> task.bounds = m.groupValues.drop(1).joinToString(",") }
                }
                // Only this task's own activities: the display's summary lines after its tasks ("ResumedActivity:",
                // "mFocusedApp=") name other tasks' activities, and taking them moved Maps off the car once.
                RECORD.findAll(line).filter { it.groupValues[3] == task.id }.forEach {
                    task.packages += it.groupValues[1]
                    task.activities += it.groupValues[1] + "/" + it.groupValues[2]
                }
            }
        }
        return found
    }

    private fun run(args: List<String>): String = runCatching {
        val p = ProcessBuilder(args).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text.trim()
    }.getOrElse { it.toString() }

    /** DriveDeck was updated: start again from its new APK and step aside. */
    private fun restart(apk: String) {
        val cmd = CarShell.startCommand(apk, token, delaySeconds = 1)
        runCatching { ProcessBuilder("sh", "-c", cmd).start() }
        System.exit(0)
    }

    // --- the apps display ---

    /** Puts the apps display at ([x], [y]) [w]x[h] on the car screen, drawing into DriveDeck's surface there; [w] 0 hides it. */
    private fun setAppsArea(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) {
            appsArea = null
            appsDisplay?.surface = null
            return
        }
        val surface = appsSurface() ?: return log("apps area: DriveDeck gave no surface")
        val vd = appsDisplay
        if (vd == null) {
            appsDisplay = createDisplay(APPS_DISPLAY_NAME, w, h, appsDpi(h), surface)
            log("apps display ${appsDisplay?.display?.displayId} ${w}x$h at $x,$y")
            appsDisplay?.display?.displayId?.let { keyboardHere(it) }
        } else {
            if (vd.display.mode.physicalWidth != w || vd.display.mode.physicalHeight != h) vd.resize(w, h, appsDpi(h, vd.display.displayId))
            vd.surface = surface
        }
        appsArea = if (appsDisplay != null) android.graphics.Rect(x, y, x + w, y + h) else null
    }

    /**
     * The apps displays' density: a touch under the car screen's, so they count as a large screen (600 dp tall).
     * Android 16+ then lets phone-only portrait apps (Facebook, TikTok...) fill the space instead of a strip in
     * the middle; the compat overrides alone didn't move them.
     */
    private fun appsDpi(height: Int, displayId: Int? = null) =
        if (displayId != null && displayId in phoneLayout) carDpi
        else minOf(carDpi, height * 160 / LARGE_SCREEN_DP).coerceAtLeast(120)

    /** Apps displays showing a [WIDE_VIDEO_APPS] app, at the car's own density instead. */
    private val phoneLayout: MutableSet<Int> = java.util.Collections.synchronizedSet(mutableSetOf())

    /**
     * As a large screen, YouTube (and the like) shows the video small with a list beside it. At the car's density
     * it uses its phone layout, the video as wide as the pane: that for them, the large screen for everything else.
     */
    private fun fitDensity(displayId: Int, pkg: String) {
        val vd = listOfNotNull(appsDisplay, splitDisplay).firstOrNull { it.display.displayId == displayId } ?: return
        val wide = pkg in WIDE_VIDEO_APPS
        if (wide == displayId in phoneLayout) return
        if (wide) phoneLayout += displayId else phoneLayout -= displayId
        val mode = vd.display.mode
        vd.resize(mode.physicalWidth, mode.physicalHeight, appsDpi(mode.physicalHeight, displayId))
        log("display $displayId: ${if (wide) "phone layout" else "large screen"} for $pkg")
    }

    /** Puts the split pane's display at ([x], [y]) [w]x[h]; [w] 0 closes the split and the apps in it (they keep running). */
    private fun setSplitArea(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) {
            if (splitArea != null) audioNote("split closed")
            splitArea = null
            splitFocused = false
            val vd = splitDisplay ?: return
            vd.surface = null
            // Hidden windows would keep an app on a display nobody sees, where opening it again wouldn't show it.
            // But closing the window stops a music app (Spotify stops as when swiped away from Recents): drivers
            // heard the music stop on leaving the split screen. A music app playing stays, out of sight; opening
            // it again brings it over (bringOver), and when the car leaves it goes to the phone with the rest.
            val id = vd.display.displayId
            apps.execute {
                tasks(id).forEach { t ->
                    val pkg = t.packages.firstOrNull().orEmpty()
                    if (pkg !in VIDEO_APPS && t.packages.any { playing(it) }) {
                        log("split closed: $pkg playing, kept in the background")
                    } else {
                        run(listOf("am", "stack", "remove", t.id))
                    }
                }
            }
            return
        }
        val surface = appsSurface("split") ?: return log("split area: DriveDeck gave no surface")
        val vd = splitDisplay
        if (splitArea == null) audioNote("split opened")
        if (vd == null) {
            splitDisplay = createDisplay(SPLIT_DISPLAY_NAME, w, h, appsDpi(h), surface)
            log("split display ${splitDisplay?.display?.displayId} ${w}x$h at $x,$y")
            splitDisplay?.display?.displayId?.let { keyboardHere(it) }
        } else {
            if (vd.display.mode.physicalWidth != w || vd.display.mode.physicalHeight != h) vd.resize(w, h, appsDpi(h, vd.display.displayId))
            vd.surface = surface
        }
        splitArea = if (splitDisplay != null) android.graphics.Rect(x, y, x + w, y + h) else null
    }

    /** Shows the keyboard on display [id] itself, so the car can type into the apps there. */
    @SuppressLint("PrivateApi")
    private fun keyboardHere(id: Int) {
        runCatching {
            // Straight from the service manager: WindowManagerGlobal wants app state a shell process doesn't have.
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window")
            val wm = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
            wm.javaClass.methods.first { it.name == "setDisplayImePolicy" }.invoke(wm, id, 0) // DISPLAY_IME_POLICY_LOCAL
            log("keyboard on apps display $id")
        }.onFailure { log("keyboard on apps display refused: ${it.cause ?: it}") }
    }

    /** Asks DriveDeck (through its token-guarded provider) for the surface its car screen shows the apps in. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun appsSurface(which: String = "surface"): android.view.Surface? = runCatching {
        val authority = dev.caraalink.BuildConfig.APPLICATION_ID + ".carsurface"
        val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val binder = android.os.Binder()
        val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" && it.parameterTypes.size == 4 }
        val holder = get.invoke(am, authority, 0, binder, "drivedeck") ?: error("provider not found")
        try {
            val provider = holder.javaClass.getField("provider").get(holder)!!
            // IContentProvider.call changed shape twice (seen failing on a Black Shark with Android 11):
            //  12+: (AttributionSource, authority, method, arg, extras)
            //  11:  (callingPkg, attributionTag, authority, method, arg, extras)
            //  10:  (callingPkg, authority, method, arg, extras)
            val calls = provider.javaClass.methods.filter { it.name == "call" }
            val result = when {
                android.os.Build.VERSION.SDK_INT >= 31 -> {
                    val call = calls.first { it.parameterTypes.size == 5 && it.parameterTypes[0] == android.content.AttributionSource::class.java }
                    val who = android.content.AttributionSource.Builder(android.os.Process.myUid()).setPackageName("com.android.shell").build()
                    call.invoke(provider, who, authority, which, token, null)
                }
                android.os.Build.VERSION.SDK_INT == 30 -> calls.first { it.parameterTypes.size == 6 && it.parameterTypes[0] == String::class.java }
                    .invoke(provider, "com.android.shell", null, authority, which, token, null)
                else -> calls.first { it.parameterTypes.size == 5 && it.parameterTypes[0] == String::class.java }
                    .invoke(provider, "com.android.shell", authority, which, token, null)
            } as android.os.Bundle?
            result?.classLoader = android.view.Surface::class.java.classLoader
            @Suppress("DEPRECATION")
            result?.getParcelable<android.view.Surface>("surface")
        } finally {
            runCatching {
                am.javaClass.methods.first { it.name == "removeContentProviderExternalAsUser" }.invoke(am, authority, binder, 0)
            }
        }
    }.onFailure { log("apps surface: ${it.cause ?: it}") }.getOrNull()

    // --- shell-side context ---

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun displayManager(): DisplayManager {
        val thread = Class.forName("android.app.ActivityThread")
        val at = thread.getMethod("systemMain").invoke(null)
        val system = thread.getMethod("getSystemContext").invoke(at) as Context
        val shell = object : ContextWrapper(system) {
            override fun getPackageName() = "com.android.shell"
            override fun getOpPackageName() = "com.android.shell"
            override fun getApplicationContext(): Context = this
        }
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(shell)
    }

    private const val DISPLAY_NAME = "DriveDeck car"
    private const val APPS_DISPLAY_NAME = "DriveDeck apps"
    private const val SPLIT_DISPLAY_NAME = "DriveDeck apps 2"
    /** Let phone-only portrait apps take the car's shape (Android 14+; unknown ones are simply refused). */
    private val ORIENTATION_OVERRIDES = listOf("OVERRIDE_ANY_ORIENTATION_TO_USER", "OVERRIDE_ANY_ORIENTATION", "FORCE_RESIZE_APP")
    private const val LARGE_SCREEN_DP = 600
    /** HyperOS/MIUI's own app op for "autostart". */
    private const val MIUI_AUTOSTART = "10008"
    private const val FOLLOW_MS = 25_000L
    /** Video apps: closing the split screen closes them, sound and all, even while playing. */
    private val VIDEO_APPS = setOf(
        "com.google.android.youtube", "com.facebook.katana", "com.instagram.android", "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill", "com.netflix.mediaclient", "com.disney.disneyplus", "com.amazon.avod.thirdpartyclient",
        "com.hbo.hbonow", "com.wbd.stream", "com.crunchyroll.crunchyroid", "tv.twitch.android.app", "com.google.android.apps.youtube.kids",
    )
    /** Landscape video apps: their phone layout fills the pane with the video (see [fitDensity]). */
    private val WIDE_VIDEO_APPS = setOf(
        "com.google.android.youtube", "com.google.android.apps.youtube.kids", "com.netflix.mediaclient",
        "com.disney.disneyplus", "com.amazon.avod.thirdpartyclient", "com.hbo.hbonow", "com.wbd.stream",
        "com.crunchyroll.crunchyroid", "tv.twitch.android.app",
    )
    /** Navigation apps: on the car while it's connected. */
    private val NAV_APPS = setOf("com.google.android.apps.maps", "com.waze", "com.google.android.apps.mapslite")
    private val ASSISTANTS = setOf(
        "com.google.android.googlequicksearchbox", "com.google.android.apps.bard", "com.google.android.apps.googleassistant",
    )
    /** Not apps to move to the car: the assistant itself, phone home screens, the system, us. */
    private val FOLLOW_SKIP = setOf(
        dev.caraalink.BuildConfig.APPLICATION_ID, "com.google.android.googlequicksearchbox", "com.google.android.apps.bard",
        "com.google.android.apps.googleassistant", "com.miui.home", "com.mi.android.globallauncher", "com.android.systemui",
        "com.google.android.apps.nexuslauncher", "com.android.launcher3", "com.sec.android.app.launcher",
        "com.android.phone", "com.android.server.telecom", "com.google.android.dialer", "com.android.dialer",
    )
    private const val PIP_FILE = "/data/local/tmp/drivedeck_nopip.txt"
    private const val KEEP_DISPLAY_MS = 30_000L
    private const val XIAOMI_FREEFORM_SCALE = 0.7f
    private const val WATCH_MS = 2_000L
    private const val AUDIO_NOTE_DELAY_MS = 4_000L
    private const val AUDIO_NOTE_BEFORE_MS = 3_000L
    private const val AUDIO_NOTE_LINES = 12
    /** In "dumpsys audio": who asked for or gave up the audio, who lost it, and players starting or pausing. */
    private val AUDIO_EVENT = Regex("""requestAudioFocus|abandonAudioFocus|dispatching onAudioFocusChange|focus loss|piid:\d+ .*(state:|event:)""")
    private val AUDIO_NOISE = Regex("""clientId=\S+|source:\S+|android\.os\.BinderProxy@\S+""")
    private val TASK_ID = Regex("""Task\{\S+ #(\d+) """)
    private val AFFINITY = Regex("""A=\d+:([\w.]+)""")
    /** An activity of a task: package, class, task id. */
    private val RECORD = Regex("""ActivityRecord\{\S+ u\d+ ([\w.]+)/([\w.$]+) t(\d+)""")
    /** In-call screens: Google's and AOSP's phone apps, Samsung's, and other dialers that name it the same way. */
    private val IN_CALL = Regex("""(?i)incallui|InCallActivity""")
    private val BOUNDS = Regex("""Rect\((-?\d+), (-?\d+) - (-?\d+), (-?\d+)\)""")
    // Hidden VIRTUAL_DISPLAY_FLAG_* values, stable since Android 10-13.
    private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
    private const val FLAG_TRUSTED = 1 shl 10
    private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    private const val FLAG_OWN_FOCUS = 1 shl 14
}
