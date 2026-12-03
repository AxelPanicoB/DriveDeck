package dev.caraalink.video

import android.content.Context
import dev.caraalink.R
import dev.caraalink.aa.NightMode
import dev.caraalink.settings.AppSettings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Current weather for the car's home screen, from Open-Meteo (free, no
 * account). Only a location rounded to two decimals (~1 km) is sent, at
 * most every 30 minutes, and only while the dashboard is on screen.
 */
object DashWeather {

    data class Now(val tempC: Int, val code: Int, val isDay: Boolean)

    @Volatile var latest: Now? = null
        private set
    @Volatile private var fetchedAt = 0L
    @Volatile private var fetching = false

    /** Starts a background refresh if the last one is old; [done] runs on that thread. */
    fun refreshIfStale(context: Context, done: () -> Unit) {
        if (!AppSettings.dashWeather(context)) return
        val now = System.currentTimeMillis()
        if (fetching || now - fetchedAt < if (latest == null) RETRY_MS else MAX_AGE_MS) return
        val where = NightMode.lastLocation(context) ?: return
        fetching = true
        fetchedAt = now
        Thread({
            try {
                val lat = String.format(Locale.US, "%.2f", where.latitude)
                val lon = String.format(Locale.US, "%.2f", where.longitude)
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code,is_day")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                }
                val body = conn.inputStream.use { it.bufferedReader().readText() }
                conn.disconnect()
                val current = JSONObject(body).getJSONObject("current")
                latest = Now(
                    current.getDouble("temperature_2m").roundToInt(),
                    current.getInt("weather_code"),
                    current.optInt("is_day", 1) == 1,
                )
                done()
            } catch (_: Exception) {
                // No signal or no internet: keep the last reading, try again later.
            } finally {
                fetching = false
            }
        }, "dash-weather").start()
    }

    /** WMO weather code → short Spanish/English description. */
    fun describe(code: Int): Int = when (code) {
        0 -> R.string.weather_clear
        1, 2 -> R.string.weather_partly
        3 -> R.string.weather_cloudy
        45, 48 -> R.string.weather_fog
        in 51..57 -> R.string.weather_drizzle
        in 61..67, in 80..82 -> R.string.weather_rain
        in 71..77, 85, 86 -> R.string.weather_snow
        in 95..99 -> R.string.weather_storm
        else -> R.string.weather_cloudy
    }

    /** A plain symbol for the code (drawn as text, no image assets). */
    fun symbol(code: Int, isDay: Boolean): String = when (code) {
        0 -> if (isDay) "☀" else "☾"
        1, 2 -> "⛅"
        3, 45, 48 -> "☁"
        in 51..67, in 80..82 -> "☂"
        in 71..77, 85, 86 -> "❄"
        in 95..99 -> "⚡"
        else -> "☁"
    }

    private const val MAX_AGE_MS = 30 * 60_000L
    private const val RETRY_MS = 2 * 60_000L
}
