package com.mesamanager.native_app.ui.reservation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Issue 24: Guardar explains why it is disabled and the summary fits one line. */
class ReservationDraftTest {
    @Test fun reasonNamesWhatIsMissing() {
        assertEquals("Para guardar falta el nombre del cliente y la hora.", saveBlockedReason(" ", "", false))
        assertEquals("Para guardar falta el nombre del cliente.", saveBlockedReason("", "21:00", false))
        assertEquals("Para guardar falta elegir la hora.", saveBlockedReason("Ana", "", false))
        assertNull(saveBlockedReason("Ana", "21:00", false))
        assertNull(saveBlockedReason("", "", saving = true))
    }

    @Test fun summaryHasEverySavedField() {
        assertEquals(
            "Sáb 9 ene 2027 · 21:00 · 4 personas · 90 min · Mesa T5 · Ana Pérez",
            reservationSummary("Sáb 9 ene 2027", "21:00:00", 4, 90, "Mesa T5", " Ana Pérez "),
        )
        assertEquals(
            "Sáb 9 ene 2027 · sin hora · 2 personas · 60 min · Sin mesa asignada",
            reservationSummary("Sáb 9 ene 2027", "", 2, 60, "Sin mesa asignada", ""),
        )
    }
}
