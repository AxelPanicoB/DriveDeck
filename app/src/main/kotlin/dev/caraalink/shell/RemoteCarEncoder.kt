package dev.caraalink.shell

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import dev.caraalink.video.CarEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The car's video when car apps mode is on: [CarShellServer] owns the
 * display and the encoder, this side only forwards its frames and the
 * driver's touches. [display] is the car display, once [start] returns.
 */
class RemoteCarEncoder(
    private val context: Context,
    override val width: Int,
    override val height: Int,
    private val dpi: Int,
    private val fps: Int,
    private val bitRate: Int,
    private val capFps: Boolean,
    private val onFrame: (data: ByteArray, isConfig: Boolean, isKey: Boolean) -> Unit,
    private val log: (String) -> Unit,
) : CarEncoder {

    private var client: CarShell.Client? = null
    var display: Display? = null
        private set

    override fun start() {
        val c = CarShell.Client.open(context) ?: error("car apps helper not running")
        client = c
        val got = CountDownLatch(1)
        var id = -1
        var blocked = false // set before onDisplay on the read thread; the latch makes it visible here
        Thread({
            c.readLoop(
                onDisplay = { id = it; got.countDown() },
                onFrame = onFrame,
                onLog = { if (it == CarShell.INPUT_BLOCKED) blocked = true; log("helper: $it") },
                onTouch = { display, action, ids, xs, ys -> played(dev.caraalink.service.CarTouchService.instance)?.touch(display, action, ids, xs, ys) },
                onKey = { code -> if (code == android.view.KeyEvent.KEYCODE_BACK) played(dev.caraalink.service.CarTouchService.instance)?.back() },
            )
            got.countDown()
        }, "car-shell-read").start()
        c.startVideo(width, height, dpi, fps, bitRate, capFps)
        if (!got.await(5, TimeUnit.SECONDS) || id < 0) {
            c.close()
            error("car apps helper gave no display")
        }
        // The helper says so before the display, on the same stream: already known here.
        if (blocked) {
            // DriveDeck's accessibility service can play the touches instead, without the phone's permission.
            val touch = dev.caraalink.service.CarTouchService
            if (touch.supported && touch.enabled(context)) {
                // On in Settings isn't enough: after DriveDeck crashes, Android leaves the service off
                // ("Not working") until the driver turns it off and on. A car screen nobody can touch is worse.
                repeat(30) { if (touch.instance == null) Thread.sleep(100) }
                if (touch.instance == null) {
                    log("accessibility on in Settings but not running (crashed earlier?): using the normal car screen")
                    c.close()
                    throw TouchBlocked(stuck = true)
                }
                log("touch through accessibility")
                c.relayTouch(true)
                viaAccessibility = true
            } else {
                c.close()
                throw TouchBlocked()
            }
        }
        // The new display reaches this process's DisplayManager a moment later.
        val dm = context.getSystemService(DisplayManager::class.java)
        repeat(40) {
            dm.getDisplay(id)?.let { display = it; return }
            Thread.sleep(50)
        }
        c.close()
        error("car display $id not visible to the app")
    }

    /** Touches go through DriveDeck's accessibility service, since the phone refuses the helper's. */
    @Volatile var viaAccessibility = false
        private set
    private var missed = 0

    /** [service], or null with a note in the log (a few times) when it isn't connected. */
    private fun played(service: dev.caraalink.service.CarTouchService?) = service.also {
        if (it == null && missed++ < 3) log("touch dropped: accessibility service not connected")
    }

    /** The phone refuses our touches (Xiaomi: "USB debugging (Security settings)" off). Trying again won't help. */
    class TouchBlocked(val stuck: Boolean = false) : Exception("the phone blocks touches from the car")

    val alive: Boolean get() = client?.closed == false

    override fun requestKeyFrame() { client?.requestKeyFrame() }

    fun touch(action: Int, x: Float, y: Float) { client?.touch(action, x, y) }

    fun touch(action: Int, ids: IntArray, xs: FloatArray, ys: FloatArray) { client?.touch(action, ids, xs, ys) }

    fun key(code: Int) { client?.key(code) }

    fun launch(component: String) { client?.launch(component) }

    /** Opens [component] as a window filling [bounds] of the car display. */
    fun launchAt(component: String, bounds: android.graphics.Rect) {
        client?.launchAt(component, bounds.left, bounds.top, bounds.right, bounds.bottom)
    }

    fun clearApps() { client?.clearApps() }

    fun appsTouch(on: Boolean) { client?.appsTouch(on) }

    /** Where the car screen shows the phone apps, or null when it shows none. */
    fun appsArea(area: android.graphics.Rect?) {
        if (area == null) client?.appsArea(0, 0, 0, 0) else client?.appsArea(area.left, area.top, area.width(), area.height())
    }

    /** Split screen: where the second apps pane is, or null when the split is closed. */
    fun splitArea(area: android.graphics.Rect?) {
        if (area == null) client?.splitArea(0, 0, 0, 0) else client?.splitArea(area.left, area.top, area.width(), area.height())
    }

    fun launchSplit(component: String) { client?.launchSplit(component) }

    /** A spot over the apps area whose touches stay with our screen, or null for none. */
    fun touchHole(area: android.graphics.Rect?) {
        if (area == null) client?.touchHole(0, 0, 0, 0) else client?.touchHole(area.left, area.top, area.width(), area.height())
    }

    fun followPhone() { client?.followPhone() }

    override fun release() {
        client?.stopVideo()
        client?.close()
        client = null
    }
}
