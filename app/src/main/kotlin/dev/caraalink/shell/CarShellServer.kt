package dev.caraalink.shell

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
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
 * The car display helper. AA Bridge starts it once per phone boot through
 * Wireless debugging, so it runs as the `shell` user (like `adb shell`), and
 * it keeps running without Wi-Fi until the phone restarts.
 *
 * As shell it may do what a normal app may not: make a trusted car-sized
 * display that other apps (Maps, YouTube...) can open on, and pass the car's
 * touches to them. It encodes that display to H.264 itself and sends the
 * stream to AA Bridge, which forwards it to the car as before.
 *
 * Only AA Bridge can talk to it: it listens on 127.0.0.1 and wants the token
 * AA Bridge gave it at start (in its environment, which other apps can't read).
 */
object CarShellServer {

    private lateinit var token: String
    private lateinit var main: Handler
    private lateinit var displays: DisplayManager

    private var display: VirtualDisplay? = null
    private var encoder: CarVideoEncoder? = null
    @Volatile private var out: DataOutputStream? = null
    private var releaseDisplay: Runnable? = null

    @JvmStatic
    fun main(args: Array<String>) {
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
        // Lets AA Bridge float the Home/Back pill over phone apps on the car display.
        runCatching {
            ProcessBuilder("appops", "set", dev.caraalink.BuildConfig.APPLICATION_ID, "SYSTEM_ALERT_WINDOW", "allow").start().waitFor()
        }
        Thread({ acceptLoop(server, apk) }, "car-shell-accept").start()
        Looper.loop()
    }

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
                    onVideo(output)
                    onMain { startVideo(w, h, dpi, fps, bitRate, capFps) }
                }
                CarShell.OP_KEYFRAME -> encoder?.requestKeyFrame()
                CarShell.OP_TOUCH -> {
                    val action = input.readInt(); val x = input.readFloat(); val y = input.readFloat()
                    touch(action, x, y)
                }
                CarShell.OP_KEY -> key(input.readInt())
                CarShell.OP_LAUNCH -> launch(input.readUTF())
                CarShell.OP_STOP -> onMain { stopVideo() }
                CarShell.OP_RESTART -> restart(input.readUTF())
                CarShell.OP_PING -> synchronized(output) { output.writeByte(CarShell.MSG_PONG); output.flush() }
                else -> return
            }
        }
    }

    // --- display and video (main thread) ---

    private fun startVideo(w: Int, h: Int, dpi: Int, fps: Int, bitRate: Int, capFps: Boolean) {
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
            createDisplay(w, h, dpi, enc)
        }
        display = vd
        send { it.writeByte(CarShell.MSG_DISPLAY); it.writeInt(vd?.display?.displayId ?: -1) }
    }

    private fun createDisplay(w: Int, h: Int, dpi: Int, enc: CarVideoEncoder): VirtualDisplay? {
        val trusted = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            FLAG_SUPPORTS_TOUCH or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS
        return try {
            displays.createVirtualDisplay(DISPLAY_NAME, w, h, dpi, enc.inputSurface, trusted)
        } catch (e: Exception) {
            log("trusted display refused, using a plain one: $e")
            runCatching {
                displays.createVirtualDisplay(DISPLAY_NAME, w, h, dpi, enc.inputSurface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH)
            }.getOrNull()
        }
    }

    /** The car left: stop encoding now, and give the open apps back to the phone if it doesn't return soon. */
    private fun stopVideo() {
        encoder?.release()
        encoder = null
        val vd = display ?: return
        vd.surface = null
        releaseDisplay?.let { main.removeCallbacks(it) }
        releaseDisplay = Runnable {
            if (out == null && display === vd) {
                // Without DESTROY_CONTENT_ON_REMOVAL its apps move to the phone's screen, still running.
                vd.release()
                display = null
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

    private fun touch(action: Int, x: Float, y: Float) {
        val id = display?.display?.displayId ?: return
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val props = arrayOf(MotionEvent.PointerProperties().apply { this.id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
            size = 1f
        })
        val event = MotionEvent.obtain(downTime, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        inject(event, id)
        event.recycle()
    }

    private fun key(code: Int) {
        val id = display?.display?.displayId ?: return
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

    private fun launch(component: String) {
        val id = display?.display?.displayId ?: return
        Thread {
            val result = runCatching {
                val p = ProcessBuilder("am", "start", "--display", id.toString(), "-f", "0x10200000", "-n", component)
                    .redirectErrorStream(true).start()
                val text = p.inputStream.bufferedReader().readText()
                p.waitFor()
                text.trim()
            }.getOrElse { it.toString() }
            log("launch $component: ${result.lines().lastOrNull().orEmpty()}")
        }.start()
    }

    /** AA Bridge was updated: start again from its new APK and step aside. */
    private fun restart(apk: String) {
        val cmd = CarShell.startCommand(apk, token, delaySeconds = 1)
        runCatching { ProcessBuilder("sh", "-c", cmd).start() }
        System.exit(0)
    }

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

    private const val DISPLAY_NAME = "AA Bridge car"
    private const val KEEP_DISPLAY_MS = 30_000L
    // Hidden VIRTUAL_DISPLAY_FLAG_* values, stable since Android 10-13.
    private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
    private const val FLAG_TRUSTED = 1 shl 10
    private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
    private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
    private const val FLAG_OWN_FOCUS = 1 shl 14
}
