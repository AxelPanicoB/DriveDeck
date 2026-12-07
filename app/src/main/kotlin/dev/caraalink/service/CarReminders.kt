package dev.caraalink.service

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.caraalink.MainActivity
import dev.caraalink.R
import dev.caraalink.settings.CarRules
import dev.caraalink.settings.Cars
import dev.caraalink.settings.Garage
import dev.caraalink.settings.Holo
import dev.caraalink.settings.RestReason
import dev.caraalink.settings.feeName
import dev.caraalink.ui.dueDetail
import dev.caraalink.ui.dueTitle
import java.util.Calendar

/**
 * The "Mi carro" reminders: next service, Hoy No Circula tomorrow, verification, insurance, tenencia and tyre
 * pressure. Each one pops up once per stage (soon, then due). Checked when the app opens, when the phone
 * leaves the car, and every evening by an inexact alarm (no exact-alarm permission needed).
 */
object CarReminders {
    private const val CHANNEL = "service"
    const val EXTRA_OPEN_GARAGE = "open_garage"
    const val EXTRA_CAR = "car"
    private const val DAY = 24 * 60 * 60 * 1000L
    private const val SOON_DAYS = 15
    private const val EVENING_HOUR = 19

    private class Alert(val id: Int, val tag: String, val title: String, val text: String, val car: String = Cars.FIRST)

    /** Every car's reminders; with more than one, each title says which car, and tapping it opens that car. */
    fun check(context: Context, now: Long = System.currentTimeMillis()) {
        schedule(context)
        val ids = Cars.ids(context)
        ids.forEachIndexed { i, car ->
            val alerts = Cars.with(car) { alertsFor(context, now) }
            val name = if (ids.size > 1) Cars.name(context, car) + ": " else ""
            // The first car keeps its ids and tags, so nothing already shown pops up again.
            alerts.forEach { a ->
                notifyOnce(context, Alert(a.id + 100 * car.toInt(), if (car == Cars.FIRST) a.tag else "$car:${a.tag}", name + a.title, a.text, car))
            }
        }
    }

    private fun alertsFor(c: Context, now: Long): List<Alert> {
        val alerts = mutableListOf<Alert>()
        // Service.
        Garage.service(c)?.let { plan ->
            val due = Garage.due(c, now) ?: return@let
            val stage = if (due.overdue) "over" else if (due.soon) "soon" else return@let
            alerts += Alert(21, "svc:${plan.lastAt}:$stage", c.getString(R.string.garage_notif_title, dueTitle(c, due)),
                dueDetail(c, due) + " · " + c.getString(R.string.garage_tires_rotate_short))
        }
        val plate = Garage.plate(c)
        // Hoy No Circula: the evening before.
        if (plate != null && plate.state.hnc) {
            val tomorrow = Calendar.getInstance().apply { timeInMillis = now + DAY }
            val reason = CarRules.rests(plate, tomorrow)
            if (reason != null && Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY) >= 15) {
                val key = "${tomorrow.get(Calendar.YEAR)}-${tomorrow.get(Calendar.DAY_OF_YEAR)}"
                alerts += Alert(22, "hnc:$key", c.getString(R.string.hnc_notif_title),
                    c.getString(if (reason == RestReason.SATURDAY) R.string.hnc_notif_saturday else R.string.hnc_notif_weekday))
            }
        }
        // Verification.
        if (plate != null && plate.holo != Holo.H00) {
            val period = CarRules.verifyPeriod(plate, Calendar.getInstance().apply { timeInMillis = now })
            if (period != null && Garage.verified(c) != period.id && now >= period.startsAt) {
                val daysLeft = ((period.endsAt - now) / DAY).toInt()
                val stage = if (daysLeft <= SOON_DAYS) "end" else "open"
                alerts += Alert(23, "ver:${period.id}:$stage", c.getString(R.string.verify_notif_title),
                    c.getString(R.string.verify_notif_body, dateText(c, period.endsAt)))
            }
        }
        // Policy renewal, tenencia/refrendo and (outside the megalópolis) verification: dates the driver typed.
        listOf(Garage.INSURANCE to 24, Garage.TENENCIA to 25, Garage.VERIFY to 27).forEach { (key, id) ->
            val at = Garage.paper(c, key)
            if (at <= 0) return@forEach
            val daysLeft = Math.floorDiv(at - now, DAY).toInt()
            val stage = if (daysLeft < 0) "over" else if (daysLeft <= SOON_DAYS) "soon" else return@forEach
            val name = when (key) {
                Garage.INSURANCE -> c.getString(R.string.paper_insurance_lower)
                Garage.VERIFY -> c.getString(R.string.paper_verify_lower)
                else -> plate?.state?.feeName?.lowercase() ?: c.getString(R.string.paper_tenencia_lower)
            }
            alerts += Alert(id, "$key:$at:$stage",
                c.getString(if (stage == "over") R.string.paper_notif_over else R.string.paper_notif_soon, name),
                c.getString(R.string.paper_notif_body, dateText(c, at)))
        }
        // Tyre pressure, once the driver has checked it a first time.
        val pressure = Garage.pressureAt(c)
        if (pressure > 0 && now - pressure >= Garage.PRESSURE_DAYS * DAY) {
            alerts += Alert(26, "press:$pressure", c.getString(R.string.tires_notif_title), c.getString(R.string.tires_notif_body))
        }
        return alerts
    }

    private fun notifyOnce(context: Context, a: Alert) {
        val prefs = context.getSharedPreferences("garage_alerts", Context.MODE_PRIVATE)
        if (prefs.getString(a.id.toString(), null) == a.tag) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.garage_channel), NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(
                context, a.id,
                Intent(context, MainActivity::class.java).putExtra(EXTRA_OPEN_GARAGE, true).putExtra(EXTRA_CAR, a.car).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_bridge)
                .setContentTitle(a.title)
                .setContentText(a.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(a.text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            nm.notify(a.id, n)
            prefs.edit().putString(a.id.toString(), a.tag).apply()
        }
    }

    /** Next evening at 19:00, inexact: Android may move it a bit, which is fine for "mañana no circulas". */
    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java) ?: return
        val next = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, EVENING_HOUR); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        val pi = PendingIntent.getBroadcast(context, 0, Intent(context, Receiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi) }
    }

    private fun dateText(context: Context, t: Long) =
        android.text.format.DateFormat.format(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), "d MMMM"), t).toString()

    /** The evening alarm, after a restart and after an update: check, and set the next one. */
    class Receiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            check(context.applicationContext)
        }
    }
}
