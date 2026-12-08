package dev.caraalink.video

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.os.Bundle
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager

/** A car screen that can also be shown inside [CarHostActivity]; it hears when it appears and goes there. */
interface HostedScreen {
    fun onHostedStart()
    fun onHostedStop()
}

/**
 * Car apps mode: an empty full-screen activity the helper opens on its car
 * display, so our car screens have somewhere to live there (see [host]).
 * Never meant for the phone screen: it closes if it ever lands there.
 */
class CarHostActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (displayId() == Display.DEFAULT_DISPLAY) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(View(this).apply { setBackgroundColor(Color.BLACK) })
        current = this
        fireReady()
    }

    /**
     * Opened again while already up. After an update with the cable still in, Android brought back the old
     * car task on the new car display before we asked for it: no onCreate then, so the car screen stayed
     * black. Count this instance as the host and show the car screens here.
     */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (displayId() == Display.DEFAULT_DISPLAY) return
        current = this
        fireReady()
    }

    override fun onResume() {
        super.onResume()
        // The car display went away and Android moved us to the phone.
        if (displayId() == Display.DEFAULT_DISPLAY) return finish()
        current = this
        fireReady()
    }

    private fun fireReady() {
        val ready = onReady
        onReady = null
        ready?.invoke()
    }

    private var shown: Dialog? = null

    /** Shows [screen]'s content here instead of in its own window, which Android refuses on this display. */
    fun host(screen: Dialog) {
        (shown as? HostedScreen)?.onHostedStop()
        screen.create()
        val content = screen.findViewById<ViewGroup>(android.R.id.content)
        val view = content.getChildAt(0)
        content.removeView(view)
        setContentView(view)
        shown = screen
        (screen as? HostedScreen)?.onHostedStart()
    }

    /** Shows [view] (the car home screen), which may have been here before. */
    fun show(view: View) {
        if (view.parent != null && view.rootView === window.decorView.rootView && shown == null) return
        (shown as? HostedScreen)?.onHostedStop()
        shown = null
        (view.parent as? ViewGroup)?.removeView(view)
        setContentView(view)
    }

    override fun onDestroy() {
        (shown as? HostedScreen)?.onHostedStop()
        shown = null
        if (current === this) current = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun displayId(): Int = windowManager.defaultDisplay.displayId

    companion object {
        @Volatile private var current: CarHostActivity? = null

        /** Runs once on the main thread when the next host activity starts. */
        @Volatile var onReady: (() -> Unit)? = null

        /** The host activity on [displayId], if one is open there. */
        fun on(displayId: Int): CarHostActivity? =
            current?.takeIf { !it.isFinishing && !it.isDestroyed && it.displayId() == displayId }

        fun close() {
            current?.finish()
            current = null
            onReady = null
        }
    }
}
