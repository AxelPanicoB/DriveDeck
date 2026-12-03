package dev.caraalink.link

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import org.json.JSONObject

/**
 * QDLink app messages (5A5A msgType 13, `{"AppID","FunctionID","Para"}`)
 * the car sends on its own, documented by qdauto's protocol notes
 * (docs/protocol/03-control-input.md, facts only):
 * - `Global/DarkModeOn` `{DarkModeOn:int}`: the car's own day/night theme.
 *   Android Auto's night mode follows it while connected, instead of the
 *   sun's position.
 * - `Music/PlayControl|PlayControlPlay|PlayControlPause|Prev|Next|MuteControl`:
 *   steering wheel / head unit media buttons, turned into the same media key
 *   events any Bluetooth remote sends.
 */
object CarSignals {

    /** The car's theme, null until it says (or on a car that never does). */
    @Volatile var darkMode: Boolean? = null
        private set

    @Volatile private var appContext: Context? = null

    /** The application context, once the car service has started. */
    val context: Context? get() = appContext

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** A new car connection starts from nothing. */
    fun reset() {
        darkMode = null
    }

    /** Returns a short description for the log, or null if the message isn't one of ours. */
    fun onAppMessage(msg: JSONObject): String? {
        val para = msg.optJSONObject("Para") ?: JSONObject()
        return when (msg.optString("AppID")) {
            "Global" -> if (msg.optString("FunctionID") == "DarkModeOn") {
                darkMode = para.optInt("DarkModeOn") == 1
                "car dark mode = $darkMode"
            } else null
            "Music" -> musicKey(msg.optString("FunctionID"))
            else -> null
        }
    }

    private fun musicKey(function: String): String? {
        val am = appContext?.getSystemService(AudioManager::class.java) ?: return null
        if (function == "MuteControl") {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
            return "car mute toggle"
        }
        val code = when (function) {
            "PlayControl" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "PlayControlPlay" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "PlayControlPause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "Prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "Next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            else -> return null
        }
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        return "car media key $function"
    }
}
