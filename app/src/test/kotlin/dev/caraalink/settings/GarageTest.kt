package dev.caraalink.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GarageTest {
    private val day = 24 * 60 * 60 * 1000L
    private val t0 = 1_780_000_000_000L

    @Test
    fun fuelIsMeasuredFullTankToFullTank() {
        val fills = listOf(
            FuelFill(t0, 10_000, 30.0, 700.0),
            FuelFill(t0 + 5 * day, 10_200, 10.0, 240.0, full = false),
            FuelFill(t0 + 9 * day, 10_500, 25.0, 600.0),
        )
        val s = Garage.stats(fills, t0 + 10 * day)
        assertEquals(500 / 35.0, s.avgKmPerLiter!!, 0.001)
        assertEquals(500 / 35.0, s.lastKmPerLiter!!, 0.001)
        assertEquals(840 / 500.0, s.costPerKm!!, 0.001)
        assertEquals(1540.0, s.spent30Days, 0.001)
        assertNull(Garage.stats(fills.take(1), t0).avgKmPerLiter)
    }

    @Test
    fun serviceComesByDateOrByKmWhicheverFirst() {
        val plan = ServicePlan(t0, 20_000, 6, 10_000)
        // Barely driven: the date wins, about six months out.
        val slow = Garage.dueFor(plan, listOf(t0 to 20_000, t0 + 30 * day to 20_300), t0 + 30 * day)
        assertTrue(slow.daysLeft in 145..155)
        assertEquals(9_700, slow.kmLeft)
        // 200 km a day: the km run out in about 50 days.
        val fast = Garage.dueFor(plan, listOf(t0 to 20_000, t0 + 10 * day to 22_000), t0 + 10 * day)
        assertTrue("${fast.daysLeft}", fast.daysLeft in 39..41)
        assertTrue(!fast.overdue)
        // Past the km: due now.
        val over = Garage.dueFor(plan, listOf(t0 to 20_000, t0 + 40 * day to 30_500), t0 + 40 * day)
        assertTrue(over.overdue)
        assertEquals(-500, over.kmLeft)
    }
}

class FuelHistoryTest {
    private val day = 24 * 60 * 60 * 1000L
    private val t0 = 1_780_000_000_000L

    @Test
    fun tanksAndDrop() {
        val fills = listOf(
            FuelFill(t0, 1_000, 40.0, 900.0),
            FuelFill(t0 + 7 * day, 1_600, 40.0, 900.0), // 15 km/l
            FuelFill(t0 + 14 * day, 2_200, 40.0, 900.0), // 15
            FuelFill(t0 + 21 * day, 2_680, 40.0, 900.0), // 12: 20 % worse
        )
        val tanks = Garage.tanks(fills)
        assertEquals(3, tanks.size)
        assertEquals(12.0, tanks.last().kmPerLiter, 0.001)
        assertEquals(0.2, Garage.drop(tanks)!!, 0.001)
        assertNull(Garage.drop(tanks.take(2)))
        assertEquals(160.0, Garage.months(fills).sumOf { it.liters }, 0.001)
    }
}

class TyreGapTest {
    @Test
    fun averageDaysBetweenChecks() {
        val day = 24 * 60 * 60 * 1000L
        assertNull(Garage.averageGapDays(listOf(0L)))
        assertEquals(30, Garage.averageGapDays(listOf(0L, 25 * day, 60 * day)))
    }
}

class ServiceScheduleTest {
    @Test
    fun brandsPickTheirSchedule() {
        assertEquals(ServiceSchedule.CHIREY, ServiceSchedule.forBrand("chery"))
        assertEquals(ServiceSchedule.OTHER, ServiceSchedule.forBrand("livan"))
        assertEquals(ServiceSchedule.OTHER, ServiceSchedule.forBrand(null))
        assertTrue(ServiceSchedule.GEELY.confirmed)
    }
}

class StationTest {
    private fun fill(odo: Int, l: Double, paid: Double, station: String, grade: FuelGrade = FuelGrade.REGULAR) =
        FuelFill(odo.toLong(), odo, l, paid, true, grade, station)

    @Test
    fun tankCountsForTheStationWhereItStarted() {
        // 400 km on Shell fuel (40 L), then 500 km on Pemex fuel (40 L).
        val fills = listOf(fill(1000, 40.0, 1000.0, "Shell"), fill(1400, 40.0, 960.0, "Pemex"), fill(1900, 40.0, 1000.0, "shell"))
        val tanks = Garage.tanks(fills)
        assertEquals("Shell", tanks[0].station)
        assertEquals("Pemex", tanks[1].station)
        val by = Garage.byStation(tanks)
        assertEquals("Pemex", by.first().name)
        assertEquals(12.5, by.first().kmPerLiter, 0.001)
        // Pemex fuel: 24 $/L × 40 L over 500 km.
        assertEquals(1.92, by.first().costPerKm!!, 0.001)
    }

    @Test
    fun sameStationAnyCaseAndSuggestionsNewestFirst() {
        val fills = listOf(fill(1000, 40.0, 1000.0, "Shell"), fill(1400, 40.0, 1000.0, "shell"), fill(1800, 40.0, 1000.0, "Pemex"))
        assertEquals(listOf("Pemex", "shell"), Garage.stations(fills))
        assertEquals(1, Garage.byStation(Garage.tanks(fills)).size)
    }

    @Test
    fun byGrade() {
        val fills = listOf(fill(0, 40.0, 1000.0, "A"), fill(400, 40.0, 1100.0, "A", FuelGrade.PREMIUM), fill(880, 40.0, 1000.0, "A"))
        val g = Garage.byGrade(Garage.tanks(fills))
        assertEquals(10.0, g[FuelGrade.REGULAR]!!.kmPerLiter, 0.001)
        assertEquals(12.0, g[FuelGrade.PREMIUM]!!.kmPerLiter, 0.001)
    }
}

class ServiceJobTest {
    @Test
    fun maintenanceIsTheFirstJob() {
        assertEquals(ServiceJob.MAINTENANCE, ServiceJob.entries.first())
    }
}
