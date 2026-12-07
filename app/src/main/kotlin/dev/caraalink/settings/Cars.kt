package dev.caraalink.settings

import android.content.Context
import androidx.preference.PreferenceManager
import dev.caraalink.R

/**
 * The driver's cars. Each one has its own profile (brand, model, paint) and its own "Mi carro" records (fuel,
 * service, plate, papers, policy, tyres); one is selected and everything on screen is about that one.
 *
 * Car "0" is the one from before there could be several: it keeps the original keys and files, so nothing moves.
 */
object Cars {
    const val FIRST = "0"

    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

    /** Set while the reminders go through every car; null means the selected one. */
    private val override = ThreadLocal<String?>()

    fun ids(context: Context): List<String> =
        prefs(context).getString("cars", null)?.split(',')?.filter { it.isNotBlank() }?.ifEmpty { null } ?: listOf(FIRST)

    fun current(context: Context): String {
        override.get()?.let { return it }
        val ids = ids(context)
        return prefs(context).getString("car_current", null)?.takeIf { it in ids } ?: ids.first()
    }

    fun select(context: Context, id: String) {
        if (id in ids(context)) prefs(context).edit().putString("car_current", id).apply()
    }

    /** A new, empty car; it becomes the selected one. */
    fun add(context: Context): String {
        val ids = ids(context)
        val next = ((ids.mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0) + 1).toString()
        prefs(context).edit().putString("cars", (ids + next).joinToString(",")).putString("car_current", next).apply()
        return next
    }

    /** Deletes the car and everything recorded for it. The last car can't be removed. */
    fun remove(context: Context, id: String) {
        val ids = ids(context)
        if (id !in ids || ids.size <= 1) return
        val left = ids - id
        val s = suffix(id)
        prefs(context).edit()
            .putString("cars", left.joinToString(","))
            .putString("car_current", if (current(context) == id) left.first() else current(context))
            .remove("car_brand$s").remove("car_model$s").remove("car_paint$s")
            .apply()
        with(id) {
            Garage.policyFiles(context).forEach { it.delete() }
            Garage.serviceDir(context).listFiles()?.filter { it.isFile }?.forEach { it.delete() }
            if (id != FIRST) { Garage.policyDir(context).delete(); Garage.serviceDir(context).delete() }
        }
        // clear(), not deleteSharedPreferences: Android keeps the old values in memory after a delete.
        context.getSharedPreferences(Garage.prefsName(id), Context.MODE_PRIVATE).edit().clear().apply()
    }

    /** Runs [block] as if [id] were the selected car (on this thread only). */
    fun <T> with(id: String, block: () -> T): T {
        val old = override.get()
        override.set(id)
        try {
            return block()
        } finally {
            override.set(old)
        }
    }

    /** Key suffix for this car's profile; "" for the first one. */
    fun suffix(id: String) = if (id == FIRST) "" else "_$id"

    /** "Geely Emgrand", or "Carro 2" while the driver hasn't said which. */
    fun name(context: Context, id: String): String =
        with(id) { CarProfile.get(context)?.title } ?: context.getString(R.string.cars_unnamed, ids(context).indexOf(id) + 1)
}
