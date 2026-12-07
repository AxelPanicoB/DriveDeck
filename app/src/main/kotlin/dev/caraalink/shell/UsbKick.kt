package dev.caraalink.shell

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Runs inside the helper (shell user). With the cable in, the car is the USB host and has to ask for accessory
 * mode itself; some head units sometimes never do (seen on a QDLink 2.0: data connected for minutes, no request).
 * Unplugging and plugging the cable wakes them up. This does the same without touching the cable: if the phone
 * has been connected to a host for [WAIT_MS] and no accessory came, it resets the phone's USB once, then once
 * more, then leaves a notification asking to replug. All of it goes to the helper log (CarShell.LOG_FILE).
 *
 * A computer is a USB host too: it gets at most the same two resets per plug (a short blip). DriveDeck's
 * Settings can turn it off ([enabled], sent with OP_USB_KICK).
 */
object UsbKick {
    @Volatile var enabled = true
    /** True while a car session is showing video: never touch the USB then. */
    @Volatile var busy: () -> Boolean = { false }

    private const val POLL_MS = 3_000L
    private const val WAIT_MS = 12_000L
    /** Cable out for this long: really unplugged, start counting again. */
    private const val UNPLUGGED_MS = 4_000L
    private const val MAX_KICKS = 2
    private const val NOTIFY_TAG = "drivedeck_usb"

    private var pluggedAt = 0L
    private var waitFrom = 0L
    private var offSince = 0L
    /** The last "accessory start" line of the USB event log when the cable went in: a new one means the car asked. */
    private var baseline: String? = null
    private var kicks = 0
    private var done = false

    fun start() {
        Thread({
            log("watching the USB")
            while (true) {
                runCatching { tick(System.currentTimeMillis()) }.onFailure { log("tick failed: $it") }
                Thread.sleep(POLL_MS)
            }
        }, "usb-kick").apply { isDaemon = true }.start()
    }

    /**
     * Seen on a POCO with a QDLink 2.0 (2026-12-06): the gadget was CONFIGURED for 8 s, the car didn't ask, then the
     * phone set its functions to none and the gadget stayed DISCONNECTED with the cable still in. So we follow the
     * cable (the Type-C port: connected, data role device), not the gadget state.
     */
    private fun tick(now: Long) {
        val usb = run("dumpsys", "usb")
        if (!cableIn(usb)) {
            if (pluggedAt != 0L) {
                if (offSince == 0L) offSince = now
                if (now - offSince >= UNPLUGGED_MS) {
                    if (kicks > 0) log("cable out after $kicks reset(s)")
                    pluggedAt = 0
                    cancelNotice()
                }
            }
            return
        }
        offSince = 0
        if (pluggedAt == 0L) {
            pluggedAt = now
            waitFrom = now
            baseline = lastStart(usb)
            kicks = 0
            done = false
            return
        }
        if (done) return
        if (lastStart(usb) != baseline || accessoryActive(usb)) {
            if (kicks > 0) log("car asked for the accessory after $kicks reset(s)")
            done = true
            cancelNotice()
            return
        }
        if (!enabled || busy() || now - waitFrom < WAIT_MS) return
        // Without the USB event history we can't tell whether the car asked: never reset blind, it could cut a
        // working session.
        if ("USB UEVENT" !in usb) {
            done = true
            log("this phone shows no USB event history: not resetting")
            return
        }
        if (kicks < MAX_KICKS) {
            kicks++
            log("cable in ${(now - pluggedAt) / 1000} s, the car never asked (gadget ${kernelState(usb)}): USB reset $kicks/$MAX_KICKS")
            reset()
            waitFrom = System.currentTimeMillis()
        } else {
            done = true
            log("still no request after $MAX_KICKS resets: asking the driver to replug")
            notice()
        }
    }

    // --- what "dumpsys usb" says ---

    /** The Type-C port has something plugged in that is the USB host (a car, a computer); a wall charger isn't. */
    private fun cableIn(usb: String): Boolean {
        val port = usb.substringAfter("port_manager", "")
        val status = port.substringAfter("status={", "").take(400)
        return Regex("\\bconnected=true").containsMatchIn(status) && Regex("data_role=device").containsMatchIn(status)
    }

    /** The phone is in accessory mode right now (a car or other head unit is talking to it). */
    private fun accessoryActive(usb: String): Boolean {
        val handler = usb.substringAfter("handler={", "").substringBefore("USB Event")
        return "current_accessory" in handler || Regex("current_functions=[^\n]*accessory").containsMatchIn(handler)
    }

    private fun lastStart(usb: String): String? = usb.lineSequence().lastOrNull { "ACCESSORY=START" in it }?.trim()

    private fun kernelState(usb: String): String = Regex("kernel_state=(\\w+)").find(usb)?.groupValues?.get(1) ?: "?"

    private fun reset() {
        // Android 12+: a real re-enumeration, as if the cable came out and went back in.
        val said = run("svc", "usb", "resetUsbGadget")
        log("svc usb resetUsbGadget: ${said.ifEmpty { "ok" }.take(200)}")
        if (said.contains("Unknown", ignoreCase = true) || said.contains("usage", ignoreCase = true) || said.contains("Error", ignoreCase = true)) {
            // Older phones: setting the functions again also makes the gadget re-enumerate on most of them.
            val again = run("svc", "usb", "setFunctions")
            log("svc usb setFunctions: ${again.ifEmpty { "ok" }.take(200)}")
        }
    }

    private fun notice() {
        val said = run(
            "cmd", "notification", "post", "-S", "bigtext", "-t", "DriveDeck: el carro no pidió la conexión",
            NOTIFY_TAG,
            "¿Estás en el carro? Desconecta y vuelve a conectar el cable. Si sigue igual, apaga el carro un minuto y vuelve a prenderlo.",
        )
        if (said.isNotEmpty()) log("notification: ${said.take(200)}")
    }

    private fun cancelNotice() {
        run("cmd", "notification", "cancel", NOTIFY_TAG)
    }

    private fun run(vararg args: String): String = runCatching {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text.trim()
    }.getOrElse { it.toString() }

    private fun log(message: String) {
        System.err.println("${SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date())} usb-kick: $message")
        System.err.flush()
    }
}
