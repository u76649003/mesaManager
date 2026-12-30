package com.mesamanager.native_app.ui

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ScheduleSupportTest {
    private val weekdays = listOf(
        Shift("a", "Comida", "12:00", "16:30", days_of_week = listOf(1, 2, 3, 4, 5)),
    )

    // 2026-12-28 is a Monday, 2026-12-27 a Sunday.
    private val monday = LocalDate.parse("2026-12-28")
    private val sunday = LocalDate.parse("2026-12-27")

    @Test fun closedWhenNoActiveShiftCoversWeekday() {
        assertTrue(weekdays.isDateClosed(sunday))
        assertFalse(weekdays.isDateClosed(monday))
        // String overload delegates to the same rule.
        assertTrue(weekdays.isDateClosed("2026-12-27"))
        assertFalse(weekdays.isDateClosed("2026-12-28"))
    }

    @Test fun noShiftsAtAllIsNotClosed() {
        assertFalse(emptyList<Shift>().isDateClosed(sunday))
    }

    @Test fun shiftWithoutDaysOpensEveryDay() {
        val anyDay = listOf(Shift("n", "Noche", "21:30", "07:00"))
        assertFalse(anyDay.isDateClosed(sunday))
        assertFalse(anyDay.isDateClosed(monday))
    }

    @Test fun inactiveShiftsDoNotOpenADay() {
        // Web parity: only active shifts cover a weekday; with none active the
        // day is open (nothing to close).
        val inactive = weekdays.map { it.copy(is_active = false) }
        assertFalse(inactive.isDateClosed(sunday))
        assertFalse(inactive.isDateClosed(monday))
    }

    @Test fun shiftSlotsSpanThirtyMinutesInclusiveOfEnd() {
        val slots = shiftSlots(Shift("a", "Comida", "12:00", "13:00"))
        assertEquals(listOf("12:00", "12:30", "13:00"), slots)
    }

    @Test fun overnightShiftSlotsCrossMidnight() {
        val slots = shiftSlots(Shift("n", "Noche", "23:30", "00:30"))
        assertEquals(listOf("23:30", "00:00", "00:30"), slots)
    }

    @Test fun overlapsSlotUsesDuration() {
        // 13:00 + 90 min runs until 14:30.
        assertTrue(overlapsSlot("13:00", 90, "14:00"))
        assertFalse(overlapsSlot("13:00", 90, "14:30"))
        assertFalse(overlapsSlot("13:00", 90, "12:59"))
    }

    @Test fun activeAtFiltersByDateStatusAndPendingPrepayment() {
        val base = Reservation(
            id = "ok", guest_name = "QA", party_size = 2, date = "2026-12-28", time = "13:00",
        )
        val rows = listOf(
            base,
            base.copy(id = "other-day", date = "2026-12-29"),
            base.copy(id = "cancelled", status = "cancelled"),
            base.copy(id = "pending-prepay", is_prepayment = true, payment_status = "pending"),
            base.copy(id = "seated", status = "seated"),
        )
        val active = rows.activeAt("2026-12-28", "13:30")
        assertEquals(listOf("ok", "seated"), active.map { it.id })
    }
}
