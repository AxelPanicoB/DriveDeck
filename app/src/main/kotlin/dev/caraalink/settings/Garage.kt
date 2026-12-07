package dev.caraalink.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * What went in the tank. In Mexico (NOM-016-CRE-2016) regular is at least 87 octane and premium at least 91;
 * the numbers on the pump can be higher.
 */
enum class FuelGrade { REGULAR, PREMIUM, DIESEL }

/**
 * One trip to the gas station: odometer when filling, litres, total paid, whether the tank was filled up, what went
 * in and where ([station] is whatever the driver calls it: "Pemex Juárez", "Shell de la casa"...).
 */
data class FuelFill(
    val at: Long, val odometer: Int, val liters: Double, val paid: Double, val full: Boolean = true,
    val grade: FuelGrade? = null, val station: String = "",
)

/** How a station (or a grade) did over the tanks filled there: km/l and money per km. */
data class StationStats(val name: String, val tanks: Int, val km: Int, val liters: Double, val costPerKm: Double?) {
    val kmPerLiter get() = km / liters
}

/** When the car was last serviced and how often its maker asks for it ("whichever comes first"). */
data class ServicePlan(val lastAt: Long, val lastKm: Int, val everyMonths: Int = DEFAULT_MONTHS, val everyKm: Int = DEFAULT_KM) {
    companion object {
        // Geely México (geelymexico.com, servicios de mantenimiento): every 10,000 km or 6 months, whichever
        // comes first. Other brands: the driver changes both.
        const val DEFAULT_MONTHS = 6
        const val DEFAULT_KM = 10_000
    }
}

/**
 * One full-to-full tank: when it ended, how far it went and on how many litres. The fuel burned is what went in at
 * the start, so [station], [grade] and [pricePerLiter] are the ones of the fill that started it.
 */
data class Tank(
    val endedAt: Long, val km: Int, val liters: Double, val paid: Double,
    val station: String = "", val grade: FuelGrade? = null, val pricePerLiter: Double? = null,
) {
    val kmPerLiter get() = km / liters
}

/** One calendar month of fill-ups (month is 0-based). */
data class FuelMonth(val year: Int, val month: Int, val liters: Double, val paid: Double, val kmPerLiter: Double?)

/**
 * How often each brand asks for a service in Mexico, "whichever comes first", from what each one publishes here
 * (checked 2026-12-06). [confirmed]: the brand (or its Mexican dealer, quoting the owner's manual) states both
 * numbers; otherwise it's the usual 10,000 km / 6 months and the screen says to check the warranty booklet.
 *  - Geely: geelymexico.com, servicios de mantenimiento: 10,000 km or 6 months.
 *  - Chirey (Chery): chirey.mx/servicios-de-mantenimiento: every 10,000 km or 6 months; first oil change at 5,000 km
 *    or 3 months; heavy or commercial use every 5,000 km or 3 months.
 *  - Changan: Changan Ismo Motors (Mexican dealer), quoting the owner's manual: 10,000 km or 6 months; severe use
 *    5,000 km or 3 months.
 *  - BAIC: Mexican dealers price a service every 10,000 km; no months published.
 *  - Livan, other brands: nothing published in Mexico.
 */
enum class ServiceSchedule(val brandId: String?, val months: Int, val km: Int, val confirmed: Boolean) {
    GEELY("geely", 6, 10_000, true),
    CHIREY("chery", 6, 10_000, true),
    CHANGAN("changan", 6, 10_000, true),
    BAIC("baic", 6, 10_000, false),
    OTHER(null, 6, 10_000, false);

    companion object {
        fun forBrand(brandId: String?) = entries.firstOrNull { it.brandId != null && it.brandId == brandId } ?: OTHER
    }
}

/** What was done at the shop. [MAINTENANCE] is the maker's scheduled service: it restarts the countdown. */
enum class ServiceJob { MAINTENANCE, OIL, BRAKES, TIRES, ALIGNMENT, BATTERY, OTHER }

/**
 * One visit to the shop, for the history (and the warranty, which asks for proof of the services): when, at what
 * km, what was done, what it cost, where, and the invoice ([files]: names in [Garage.serviceDir]).
 */
data class ServiceRecord(
    val at: Long, val km: Int, val jobs: Set<ServiceJob>, val cost: Double? = null, val place: String = "",
    val note: String = "", val files: List<String> = emptyList(),
)

/** What the screen shows about fuel: the last full-to-full reading and the average of all of them. */
data class FuelStats(val lastKmPerLiter: Double?, val avgKmPerLiter: Double?, val costPerKm: Double?, val spent30Days: Double)

/** The next service: by date, by km (when we know how far the car goes), and the one that comes first. */
data class ServiceDue(val byDate: Long, val kmLeft: Int?, val dueAt: Long, val daysLeft: Int) {
    val overdue get() = daysLeft < 0 || (kmLeft != null && kmLeft < 0)
    val soon get() = !overdue && (daysLeft <= SOON_DAYS || (kmLeft != null && kmLeft <= SOON_KM))

    companion object {
        const val SOON_DAYS = 14
        const val SOON_KM = 800
    }
}

/**
 * "Mi carro": fuel fills, odometer readings and the service plan. Everything stays on the phone, in its own
 * preferences file; nothing here goes into the logs.
 */
object Garage {
    private const val PREFS = "garage"
    private const val DAY = 24 * 60 * 60 * 1000L

    /** Each car has its own file; the first car keeps the original one. */
    fun prefsName(car: String) = if (car == Cars.FIRST) PREFS else "${PREFS}_$car"

    private fun prefs(context: Context) = context.getSharedPreferences(prefsName(Cars.current(context)), Context.MODE_PRIVATE)

    fun fills(context: Context): List<FuelFill> {
        val raw = prefs(context).getString("fills", null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                FuelFill(
                    o.getLong("at"), o.getInt("odo"), o.getDouble("l"), o.getDouble("paid"), o.optBoolean("full", true),
                    o.optString("grade").let { g -> FuelGrade.entries.firstOrNull { it.name == g } }, o.optString("st"),
                )
            }.sortedBy { it.odometer }
        }.getOrDefault(emptyList())
    }

    private fun saveFills(context: Context, fills: List<FuelFill>) {
        val a = JSONArray()
        fills.sortedBy { it.odometer }.forEach {
            val o = JSONObject().put("at", it.at).put("odo", it.odometer).put("l", it.liters).put("paid", it.paid).put("full", it.full)
            it.grade?.let { g -> o.put("grade", g.name) }
            if (it.station.isNotBlank()) o.put("st", it.station.trim())
            a.put(o)
        }
        prefs(context).edit().putString("fills", a.toString()).apply()
    }

    fun addFill(context: Context, fill: FuelFill) {
        saveFills(context, fills(context) + fill)
        noteOdometer(context, fill.odometer, fill.at)
    }

    fun removeFill(context: Context, fill: FuelFill) = saveFills(context, fills(context) - fill)

    fun service(context: Context): ServicePlan? {
        val p = prefs(context)
        if (!p.contains("svc_at")) return null
        return ServicePlan(p.getLong("svc_at", 0), p.getInt("svc_km", 0), p.getInt("svc_months", ServicePlan.DEFAULT_MONTHS), p.getInt("svc_every_km", ServicePlan.DEFAULT_KM))
    }

    fun saveService(context: Context, plan: ServicePlan) {
        prefs(context).edit().putLong("svc_at", plan.lastAt).putInt("svc_km", plan.lastKm)
            .putInt("svc_months", plan.everyMonths).putInt("svc_every_km", plan.everyKm)
            .remove("svc_warned").apply()
        noteOdometer(context, plan.lastKm, plan.lastAt)
    }

    /** Odometer readings the driver typed (fills, services, or a plain update): used to tell how far the car goes a day. */
    fun readings(context: Context): List<Pair<Long, Int>> {
        val raw = prefs(context).getString("odo", null) ?: return emptyList()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { a.getJSONArray(it).let { r -> r.getLong(0) to r.getInt(1) } }
        }.getOrDefault(emptyList())
    }

    fun noteOdometer(context: Context, km: Int, at: Long = System.currentTimeMillis()) {
        if (km <= 0) return
        val list = (readings(context) + (at to km)).sortedBy { it.first }.takeLast(MAX_READINGS)
        val a = JSONArray()
        list.forEach { a.put(JSONArray().put(it.first).put(it.second)) }
        prefs(context).edit().putString("odo", a.toString()).apply()
    }

    fun due(context: Context, now: Long = System.currentTimeMillis()): ServiceDue? =
        service(context)?.let { dueFor(it, readings(context), now) }

    /** Whether the reminder for this service was already shown, so it pops up once (and once more when overdue). */
    fun warned(context: Context) = prefs(context).getString("svc_warned", null)
    fun setWarned(context: Context, tag: String) = prefs(context).edit().putString("svc_warned", tag).apply()

    private const val MAX_READINGS = 60

    // --- plate (last digit only), papers, tyres ---

    fun plate(context: Context): Plate? {
        val p = prefs(context)
        val digit = p.getInt("plate_digit", -1)
        val holo = p.getString("plate_holo", null)?.let { h -> Holo.entries.firstOrNull { it.name == h } }
        // Plates saved before the state was asked were all CDMX/Edomex ones.
        val state = p.getString("plate_state", null)?.let { s -> MxState.entries.firstOrNull { it.name == s } } ?: MxState.CDMX
        return if (digit in 0..9 && holo != null) Plate(digit, holo, state) else null
    }

    fun savePlate(context: Context, plate: Plate?) {
        val e = prefs(context).edit()
        if (plate == null) e.remove("plate_digit").remove("plate_holo").remove("plate_state") else e.putInt("plate_digit", plate.digit).putString("plate_holo", plate.holo.name).putString("plate_state", plate.state.name)
        e.apply()
    }

    /** A paper with an expiry the driver typed: the insurance, the tenencia or refrendo. 0: not set. */
    fun paper(context: Context, key: String): Long = prefs(context).getLong("paper_$key", 0)
    fun savePaper(context: Context, key: String, at: Long) = prefs(context).edit().putLong("paper_$key", at).apply()

    /** The verification period the driver said is done ("2026-2"). */
    fun verified(context: Context): String? = prefs(context).getString("verified", null)
    fun setVerified(context: Context, id: String?) = prefs(context).edit().putString("verified", id).apply()

    /** Every tyre-pressure check, oldest first (the single date kept before the history counts as the first). */
    fun pressureChecks(context: Context): List<Long> {
        val p = prefs(context)
        val list = runCatching {
            val a = JSONArray(p.getString("pressure_log", "[]"))
            (0 until a.length()).map { a.getLong(it) }
        }.getOrDefault(emptyList())
        val old = p.getLong("pressure_at", 0)
        return (if (old > 0 && old !in list) list + old else list).sorted()
    }

    private fun savePressure(context: Context, list: List<Long>) {
        val a = JSONArray()
        list.sorted().takeLast(MAX_CHECKS).forEach { a.put(it) }
        prefs(context).edit().putString("pressure_log", a.toString()).remove("pressure_at").apply()
    }

    fun addPressureCheck(context: Context, at: Long) = savePressure(context, pressureChecks(context) + at)
    fun removePressureCheck(context: Context, at: Long) = savePressure(context, pressureChecks(context) - at)

    /** Last tyre-pressure check; 0 until the first one. */
    fun pressureAt(context: Context): Long = pressureChecks(context).lastOrNull() ?: 0

    /** Days between checks, on average; null with fewer than two. */
    fun averageGapDays(checks: List<Long>): Int? {
        if (checks.size < 2) return null
        val s = checks.sorted()
        return ((s.last() - s.first()) / (s.size - 1) / DAY).toInt()
    }

    private const val MAX_CHECKS = 60

    // --- service history ---

    /** Every service, oldest first. Before the history existed only the last one was kept: it counts as the first. */
    fun serviceLog(context: Context): List<ServiceRecord> {
        val raw = prefs(context).getString("svc_log", null)
        if (raw == null) {
            val plan = service(context) ?: return emptyList()
            return listOf(ServiceRecord(plan.lastAt, plan.lastKm, setOf(ServiceJob.MAINTENANCE)))
        }
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val jobs = o.optJSONArray("jobs")?.let { j -> (0 until j.length()).mapNotNull { k -> ServiceJob.entries.firstOrNull { it.name == j.getString(k) } } }.orEmpty()
                val files = o.optJSONArray("files")?.let { f -> (0 until f.length()).map { f.getString(it) } }.orEmpty()
                ServiceRecord(
                    o.getLong("at"), o.optInt("km"), jobs.toSet(), if (o.has("cost")) o.getDouble("cost") else null,
                    o.optString("place"), o.optString("note"), files,
                )
            }.sortedBy { it.at }
        }.getOrDefault(emptyList())
    }

    private fun saveServiceLog(context: Context, list: List<ServiceRecord>) {
        val a = JSONArray()
        list.sortedBy { it.at }.forEach { r ->
            val o = JSONObject().put("at", r.at).put("km", r.km).put("jobs", JSONArray(r.jobs.map { it.name }))
            r.cost?.let { o.put("cost", it) }
            if (r.place.isNotBlank()) o.put("place", r.place.trim())
            if (r.note.isNotBlank()) o.put("note", r.note.trim())
            if (r.files.isNotEmpty()) o.put("files", JSONArray(r.files))
            a.put(o)
        }
        prefs(context).edit().putString("svc_log", a.toString()).apply()
    }

    fun addServiceRecord(context: Context, record: ServiceRecord) {
        saveServiceLog(context, serviceLog(context) + record)
        noteOdometer(context, record.km, record.at)
    }

    fun removeServiceRecord(context: Context, record: ServiceRecord) {
        record.files.forEach { java.io.File(serviceDir(context), it).delete() }
        saveServiceLog(context, serviceLog(context) - record)
    }

    fun serviceDir(context: Context): java.io.File = carDir(context, "service")

    /** An invoice (PDF or photo) copied in for a service. */
    fun addServiceFile(context: Context, uri: android.net.Uri): Result<java.io.File> = copyIn(context, uri, serviceDir(context), "factura")

    // --- insurance policy: copies of the PDF or photos, in the app's private files ---

    fun policyDir(context: Context): java.io.File = carDir(context, "policy")

    /** files/<what> for the first car, files/<what>/car_N for the others. */
    private fun carDir(context: Context, what: String): java.io.File {
        val car = Cars.current(context)
        val root = java.io.File(context.filesDir, what)
        return if (car == Cars.FIRST) root else java.io.File(root, "car_$car")
    }

    fun policyFiles(context: Context): List<java.io.File> =
        policyDir(context).listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()

    /** Copies what the driver picked, so it stays even if they delete the original. */
    fun addPolicy(context: Context, uri: android.net.Uri): Result<java.io.File> = copyIn(context, uri, policyDir(context), "poliza")

    private fun copyIn(context: Context, uri: android.net.Uri, into: java.io.File, prefix: String): Result<java.io.File> = runCatching {
        val type = context.contentResolver.getType(uri).orEmpty()
        val ext = when {
            type == "application/pdf" -> "pdf"
            type == "image/png" -> "png"
            type.startsWith("image/") -> "jpg"
            else -> error("not a PDF or an image: $type")
        }
        val dir = into.apply { mkdirs() }
        val file = java.io.File(dir, "${prefix}_${System.currentTimeMillis()}.$ext")
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "can't read it" }
            file.outputStream().use { input.copyTo(it) }
        }
        file
    }

    fun removePolicy(file: java.io.File) = file.delete()

    /** The insurer's phone for accidents ("siniestros"), so it's one tap away when it's needed. */
    fun insurerPhone(context: Context): String = prefs(context).getString("insurer_phone", "").orEmpty()
    fun setInsurerPhone(context: Context, phone: String) = prefs(context).edit().putString("insurer_phone", phone.trim()).apply()

    const val INSURANCE = "insurance"
    const val TENENCIA = "tenencia"
    /** The verification deadline the driver typed, in states without a calendar we know. */
    const val VERIFY = "verify"
    const val PRESSURE_DAYS = 30

    // --- pure maths, unit tested ---

    /** Every full-to-full tank, oldest first. */
    fun tanks(fills: List<FuelFill>): List<Tank> {
        val out = mutableListOf<Tank>()
        var lastFull: FuelFill? = null
        var liters = 0.0
        var paid = 0.0
        for (f in fills.sortedBy { it.odometer }) {
            if (lastFull == null) {
                if (f.full) lastFull = f
                continue
            }
            liters += f.liters
            paid += f.paid
            if (f.full) {
                val km = f.odometer - lastFull.odometer
                val start = lastFull
                if (km > 0 && liters > 0) out += Tank(
                    f.at, km, liters, paid, start.station.trim(), start.grade,
                    if (start.liters > 0 && start.paid > 0) start.paid / start.liters else null,
                )
                lastFull = f
                liters = 0.0
                paid = 0.0
            }
        }
        return out
    }

    /** Month by month, newest first: litres, money and the km/l of the tanks that ended that month. */
    fun months(fills: List<FuelFill>): List<FuelMonth> {
        val cal = Calendar.getInstance()
        fun key(t: Long) = cal.apply { timeInMillis = t }.let { it.get(Calendar.YEAR) * 12 + it.get(Calendar.MONTH) }
        val tanks = tanks(fills).groupBy { key(it.endedAt) }
        return fills.groupBy { key(it.at) }.toSortedMap(compareByDescending { it }).map { (k, list) ->
            val t = tanks[k].orEmpty()
            val l = t.sumOf { it.liters }
            FuelMonth(k / 12, k % 12, list.sumOf { it.liters }, list.sumOf { it.paid }, if (l > 0) t.sumOf { it.km } / l else null)
        }
    }

    /** How much worse the last tank did than the ones before (0.18 = 18 % fewer km/l); null when not worse or too few. */
    fun drop(tanks: List<Tank>): Double? {
        if (tanks.size < 3) return null
        val before = tanks.dropLast(1).takeLast(6)
        val avg = before.sumOf { it.km } / before.sumOf { it.liters }
        val d = 1 - tanks.last().kmPerLiter / avg
        return d.takeIf { it >= DROP_WARN }
    }

    const val DROP_WARN = 0.15

    /** Stations the driver used, most recent first, for the suggestions under the field. */
    fun stations(fills: List<FuelFill>): List<String> =
        fills.sortedByDescending { it.at }.map { it.station.trim() }.filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }

    /**
     * Km/l and money per km by station, best first. Same name in any case counts as the same station. The money is
     * what that fuel cost there (its price per litre times the litres the tank burned).
     */
    fun byStation(tanks: List<Tank>): List<StationStats> =
        group(tanks.filter { it.station.isNotEmpty() }) { it.station.lowercase() }

    /** The same, by what went in (regular, premium, diesel). */
    fun byGrade(tanks: List<Tank>): Map<FuelGrade, StationStats> =
        tanks.filter { it.grade != null }.groupBy { it.grade!! }.mapValues { (g, list) -> group(list) { g.name }.first() }

    private fun group(tanks: List<Tank>, key: (Tank) -> String): List<StationStats> =
        tanks.groupBy(key).map { (_, list) ->
            val km = list.sumOf { it.km }
            val priced = list.filter { it.pricePerLiter != null }
            val pricedKm = priced.sumOf { it.km }
            StationStats(
                list.last().station, list.size, km, list.sumOf { it.liters },
                if (pricedKm > 0) priced.sumOf { it.pricePerLiter!! * it.liters } / pricedKm else null,
            )
        }.sortedByDescending { it.kmPerLiter }

    /** Tanks per station before saying where the car does better: one tank can be a road trip. */
    const val STATION_MIN_TANKS = 2

    /** Full-to-full: the km between two full tanks over every litre put in after the first one. */
    fun stats(fills: List<FuelFill>, now: Long): FuelStats {
        val sorted = fills.sortedBy { it.odometer }
        val readings = mutableListOf<Pair<Int, Double>>() // km, litres
        var lastFull: FuelFill? = null
        var liters = 0.0
        var paid = 0.0
        var paidTotal = 0.0
        for (f in sorted) {
            if (lastFull == null) {
                if (f.full) lastFull = f
                continue
            }
            liters += f.liters
            paid += f.paid
            if (f.full) {
                val km = f.odometer - lastFull.odometer
                if (km > 0 && liters > 0) {
                    readings += km to liters
                    paidTotal += paid
                }
                lastFull = f
                liters = 0.0
                paid = 0.0
            }
        }
        val km = readings.sumOf { it.first }
        val l = readings.sumOf { it.second }
        return FuelStats(
            lastKmPerLiter = readings.lastOrNull()?.let { it.first / it.second },
            avgKmPerLiter = if (l > 0) km / l else null,
            costPerKm = if (km > 0 && paidTotal > 0) paidTotal / km else null,
            spent30Days = sorted.filter { now - it.at <= 30 * DAY }.sumOf { it.paid },
        )
    }

    /** Km a day from the readings of the last months; null until there are two readings a week apart. */
    fun kmPerDay(readings: List<Pair<Long, Int>>, now: Long): Double? {
        val recent = readings.filter { now - it.first <= 180 * DAY }.sortedBy { it.first }
        val first = recent.firstOrNull() ?: return null
        val last = recent.last()
        val days = (last.first - first.first) / DAY.toDouble()
        if (days < 7 || last.second <= first.second) return null
        return (last.second - first.second) / days
    }

    fun dueFor(plan: ServicePlan, readings: List<Pair<Long, Int>>, now: Long): ServiceDue {
        val byDate = Calendar.getInstance().apply { timeInMillis = plan.lastAt; add(Calendar.MONTH, plan.everyMonths) }.timeInMillis
        val latest = readings.maxByOrNull { it.first }
        val perDay = kmPerDay(readings, now)
        // Today's km: the last reading plus what the car usually does since then.
        val kmNow = latest?.let { (at, km) -> km + ((perDay ?: 0.0) * ((now - at).coerceAtLeast(0) / DAY.toDouble())).toInt() }
        val kmLeft = kmNow?.takeIf { it >= plan.lastKm }?.let { plan.lastKm + plan.everyKm - it }
        val byKm = if (kmLeft != null && perDay != null && perDay > 0) now + (kmLeft / perDay * DAY).toLong() else null
        val dueAt = listOfNotNull(byDate, byKm).min()
        val daysLeft = Math.floorDiv(dueAt - startOfDay(now), DAY).toInt()
        return ServiceDue(byDate, kmLeft, dueAt, daysLeft)
    }

    private fun startOfDay(t: Long) = Calendar.getInstance().apply {
        timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
