package dev.caraalink.video

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Display
import android.view.View
import android.view.WindowManager

/**
 * Car apps mode: an empty full-screen activity the helper opens on its car
 * display, so our car screens ([CarWindow]) have somewhere to live there.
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
        val ready = onReady
        onReady = null
        ready?.invoke()
    }

    override fun onResume() {
        super.onResume()
        // The car display went away and Android moved us to the phone.
        if (displayId() == Display.DEFAULT_DISPLAY) finish()
    }

    override fun onDestroy() {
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
