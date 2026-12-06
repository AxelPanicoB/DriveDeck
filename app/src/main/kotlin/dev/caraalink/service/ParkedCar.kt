package dev.caraalink.service

import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.os.SystemClock
import dev.caraalink.aa.NightMode
import dev.caraalink.diagnostics.DiagnosticLogger
import java.util.Locale

/**
 * "¿Dónde me estacioné?": where the phone was when the car let go of it. Kept on the phone only, never logged or
 * sent anywhere; Home shows it with a way to walk back.
 */
object ParkedCar {

    data class Spot(val lat: Double, val lon: Double, val at: Long)

    /** The car screens' own GPS fix, fresher than anything the phone has saved while it sat in its holder. */
    @Volatile var fix: Location? = null

    private fun prefs(context: Context) = context.getSharedPreferences("parked_car", Context.MODE_PRIVATE)

    /** At the car's goodbye: the newest fix that is still recent enough to be where the car stands. */
    fun save(context: Context) {
        val log = DiagnosticLogger(context, "parked")
        val where = listOfNotNull(fix, NightMode.lastLocation(context))
            .filter { ageMs(it) < MAX_FIX_AGE_MS }
            .minByOrNull { ageMs(it) }
        if (where == null) {
            log.log("no recent location: parking spot not saved")
            return
        }
        prefs(context).edit()
            .putString("lat", where.latitude.toString())
            .putString("lon", where.longitude.toString())
            .putLong("at", System.currentTimeMillis())
            .apply()
        // Only that it happened: the place itself stays out of the logs.
        log.log("parking spot saved (fix ${ageMs(where) / 1000}s old, ±${where.accuracy.toInt()} m)")
    }

    fun get(context: Context): Spot? {
        val p = prefs(context)
        val lat = p.getString("lat", null)?.toDoubleOrNull() ?: return null
        val lon = p.getString("lon", null)?.toDoubleOrNull() ?: return null
        val at = p.getLong("at", 0L)
        if (System.currentTimeMillis() - at > SHOW_FOR_MS) return null
        return Spot(lat, lon, at)
    }

    fun clear(context: Context) = prefs(context).edit().clear().apply()

    /** Walking directions in Google Maps; any map app otherwise. */
    fun directions(context: Context, spot: Spot): Intent {
        val ll = String.format(Locale.US, "%.6f,%.6f", spot.lat, spot.lon)
        val walk = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$ll&mode=w")).setPackage("com.google.android.apps.maps")
        return if (walk.resolveActivity(context.packageManager) != null) walk
        else Intent(Intent.ACTION_VIEW, Uri.parse("geo:$ll?q=$ll"))
    }

    private fun ageMs(l: Location) = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000

    /** A fix older than this may be from before the last turn into the parking lot. */
    private const val MAX_FIX_AGE_MS = 5 * 60_000L
    /** After two days the card is just clutter. */
    private const val SHOW_FOR_MS = 48 * 60 * 60_000L
}
