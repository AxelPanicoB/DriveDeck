package dev.caraalink.video

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * While a phone app fills the car screen: a small pill on the left edge
 * with Home (back to the car home screen) and Back (for the app). It floats
 * over the app as an overlay window, which the helper allows us to draw;
 * it only takes its own touches, everything else goes to the app underneath.
 */
class CarAppBar(
    context: Context,
    display: Display,
    private val onHome: () -> Unit,
    private val onBack: () -> Unit,
) : Dialog(context.createDisplayContext(display), 0) {

    init {
        window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(200, 20, 24, 32))
                cornerRadius = dp(30).toFloat()
            }
            addView(button("⌂") { onHome() })
            addView(button("←") { onBack() }, LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(8) })
        }
        setContentView(pill)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setFormat(PixelFormat.TRANSLUCENT)
            setLayout(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.START or Gravity.CENTER_VERTICAL)
            attributes = attributes.apply { x = dp(8) }
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
    }

    private fun button(symbol: String, onClick: () -> Unit) = TextView(context).apply {
        text = symbol
        textSize = 26f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(60, 255, 255, 255))
        }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()
}
