package com.mesamanager.native_app.ui.agenda

import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.data.model.Table
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * QA O1 (#60): a Noche shift ending at midnight produced a "00:00" slot that
 * was listed first. Slots follow the service day, so it goes after 23:30.
 */
class AvailabilityOrderTest {
    private val date = "2027-01-09" // Saturday (6)
    private val comida = Shift("comida", "Comida", "13:00", "14:00", days_of_week = listOf(6))
    private val noche = Shift("noche", "Noche", "23:00", "00:00", days_of_week = listOf(6))
    private val tables = listOf(Table("t1", "sala", "T1", 0f, 0f))

    @Test fun midnightSlotOfANightShiftGoesLast() {
        val slots = roomAvailability(date, "sala", tables, emptyMap(), emptyList(), listOf(noche, comida))
        assertEquals(listOf("13:00", "13:30", "14:00", "23:00", "23:30", "00:00"), slots.map { it.time })
    }

    @Test fun earlyMorningShiftStaysFirstWhenItStartsTheDay() {
        val desayuno = Shift("desayuno", "Desayuno", "00:30", "01:00", days_of_week = listOf(6))
        val slots = roomAvailability(date, "sala", tables, emptyMap(), emptyList(), listOf(comida, desayuno))
        assertEquals(listOf("00:30", "01:00", "13:00", "13:30", "14:00"), slots.map { it.time })
    }
}
