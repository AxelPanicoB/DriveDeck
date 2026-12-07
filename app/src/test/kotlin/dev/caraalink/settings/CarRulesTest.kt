package dev.caraalink.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class CarRulesTest {
    private fun day(y: Int, m: Int, d: Int) = Calendar.getInstance().apply { clear(); set(y, m - 1, d, 12, 0) }

    @Test
    fun weekdayBySticker() {
        // Monday 7 Dec 2026: 5 and 6 rest; holograma 0 never does.
        assertEquals(RestReason.WEEKDAY, CarRules.rests(Plate(5, Holo.H1), day(2026, 12, 7)))
        assertNull(CarRules.rests(Plate(5, Holo.H0), day(2026, 12, 7)))
        assertNull(CarRules.rests(Plate(1, Holo.H1), day(2026, 12, 7)))
        // Thursday 10 Dec: 1 and 2.
        assertEquals(RestReason.WEEKDAY, CarRules.rests(Plate(2, Holo.H2), day(2026, 12, 10)))
    }

    @Test
    fun saturdays() {
        // 5 Dec 2026 is the 1st Saturday: holograma 1 odd plates rest; 12 Dec (2nd): even plates.
        assertEquals(RestReason.SATURDAY, CarRules.rests(Plate(3, Holo.H1), day(2026, 12, 5)))
        assertNull(CarRules.rests(Plate(4, Holo.H1), day(2026, 12, 5)))
        assertEquals(RestReason.SATURDAY, CarRules.rests(Plate(4, Holo.H1), day(2026, 12, 12)))
        // Holograma 2 rests every Saturday; a 5th Saturday (29 Aug 2026) everybody with 1 drives.
        assertEquals(RestReason.SATURDAY, CarRules.rests(Plate(4, Holo.H2), day(2026, 12, 5)))
        assertNull(CarRules.rests(Plate(3, Holo.H1), day(2026, 8, 29)))
    }

    @Test
    fun otherStatesHaveNoCalendarOrHoyNoCircula() {
        assertNull(CarRules.rests(Plate(5, Holo.H2, MxState.JAL), day(2026, 12, 7)))
        assertNull(CarRules.verifyPeriod(Plate(0, Holo.H1, MxState.JAL), day(2026, 12, 7)))
        // Puebla verifies on the megalópolis calendar but has no Hoy No Circula.
        assertNull(CarRules.rests(Plate(5, Holo.H2, MxState.PUE), day(2026, 12, 7)))
        assertEquals("2026-2", CarRules.verifyPeriod(Plate(0, Holo.H1, MxState.PUE), day(2026, 12, 7))!!.id)
    }

    @Test
    fun verificationCalendar() {
        // Azul (9, 0): Nov-Dec in the second half; on 7 Dec 2026 that period is open.
        val p = CarRules.verifyPeriod(Plate(0, Holo.H1), day(2026, 12, 7))!!
        assertEquals("2026-2", p.id)
        assertEquals(Calendar.NOVEMBER, p.firstMonth)
        // Amarillo (5, 6) on 7 Dec: next is Jan-Feb 2027.
        val y = CarRules.verifyPeriod(Plate(6, Holo.H0), day(2026, 12, 7))!!
        assertEquals("2027-1", y.id)
        assertEquals(Calendar.JANUARY, y.firstMonth)
        assertNull(CarRules.verifyPeriod(Plate(6, Holo.H00), day(2026, 12, 7)))
    }

    @Test
    fun feeNameFollowsTheState() {
        assertEquals("Revista vehicular", MxState.BCS.feeName)
        assertEquals("Revalidación vehicular", MxState.SON.feeName)
        assertEquals("Calcomanía vehicular", MxState.COL.feeName)
        assertEquals("Tenencia y refrendo", MxState.CDMX.feeName)
        assertEquals("Refrendo", MxState.JAL.feeName)
    }
}
