package com.mesamanager.native_app.ui.agenda

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Shift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class AgendaMonthTest {
    // Mon–Sat open, Sunday closed (like the local seed).
    private val shifts = listOf(Shift("s", "Noche", "20:00", "23:30", days_of_week = listOf(1, 2, 3, 4, 5, 6)))

    private fun res(id: String, date: String, time: String = "20:00", party: Int = 2, room: String = "r1") =
        Reservation(id = id, guest_name = id, party_size = party, date = date, time = time, room_id = room)

    @Test fun gridStartsOnMondayAndEndsOnSundayCoveringTheMonth() {
        // January 2027: the 1st is a Friday, the 31st a Sunday.
        val (start, end) = monthGridRange(LocalDate.parse("2027-01-09"))
        assertEquals(LocalDate.parse("2026-12-28"), start)
        assertEquals(LocalDate.parse("2027-01-31"), end)
        val days = monthGridDays(LocalDate.parse("2027-01-09"))
        assertEquals(35, days.size)
        assertEquals(DayOfWeek.MONDAY, days.first().dayOfWeek)
        assertEquals(DayOfWeek.SUNDAY, days.last().dayOfWeek)
    }

    @Test fun gridHasSixWeeksWhenTheMonthNeedsThem() {
        // May 2027: the 1st is a Saturday, 31 days -> 6 rows.
        val days = monthGridDays(LocalDate.parse("2027-05-15"))
        assertEquals(42, days.size)
        assertEquals(LocalDate.parse("2027-04-26"), days.first())
        assertEquals(LocalDate.parse("2027-06-06"), days.last())
    }

    @Test fun loadRangeAlwaysContainsTheWholeWeekOfTheSelectedDate() {
        // 2027-03-31 is a Wednesday; its week ends on Sunday 2027-04-04.
        val (from, to) = agendaLoadRange("2027-03-31")!!
        assertEquals("2027-03-01", from) // March 1st 2027 is a Monday
        assertEquals("2027-04-04", to)
        assertNull(agendaLoadRange("not-a-date"))
    }

    @Test fun monthNavigationKeepsTheDayAndClampsShortMonths() {
        assertEquals("2027-02-09", shiftMonth("2027-01-09", 1))
        assertEquals("2027-02-28", shiftMonth("2027-01-31", 1))
        assertEquals("2026-12-09", shiftMonth("2027-01-09", -1))
    }

    @Test fun summariesCountReservationsAndGuestsPerDayInTimeOrder() {
        val list = listOf(
            res("b", "2027-01-09", "21:00", party = 4),
            res("a", "2027-01-09", "20:00", party = 2),
            res("c", "2027-01-12", party = 6),
        )
        val summaries = monthSummaries("2027-01-09", list, shifts).associateBy { it.date.toString() }
        val saturday = summaries.getValue("2027-01-09")
        assertEquals(2, saturday.count)
        assertEquals(6, saturday.guests)
        assertEquals(listOf("a", "b"), saturday.reservations.map { it.id })
        assertEquals(1, summaries.getValue("2027-01-12").count)
        assertEquals(0, summaries.getValue("2027-01-13").count)
    }

    @Test fun closedDaysAreMarkedAndListNothing() {
        val list = listOf(res("sun", "2027-01-10"))
        val sunday = monthSummaries("2027-01-09", list, shifts).first { it.date.toString() == "2027-01-10" }
        assertTrue(sunday.closed)
        assertEquals(0, sunday.count)
    }

    @Test fun daysOutsideTheMonthAreFlagged() {
        val summaries = monthSummaries("2027-01-09", emptyList(), shifts)
        assertFalse(summaries.first { it.date.toString() == "2026-12-28" }.inMonth)
        assertTrue(summaries.first { it.date.toString() == "2027-01-01" }.inMonth)
    }

    @Test fun summariesUseTheAlreadyFilteredListSoRoomFilterMatchesDayAndWeek() {
        // The Agenda passes the list filtered by salón/turno; month counts follow it.
        val all = listOf(res("m", "2027-01-09", room = "r1"), res("t", "2027-01-09", room = "r2"))
        val onlyR2 = all.filter { it.room_id == "r2" }
        val day = monthSummaries("2027-01-09", onlyR2, shifts).first { it.date.toString() == "2027-01-09" }
        assertEquals(listOf("t"), day.reservations.map { it.id })
    }
}
