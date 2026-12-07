package dev.caraalink.shell

import android.content.Context
import android.os.Build
import dev.caraalink.diagnostics.DiagnosticLogger
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.android.AdbMdns
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Car apps mode, phone side: pairs with Wireless debugging once, starts
 * [CarShellServer] after each phone restart, and talks to it.
 */
object CarShell {

    const val PORT = 47231
    const val PROTOCOL = 10
    const val PID_FILE = "/data/local/tmp/drivedeck_car.pid"
    private const val LEGACY_PID_FILE = "/data/local/tmp/aabridge_car.pid"

    const val OP_START = 1
    const val OP_KEYFRAME = 2
    const val OP_TOUCH = 3
    const val OP_KEY = 4
    const val OP_LAUNCH = 5
    const val OP_STOP = 6
    const val OP_RESTART = 7
    const val OP_PING = 8
    const val OP_LAUNCH_AT = 9
    const val OP_CLEAR_APPS = 10
    const val OP_APPS_AREA = 11
    const val OP_APPS_TOUCH = 12
    /** Split screen: where the second apps display sits (w 0: split closed), and opening an app there. */
    const val OP_SPLIT_AREA = 13
    const val OP_LAUNCH_SPLIT = 14
    /** A spot over the apps area where our own screen takes the touches (a notice there). */
    const val OP_TOUCH_HOLE = 15
    /** The voice assistant was asked from the car: the next app it opens on the phone goes to the car. */
    const val OP_FOLLOW_PHONE = 16
    /** Touch with every finger down (pinch zoom): action, count, then id, x, y for each. */
    const val OP_TOUCH_FINGERS = 17
    /** The phone refuses our touches but DriveDeck's accessibility service can play them: send them back routed (MSG_TOUCH, MSG_KEY). */
    const val OP_RELAY_TOUCH = 18
    /** Whether the phone takes our touches, asked before any car: answered with MSG_TOUCH_CHECK. */
    const val OP_CHECK_TOUCH = 19
    /** Whether the helper may reset the USB when a car never asks for the accessory (UsbKick). */
    const val OP_USB_KICK = 20

    const val MSG_DISPLAY = 1
    const val MSG_FRAME = 2
    const val MSG_LOG = 3
    const val MSG_PONG = 4
    /** A routed car touch for the app to play: display id, action, count, then id, x, y for each. */
    const val MSG_TOUCH = 5
    /** A car key for the app to play: key code. */
    const val MSG_KEY = 6
    /** Answer to OP_CHECK_TOUCH: true when the phone takes our touches. */
    const val MSG_TOUCH_CHECK = 7

    /** Sent as a log line before MSG_DISPLAY when the phone won't take our touches (Xiaomi without "USB debugging (Security settings)"). */
    const val INPUT_BLOCKED = "input blocked"

    private const val SERVER_CLASS = "dev.caraalink.shell.CarShellServer"

    /** The shell command that (re)starts the helper from [apk], detached so it outlives the debugging link. */
    fun startCommand(apk: String, token: String, delaySeconds: Int = 0): String {
        val wait = if (delaySeconds > 0) "sleep $delaySeconds; " else ""
        // Also stops AA Bridge's helper: it outlives that app's uninstall and keeps our port until the phone restarts.
        // The old log goes first: if it couldn't be written over, the shell wouldn't start the helper at all.
        return "${wait}kill \$(cat $PID_FILE $LEGACY_PID_FILE 2>/dev/null) 2>/dev/null; rm -f $LEGACY_PID_FILE $LOG_FILE; " +
            "AAB_TOKEN=$token CLASSPATH=$apk nohup setsid app_process /system/bin --nice-name=drivedeck_car $SERVER_CLASS " +
            ">$LOG_FILE 2>&1 &"
    }

    /** What the helper printed when it last started: why it stopped, when it didn't come up. */
    const val LOG_FILE = "/data/local/tmp/drivedeck_car.log"

    fun token(context: Context): String {
        val prefs = context.getSharedPreferences("car_shell", Context.MODE_PRIVATE)
        prefs.getString("token", null)?.let { return it }
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val t = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString("token", t).apply()
        return t
    }

    fun isPaired(context: Context) = context.getSharedPreferences("car_shell", Context.MODE_PRIVATE).getBoolean("paired", false)


    private fun setPaired(context: Context) =
        context.getSharedPreferences("car_shell", Context.MODE_PRIVATE).edit().putBoolean("paired", true).apply()

    private fun setUnpaired(context: Context) =
        context.getSharedPreferences("car_shell", Context.MODE_PRIVATE).edit().putBoolean("paired", false).apply()

    // --- helper status ---

    /** Whether the helper is running and answers to our token, restarting it first if DriveDeck was updated since. */
    /**
     * Whether the phone lets the helper touch the apps (Xiaomi: not without "USB debugging (Security
     * settings)"); null when the helper isn't running or didn't say. Blocking, up to a few seconds.
     */
    fun touchAllowed(context: Context): Boolean? {
        val c = Client.open(context) ?: return null
        return try { c.checkTouch() } finally { c.close() }
    }

    fun isRunning(context: Context): Boolean {
        val c = Client.open(context) ?: return false
        c.close()
        return true
    }

    /**
     * After a phone restart: turns Wireless debugging on (with the permission the helper gave us),
     * starts the helper, and turns it back off if it was off. True once there's nothing left to do.
     */
    fun autoStart(context: Context): Boolean {
        val log = DiagnosticLogger(context, "car-shell")
        if (!dev.caraalink.settings.AppSettings.carApps(context) || !isPaired(context)) return true
        if (isRunning(context)) return true
        // Debugging was turned off away from the car on purpose: the car turns it back on and starts the helper.
        if (DebugGuard.isOff(context)) {
            log.log("auto start: debugging is off away from the car, waiting for the car")
            return true
        }
        if (needsLocal(context) && localReady(context) && startLocal(context, waitMs = 3_000).isSuccess) {
            log.log("auto start: helper running (local port)")
            return true
        }
        if (context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            log.log("auto start: no permission yet (start the helper by hand once)")
            return true
        }
        val resolver = context.contentResolver
        val wasOn = android.provider.Settings.Global.getInt(resolver, "adb_wifi_enabled", 0) == 1
        try {
            if (!wasOn) android.provider.Settings.Global.putInt(resolver, "adb_wifi_enabled", 1)
            repeat(3) { attempt ->
                Thread.sleep(if (attempt == 0) 2_000 else 4_000)
                val result = start(context)
                if (result.isSuccess) {
                    log.log("auto start: helper running")
                    return true
                }
                log.log("auto start: ${result.exceptionOrNull()?.message}")
            }
            return false
        } finally {
            if (!wasOn) runCatching { android.provider.Settings.Global.putInt(resolver, "adb_wifi_enabled", 0) }
        }
    }

    // --- Wireless debugging ---

    private class Adb(private val context: Context, timeoutSeconds: Long = 10) : AbsAdbConnectionManager() {
        private val dir = File(context.filesDir, "adb").apply { mkdirs() }
        private val keyFile = File(dir, "key.pk8")
        private val certFile = File(dir, "cert.der")
        private val key: PrivateKey
        private val cert: Certificate

        init {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(timeoutSeconds, TimeUnit.SECONDS)
            if (keyFile.exists() && certFile.exists()) {
                key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                cert = CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream())
            } else {
                val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
                val name = X500Name("CN=DriveDeck")
                val now = System.currentTimeMillis()
                val holder = JcaX509v3CertificateBuilder(
                    name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 30L * 365 * 86_400_000L), name, pair.public,
                ).build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
                key = pair.private
                cert = JcaX509CertificateConverter().getCertificate(holder)
                keyFile.writeBytes(key.encoded)
                certFile.writeBytes(cert.encoded)
            }
        }

        override fun getPrivateKey() = key
        override fun getCertificate() = cert
        override fun getDeviceName() = "DriveDeck"
    }

    /** Finds the port Android is advertising for [service] (pairing or connect) on this phone. */
    private fun discoverPort(context: Context, service: String, timeoutMs: Long): Int {
        val port = AtomicInteger(-1)
        val found = CountDownLatch(1)
        val mdns = AdbMdns(context, service) { _, p ->
            if (p > 0) { port.set(p); found.countDown() }
        }
        mdns.start()
        try {
            found.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            mdns.stop()
        }
        return port.get()
    }

    /** Pairs with the code from Settings → Wireless debugging → Pair device with pairing code. Blocking. */
    fun pair(context: Context, code: String): Result<Unit> = runCatching {
        val port = discoverPort(context, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 8_000)
        check(port > 0) { "pairing port not found" }
        Adb(context).use { adb ->
            check(adb.pair("127.0.0.1", port, code.trim())) { "pairing refused" }
        }
        setPaired(context)
    }

    /** Connects through Wireless debugging and starts the helper. Blocking, a few seconds. */
    fun start(context: Context): Result<Unit> = runCatching {
        val log = DiagnosticLogger(context, "car-shell")
        DebugGuard.restore(context)
        // The local port stays open while USB debugging is on (until the phone restarts): no Wi-Fi needed.
        if (needsLocal(context) && localReady(context)) {
            val local = startLocal(context, waitMs = 3_000)
            if (local.isSuccess) return@runCatching
            log.log("local port not answering (${local.exceptionOrNull()?.message}), through Wireless debugging")
        }
        val port = discoverPort(context, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 6_000)
        check(port > 0) { "wireless debugging is off" }
        Adb(context).use { adb ->
            // Android forgot our pairing (it does, on Android 11 above all): ask for the 6 digits again.
            val connected = try {
                adb.connect("127.0.0.1", port)
            } catch (e: io.github.muntashirakon.adb.AdbPairingRequiredException) {
                false
            } catch (e: io.github.muntashirakon.adb.AdbAuthenticationFailedException) {
                false
            }
            if (!connected) {
                setUnpaired(context)
                log.log("connect refused: pairing forgotten, asking for the code again")
                error("pair again")
            }
            launch(context, adb, log)
            // The local port closes when the phone restarts: open it again (no question once allowed).
            if (needsLocal(context) && runCatching { readShell(adb, "getprop service.adb.tcp.port") }.getOrDefault("").trim() != "$LOCAL_PORT") {
                openLocal(context, adb, log)
            }
        }
    }

    // --- Android 11: plugging into the car restarts debugging, and that takes the helper down ---

    /**
     * Android 11 restarts debugging whenever the USB mode changes (plugging into the car, unplugging),
     * and the helper goes down with it: it can't leave debugging's process group. There's no Wi-Fi in
     * the car to start it again through Wireless debugging, so debugging also listens on this local
     * port ("adb tcpip"), and DriveDeck starts the helper again through it. Until the phone restarts.
     * Debugging asks the driver once, "Allow USB debugging?", like a computer would.
     */
    const val LOCAL_PORT = 47232

    /**
     * Android 11, and any phone with USB debugging on. There, plugging into the car restarts debugging on
     * many phones (MediaTek ones above all) and takes the helper down; but leaving Wi-Fi doesn't stop
     * debugging, as it does with Wireless debugging alone. The local port brings the helper back at the car.
     */
    fun needsLocal(context: Context) = Build.VERSION.SDK_INT == Build.VERSION_CODES.R || usbDebugging(context)

    fun usbDebugging(context: Context) =
        android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.ADB_ENABLED, 0) == 1

    private fun prefs(context: Context) = context.getSharedPreferences("car_shell", Context.MODE_PRIVATE)

    /** Whether the driver allowed the local port, so DriveDeck can use it at the car without asking. */
    fun localReady(context: Context) = prefs(context).getBoolean("local_ready", false)

    /**
     * Debugging restarts listening on [LOCAL_PORT] (the helper goes down with it), then the helper comes
     * back through that port, which asks the driver to allow it once. Falls back to Wireless debugging.
     */
    private fun openLocal(context: Context, adb: AbsAdbConnectionManager, log: DiagnosticLogger) {
        log.log("opening local debugging on port $LOCAL_PORT")
        runCatching { adb.openStream("tcpip:$LOCAL_PORT").use { Thread.sleep(500) } }
        Thread.sleep(2_000)
        val local = startLocal(context, waitMs = 45_000)
        if (local.isSuccess) {
            prefs(context).edit().putBoolean("local_ready", true).apply()
            log.log("local debugging ready")
            return
        }
        log.log("local debugging failed (${local.exceptionOrNull()?.message}), back to Wireless debugging")
        Thread.sleep(2_000)
        repeat(3) {
            val again = runCatching {
                val port = discoverPort(context, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 6_000)
                check(port > 0) { "wireless debugging is off" }
                Adb(context).use { a -> check(a.connect("127.0.0.1", port)) { "connect refused" }; launch(context, a, log) }
            }
            if (again.isSuccess) return
            Thread.sleep(2_000)
        }
        error("local debugging: ${local.exceptionOrNull()?.message}")
    }

    /** Starts the helper through [LOCAL_PORT], trying for up to [waitMs] while debugging restarts. No Wi-Fi needed. */
    fun startLocal(context: Context, waitMs: Long = 15_000): Result<Unit> = runCatching {
        val log = DiagnosticLogger(context, "car-shell")
        val deadline = System.currentTimeMillis() + waitMs
        var last: Throwable? = null
        while (System.currentTimeMillis() < deadline) {
            // A long timeout: the first time, debugging waits for the driver to answer "Allow USB debugging?".
            val adb = Adb(context, timeoutSeconds = 45)
            try {
                if (adb.connect("127.0.0.1", LOCAL_PORT)) {
                    launch(context, adb, log)
                    log.log("helper started through local debugging")
                    return@runCatching
                }
            } catch (e: Exception) {
                if (last?.toString() != e.toString()) android.util.Log.w("CarShell", "local debugging: $e")
                last = e
            } finally {
                runCatching { adb.close() }
            }
            Thread.sleep(1_000)
        }
        error("local debugging not answering${last?.let { ": $it" }.orEmpty()}")
    }

    /** Android 11: starts the helper again through the local port in the background, once debugging settles. */
    fun reviveLocal(context: Context, delayMs: Long) {
        if (!needsLocal(context) || !localReady(context) || !dev.caraalink.settings.AppSettings.carApps(context)) return
        Thread({
            Thread.sleep(delayMs)
            if (isRunning(context)) return@Thread
            val log = DiagnosticLogger(context, "car-shell")
            // Some phones take a while to bring debugging back after the car changes the USB mode.
            val r = startLocal(context, waitMs = 45_000)
            log.log("revive after USB change: ${if (r.isSuccess) "ok" else r.exceptionOrNull()?.message}")
            if (r.isFailure) log.log("revive through Wireless debugging: ${runCatching { autoStart(context) }.getOrDefault(false)}")
        }, "helper-revive").apply { isDaemon = true }.start()
    }

    /** Starts the helper through an open debugging connection [adb], and waits until it answers. */
    private fun launch(context: Context, adb: AbsAdbConnectionManager, log: DiagnosticLogger) {
        val apk = context.applicationInfo.sourceDir
        // Shell v2: with the old "shell:" service adbd takes the helper down with the link. Wait for its echo too.
        adb.openStream("shell,v2,raw:" + startCommand(apk, token(context)) + " echo AAB_LAUNCHED").use { stream ->
            readFor(stream, 5_000) { "AAB_LAUNCHED" in it }
            Thread.sleep(500)
        }
        repeat(20) {
            val client = Client.open(context)
            if (client != null) {
                client.close()
                log.log("car helper running")
                runCatching { readShell(adb, "tail -c 1500 $LOG_FILE") }.getOrNull()?.trim()
                    ?.takeIf { it.isNotEmpty() }?.let { log.log("helper said: $it") }
                allowRestart(context, adb, log)
                return
            }
            Thread.sleep(250)
        }
        // It stopped right away: what it said is the reason, for the screen and the logs we get sent.
        val why = runCatching { readShell(adb, "tail -c 2000 $LOG_FILE") }.getOrDefault("").trim()
        log.log("helper did not start: ${why.ifEmpty { "(it said nothing)" }}")
        val reason = why.lines().firstOrNull { "Exception" in it || "Error" in it } ?: why.lines().lastOrNull { it.isNotBlank() }
        error("helper did not start" + if (reason.isNullOrBlank()) "" else ": " + reason.trim().take(200))
    }

    /**
     * The permission to turn Wireless debugging on, so DriveDeck can start the helper again by itself
     * (after a restart, or on Android 11 when plugging into the car takes it down). The helper grants it
     * too, but on some phones (Black Shark, Android 11) that didn't take: grant it here and log why not.
     */
    private fun allowRestart(context: Context, adb: AbsAdbConnectionManager, log: DiagnosticLogger) {
        val perm = android.Manifest.permission.WRITE_SECURE_SETTINGS
        if (context.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val said = runCatching { readShell(adb, "pm grant ${context.packageName} $perm 2>&1") }.getOrElse { it.toString() }.trim()
        val ok = context.checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED
        log.log("restart permission: ${if (ok) "granted" else "refused"} ${said.take(300)}".trim())
    }

    private fun readShell(adb: AbsAdbConnectionManager, command: String): String =
        adb.openStream("shell,v2,raw:$command").use { stream -> readFor(stream, 3_000) { false } }

    /**
     * What [stream] says within [ms], or until [done]. Never blocks past [ms]: the library's read waits
     * with no time limit, and once in a while debugging never closes the stream ("Encendiendo…" forever).
     */
    private fun readFor(stream: io.github.muntashirakon.adb.AdbStream, ms: Long, done: (String) -> Boolean): String {
        // Closing the stream wakes a read that's waiting: a watchdog does that at the deadline.
        val watchdog = Thread({
            try { Thread.sleep(ms); runCatching { stream.close() } } catch (_: InterruptedException) {}
        }, "adb-read-timeout").apply { isDaemon = true; start() }
        val input = stream.openInputStream()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1024)
        try {
            while (true) {
                val n = runCatching { input.read(buf) }.getOrDefault(-1)
                if (n < 0) break
                out.write(buf, 0, n)
                if (done(out.toString("UTF-8"))) break
            }
        } finally {
            watchdog.interrupt()
        }
        return out.toString("UTF-8")
    }

    // --- connection to the helper ---

    class Client private constructor(
        private val socket: Socket,
        private val input: DataInputStream,
        private val output: DataOutputStream,
    ) {
        companion object {
            /** Connects and authenticates; null if the helper isn't running. Restarts an outdated helper. */
            fun open(context: Context): Client? {
                val socket = Socket()
                return try {
                    socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 500)
                    socket.tcpNoDelay = true
                    socket.soTimeout = 3_000
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 256 * 1024))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    output.writeUTF(token(context))
                    output.flush()
                    val protocol = input.readInt()
                    val apk = input.readUTF()
                    val mine = context.applicationInfo.sourceDir
                    if (protocol != PROTOCOL || apk != mine) {
                        output.writeByte(OP_RESTART)
                        output.writeUTF(mine)
                        output.flush()
                        socket.close()
                        Thread.sleep(2_500)
                        return open2(context)
                    }
                    socket.soTimeout = 0
                    Client(socket, input, output).also { it.usbKick(dev.caraalink.settings.AppSettings.usbKick(context)) }
                } catch (_: Exception) {
                    runCatching { socket.close() }
                    null
                }
            }

            /** Second try after a restart, without restarting again. */
            private fun open2(context: Context): Client? {
                val socket = Socket()
                return try {
                    socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 500)
                    socket.tcpNoDelay = true
                    socket.soTimeout = 3_000
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 256 * 1024))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    output.writeUTF(token(context))
                    output.flush()
                    if (input.readInt() != PROTOCOL) error("old helper")
                    input.readUTF()
                    socket.soTimeout = 0
                    Client(socket, input, output).also { it.usbKick(dev.caraalink.settings.AppSettings.usbKick(context)) }
                } catch (_: Exception) {
                    runCatching { socket.close() }
                    null
                }
            }
        }

        @Volatile var closed = false
            private set

        /** Writes happen here: callers include the main thread, where Android forbids sockets. In order. */
        private val sender = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "car-shell-send").apply { isDaemon = true }
        }

        private fun send(write: (DataOutputStream) -> Unit) {
            if (closed) return
            runCatching {
                sender.execute {
                    try {
                        write(output)
                        output.flush()
                    } catch (_: Exception) {
                        closed = true
                        runCatching { socket.close() }
                    }
                }
            }
        }

        fun startVideo(w: Int, h: Int, dpi: Int, fps: Int, bitRate: Int, capFps: Boolean) = send {
            it.writeByte(OP_START); it.writeInt(w); it.writeInt(h); it.writeInt(dpi)
            it.writeInt(fps); it.writeInt(bitRate); it.writeBoolean(capFps)
        }

        fun requestKeyFrame() = send { it.writeByte(OP_KEYFRAME) }
        fun touch(action: Int, x: Float, y: Float) = send { it.writeByte(OP_TOUCH); it.writeInt(action); it.writeFloat(x); it.writeFloat(y) }
        fun touch(action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) = send {
            it.writeByte(OP_TOUCH_FINGERS); it.writeInt(action); it.writeByte(ids.size)
            for (i in ids.indices) { it.writeInt(ids[i]); it.writeFloat(xs[i]); it.writeFloat(ys[i]) }
        }
        fun key(code: Int) = send { it.writeByte(OP_KEY); it.writeInt(code) }
        fun launch(component: String) = send { it.writeByte(OP_LAUNCH); it.writeUTF(component) }
        fun launchAt(component: String, l: Int, t: Int, r: Int, b: Int) = send {
            it.writeByte(OP_LAUNCH_AT); it.writeUTF(component)
            it.writeInt(l); it.writeInt(t); it.writeInt(r); it.writeInt(b)
        }
        fun clearApps() = send { it.writeByte(OP_CLEAR_APPS) }
        fun appsTouch(on: Boolean) = send { it.writeByte(OP_APPS_TOUCH); it.writeBoolean(on) }
        fun appsArea(x: Int, y: Int, w: Int, h: Int) = send {
            it.writeByte(OP_APPS_AREA); it.writeInt(x); it.writeInt(y); it.writeInt(w); it.writeInt(h)
        }
        fun splitArea(x: Int, y: Int, w: Int, h: Int) = send {
            it.writeByte(OP_SPLIT_AREA); it.writeInt(x); it.writeInt(y); it.writeInt(w); it.writeInt(h)
        }
        fun launchSplit(component: String) = send { it.writeByte(OP_LAUNCH_SPLIT); it.writeUTF(component) }
        fun touchHole(x: Int, y: Int, w: Int, h: Int) = send {
            it.writeByte(OP_TOUCH_HOLE); it.writeInt(x); it.writeInt(y); it.writeInt(w); it.writeInt(h)
        }
        fun followPhone() = send { it.writeByte(OP_FOLLOW_PHONE) }

        /** Asks the helper whether the phone takes its touches. Only on a connection that shows no video. */
        fun checkTouch(): Boolean? = runCatching {
            synchronized(output) {
                output.writeByte(OP_CHECK_TOUCH)
                output.flush()
            }
            socket.soTimeout = 3_000
            var answer: Boolean? = null
            while (answer == null) {
                when (input.readByte().toInt()) {
                    MSG_TOUCH_CHECK -> answer = input.readBoolean()
                    MSG_LOG -> input.readUTF()
                    MSG_PONG -> Unit
                    else -> error("unexpected message")
                }
            }
            answer
        }.getOrNull()
        fun usbKick(on: Boolean) = send { it.writeByte(OP_USB_KICK); it.writeBoolean(on) }
        fun relayTouch(on: Boolean) = send { it.writeByte(OP_RELAY_TOUCH); it.writeBoolean(on) }
        fun stopVideo() = send { it.writeByte(OP_STOP) }

        /** Reads helper messages until the connection ends. Call from a dedicated thread. */
        fun readLoop(
            onDisplay: (Int) -> Unit,
            onFrame: (ByteArray, Boolean, Boolean) -> Unit,
            onLog: (String) -> Unit,
            onTouch: (display: Int, action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) -> Unit = { _, _, _, _, _ -> },
            onKey: (Int) -> Unit = {},
        ) {
            try {
                while (!closed) {
                    when (input.readByte().toInt()) {
                        MSG_DISPLAY -> onDisplay(input.readInt())
                        MSG_FRAME -> {
                            val flags = input.readByte().toInt()
                            val data = ByteArray(input.readInt())
                            input.readFully(data)
                            onFrame(data, flags and 1 != 0, flags and 2 != 0)
                        }
                        MSG_LOG -> onLog(input.readUTF())
                        MSG_PONG -> Unit
                        MSG_TOUCH -> {
                            val display = input.readInt(); val action = input.readInt()
                            val n = input.readUnsignedByte()
                            val ids = IntArray(n); val xs = FloatArray(n); val ys = FloatArray(n)
                            for (i in 0 until n) { ids[i] = input.readInt(); xs[i] = input.readFloat(); ys[i] = input.readFloat() }
                            onTouch(display, action, ids, xs, ys)
                        }
                        MSG_KEY -> onKey(input.readInt())
                        else -> break
                    }
                }
            } catch (_: Exception) {
            } finally {
                close()
            }
        }

        /** Closes once what was already sent (say a final stop) has gone out. */
        fun close() {
            if (closed) return
            closed = true
            runCatching { sender.execute { runCatching { socket.close() } } }
                .onFailure { runCatching { socket.close() } }
            sender.shutdown()
        }
    }
}
