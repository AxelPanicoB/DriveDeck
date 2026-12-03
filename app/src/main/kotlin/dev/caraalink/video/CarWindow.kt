package dev.caraalink.video

import android.app.Dialog
import android.content.Context
import android.os.Build
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager

/**
 * A full-screen window on the car display.
 *
 * On a display of our own it is a presentation, built the way
 * [android.app.Presentation] builds itself. On the car apps helper's display
 * Android refuses presentations from us, so there it is a window of
 * [CarHostActivity], which the helper opens on that display first.
 */
abstract class CarWindow(base: Context, display: Display) :
    Dialog(contextFor(base, display), 0) {

    /** Whether this window lives in [CarHostActivity] rather than being a presentation. */
    val hosted: Boolean = CarHostActivity.on(display.displayId) != null

    init {
        window?.apply {
            if (!hosted) setType(TYPE_PRESENTATION)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setGravity(Gravity.FILL)
        }
        setCanceledOnTouchOutside(false)
        setCancelable(false)
    }

    private companion object {
        /** WindowManager.LayoutParams.TYPE_PRESENTATION, hidden from the SDK: FIRST_SYSTEM_WINDOW + 37. */
        const val TYPE_PRESENTATION = 2037

        fun contextFor(base: Context, display: Display): Context {
            CarHostActivity.on(display.displayId)?.let { host ->
                return ContextThemeWrapper(host, presentationTheme(host))
            }
            val onDisplay = base.createDisplayContext(display)
            val windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                onDisplay.createWindowContext(TYPE_PRESENTATION, null)
            } else {
                onDisplay
            }
            return ContextThemeWrapper(windowContext, presentationTheme(base))
        }

        fun presentationTheme(context: Context): Int {
            val value = TypedValue()
            context.theme.resolveAttribute(android.R.attr.presentationTheme, value, true)
            return value.resourceId
        }
    }
}
