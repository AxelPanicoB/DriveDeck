package dev.caraalink.settings

import java.util.Calendar

/** The sticker on the windshield: decides Hoy No Circula and whether the car verifies. */
enum class Holo(val label: String) { H00("00"), H0("0"), H1("1"), H2("2") }

/**
 * Where the car is registered. [came]: the megalópolis states (CAMe), which share the verification calendar by
 * engomado; only CDMX's is published by the state itself, the rest is how CAMe and the press describe it.
 * [hnc]: Hoy No Circula (CDMX, and the Edomex towns around it). Everywhere else the driver types the dates.
 */
enum class MxState(val label: String, val came: Boolean = false, val hnc: Boolean = false) {
    AGS("Aguascalientes"), BC("Baja California"), BCS("Baja California Sur"), CAMP("Campeche"), CHIS("Chiapas"),
    CHIH("Chihuahua"), CDMX("Ciudad de México", came = true, hnc = true), COAH("Coahuila"), COL("Colima"),
    DGO("Durango"), MEX("Estado de México", came = true, hnc = true), GTO("Guanajuato"), GRO("Guerrero"),
    HGO("Hidalgo", came = true), JAL("Jalisco"), MICH("Michoacán"), MOR("Morelos", came = true), NAY("Nayarit"),
    NL("Nuevo León"), OAX("Oaxaca"), PUE("Puebla", came = true), QRO("Querétaro", came = true), QROO("Quintana Roo"),
    SLP("San Luis Potosí"), SIN("Sinaloa"), SON("Sonora"), TAB("Tabasco"), TAMPS("Tamaulipas"),
    TLAX("Tlaxcala", came = true), VER("Veracruz"), YUC("Yucatán"), ZAC("Zacatecas"),
}

/** What we keep about the plate: the state, its last digit (never the whole plate) and the holograma. */
data class Plate(val digit: Int, val holo: Holo, val state: MxState = MxState.CDMX)

/** Why the car rests on a day; null: it can go out. */
enum class RestReason { WEEKDAY, SATURDAY }

/** A verification period: the two months it covers (Calendar months, 0-based) and its last day. */
data class VerifyPeriod(val id: String, val firstMonth: Int, val lastMonth: Int, val endsAt: Long, val startsAt: Long)

/**
 * Hoy No Circula and the verification calendar of the Valle de México (CDMX and Edomex use the same).
 * Pure functions on a [Calendar] day, unit tested.
 *
 * Sources (2026): SEDEMA's calendar by engomado, and the programme rules as published by the press: weekday by
 * last digit for holograma 1 and 2, 5:00 to 22:00; holograma 2 also every Saturday; holograma 1 odd plates the 1st
 * and 3rd Saturday, even plates the 2nd and 4th, everybody drives on a 5th Saturday. 0 and 00 drive every day
 * (environmental contingencies aside, which this does not know about).
 */
object CarRules {
    /** Calendar.MONDAY.. for each last digit: amarillo 5-6, rosa 7-8, rojo 3-4, verde 1-2, azul 9-0. */
    fun restDay(digit: Int): Int = when (digit) {
        5, 6 -> Calendar.MONDAY
        7, 8 -> Calendar.TUESDAY
        3, 4 -> Calendar.WEDNESDAY
        1, 2 -> Calendar.THURSDAY
        else -> Calendar.FRIDAY
    }

    fun rests(plate: Plate, day: Calendar): RestReason? {
        if (!plate.state.hnc) return null
        if (plate.holo == Holo.H00 || plate.holo == Holo.H0) return null
        val dow = day.get(Calendar.DAY_OF_WEEK)
        if (dow == restDay(plate.digit)) return RestReason.WEEKDAY
        if (dow != Calendar.SATURDAY) return null
        if (plate.holo == Holo.H2) return RestReason.SATURDAY
        val nth = (day.get(Calendar.DAY_OF_MONTH) - 1) / 7 + 1
        val odd = plate.digit % 2 == 1
        return when (nth) {
            1, 3 -> if (odd) RestReason.SATURDAY else null
            2, 4 -> if (!odd) RestReason.SATURDAY else null
            else -> null
        }
    }

    /** First month (0-based) of each digit's first-semester period; the second semester is six months later. */
    private fun firstMonth(digit: Int): Int = when (digit) {
        5, 6 -> Calendar.JANUARY
        7, 8 -> Calendar.FEBRUARY
        3, 4 -> Calendar.MARCH
        1, 2 -> Calendar.APRIL
        else -> Calendar.MAY
    }

    /** The period that is open now, or the next one if none is. 00 cars do not verify: null. */
    fun verifyPeriod(plate: Plate, now: Calendar): VerifyPeriod? {
        if (!plate.state.came || plate.holo == Holo.H00) return null
        val year = now.get(Calendar.YEAR)
        val candidates = listOf(year - 1, year, year + 1).flatMap { y -> listOf(period(plate.digit, y, 0), period(plate.digit, y, 1)) }
        return candidates.first { it.endsAt >= now.timeInMillis }
    }

    private fun period(digit: Int, year: Int, semester: Int): VerifyPeriod {
        val first = firstMonth(digit) + semester * 6
        val start = Calendar.getInstance().apply { clear(); set(year, first, 1) }
        val end = Calendar.getInstance().apply {
            clear(); set(year, first + 1, 1)
            set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59)
        }
        return VerifyPeriod("$year-${semester + 1}", first, first + 1, end.timeInMillis, start.timeInMillis)
    }
}

/**
 * What the yearly car payment is called in each state, for the title of its page and its reminder (state finance
 * offices as listed by UnoTV, 2026). Most states call it refrendo or control vehicular.
 */
val MxState.feeName: String get() = when (this) {
    MxState.BCS -> "Revista vehicular"
    MxState.CHIH, MxState.SON -> "Revalidación vehicular"
    MxState.COL, MxState.SIN -> "Calcomanía vehicular"
    MxState.CDMX, MxState.MEX -> "Tenencia y refrendo"
    else -> "Refrendo"
}
