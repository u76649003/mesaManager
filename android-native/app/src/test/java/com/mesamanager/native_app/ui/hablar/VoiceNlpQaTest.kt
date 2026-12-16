package com.mesamanager.native_app.ui.hablar

import com.mesamanager.native_app.data.model.Reservation
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AND-005 QA regressions. The phrases are the literal ones from the QA report.
 * Test data only (fictitious names / phones).
 */
class VoiceNlpQaTest {

    // Wednesday 16 Dec 2026
    private val today = LocalDate(2026, 12, 16)
    private val tomorrow = "2026-12-17"

    // ── C2: wake word must match the configured name ─────────────────────────

    @Test fun `C2 Oye Pepe does not activate when name is Mesa`() {
        val m = VoiceNlp.matchWakeWord("Oye Pepe", "Mesa")
        assertFalse(m.activated)
        assertTrue("debe ignorarse como activación ajena", m.otherName)
    }

    @Test fun `C2 Ey Luna does not activate when name is Mesa`() {
        val m = VoiceNlp.matchWakeWord("Ey Luna", "Mesa")
        assertFalse(m.activated)
        assertTrue(m.otherName)
    }

    @Test fun `C2 Ey Mesa activates with empty command`() {
        val m = VoiceNlp.matchWakeWord("Ey Mesa", "Mesa")
        assertTrue(m.activated)
        assertEquals("", m.command)
    }

    @Test fun `C2 Oye Mesa with command strips only the wake word`() {
        val m = VoiceNlp.matchWakeWord("oye mesa, qué mesas hay libres", "Mesa")
        assertTrue(m.activated)
        assertEquals("qué mesas hay libres", m.command)
    }

    @Test fun `C2 configured name Luna activates and is accent-insensitive`() {
        assertTrue(VoiceNlp.matchWakeWord("Ey Luna", "Luna").activated)
        assertTrue(VoiceNlp.matchWakeWord("oye Lúna", "Luna").activated)
        assertTrue(VoiceNlp.matchWakeWord("ey mesa", "Mésa").activated)
    }

    @Test fun `C2 word boundary - Ey Lunares is not Ey Luna`() {
        assertFalse(VoiceNlp.matchWakeWord("ey lunares", "Luna").activated)
        assertFalse(VoiceNlp.matchWakeWord("ey mesas libres", "Mesa").activated)
    }

    // ── C2b: «mesa para cuatro personas» is an availability query ────────────

    @Test fun `C2b mesa para cuatro personas is not an activation`() {
        val m = VoiceNlp.matchWakeWord("mesa para cuatro personas", "Mesa")
        assertFalse(m.activated)
        assertFalse(m.otherName)
        assertEquals("mesa para cuatro personas", m.command)
        assertEquals(4, VoiceNlp.extractGuests(m.command))
        assertNull("no debe tomarse como nombre", VoiceNlp.extractName(m.command))
    }

    // ── C6 / C7: name, date and tables extracted separately ──────────────────

    @Test fun `C6 Reserva para Ana manana a las 21 mesa 1 y 2`() {
        val d = VoiceNlp.extractReservationFields("Reserva para Ana mañana a las 21 mesa 1 y 2", today)
        assertEquals("Ana", d.name)
        assertEquals(tomorrow, d.date)
        assertEquals("21:00", d.time)
        assertEquals(listOf(1, 2), d.tableNumbers)
        assertNull("1 y 2 son mesas, no comensales", d.guests)
    }

    @Test fun `C7 table numbers variants`() {
        assertEquals(listOf(1, 2), VoiceNlp.extractTableNumbers("mesa 1 y mesa 2"))
        assertEquals(listOf(3, 4, 5), VoiceNlp.extractTableNumbers("mesas 3, 4 y 5"))
        assertEquals(listOf(1), VoiceNlp.extractTableNumbers("mesa 1 y 2 personas"))
        assertTrue(VoiceNlp.extractTableNumbers("mesa para cuatro personas").isEmpty())
    }

    @Test fun `C7 table labels resolve by number`() {
        assertTrue(VoiceNlp.labelMatches("1", 1))
        assertTrue(VoiceNlp.labelMatches("Mesa 2", 2))
        assertFalse(VoiceNlp.labelMatches("12", 1))
    }

    @Test fun `C6 multi-turn - guests answer completes the draft`() {
        val d0 = VoiceNlp.extractReservationFields("Reserva para Ana mañana a las 21 mesa 1 y 2", today)
        assertEquals(CollectionField.GUESTS, VoiceNlp.nextField(d0))
        val step = VoiceNlp.draftStep(d0, "cuatro", today)
        assertTrue(step is DraftStep.Continue)
        val d1 = (step as DraftStep.Continue).draft
        assertEquals(4, d1.guests)
        assertEquals(listOf(1, 2), d1.tableNumbers)
        assertEquals(CollectionField.CONFIRM, VoiceNlp.nextField(d1))
        val save = VoiceNlp.draftStep(d1, "sí", today)
        assertTrue(save is DraftStep.Save)
        assertEquals(listOf(1, 2), (save as DraftStep.Save).draft.tableNumbers)
    }

    // ── C8: accent-insensitive discard ───────────────────────────────────────

    @Test fun `C8 no olvidalo discards and a later si creates nothing`() {
        var draft: ReservationDraft? = ReservationDraft(
            name = "Ana", date = tomorrow, time = "21:00", guests = 4, tableNumbers = listOf(1, 2),
        )
        var saved = 0

        fun say(text: String) {
            val d = draft ?: return // no open draft → nothing to save
            when (val step = VoiceNlp.draftStep(d, text, today)) {
                DraftStep.Cancel -> draft = null
                is DraftStep.Save -> { saved++; draft = null }
                is DraftStep.Continue -> draft = step.draft
            }
        }

        say("no, olvídalo")
        assertNull("el borrador debe descartarse", draft)
        say("sí")
        assertEquals("un «sí» posterior no debe crear reserva", 0, saved)
        assertFalse(VoiceNlp.isConfirmation("no, olvídalo"))
    }

    @Test fun `C8 discard variants with and without accents`() {
        assertTrue(VoiceNlp.isDraftCancellation("no, olvídalo"))
        assertTrue(VoiceNlp.isDraftCancellation("no, olvidalo"))
        assertTrue(VoiceNlp.isDraftCancellation("cancélala"))
        assertTrue(VoiceNlp.isDraftCancellation("déjalo"))
        assertTrue(VoiceNlp.isDraftCancellation("no"))
        // data answers containing «no» / «para» must not cancel
        assertFalse(VoiceNlp.isDraftCancellation("a nombre de Noelia"))
        assertFalse(VoiceNlp.isDraftCancellation("para mañana a las nueve de la noche"))
        assertFalse(VoiceNlp.isDenial("a nombre de Noelia"))
    }

    @Test fun `C8 si and yes words are whole words`() {
        assertTrue(VoiceNlp.isConfirmation("sí"))
        assertTrue(VoiceNlp.isConfirmation("si, confírmalo"))
        assertFalse("«siete» no es «sí»", VoiceNlp.isConfirmation("siete"))
    }

    // ── C9: minutes are kept ─────────────────────────────────────────────────

    @Test fun `C9 21-30 does not become 21-00`() {
        val t = VoiceNlp.extractTime("qué reservas hay a las 21:30")
        assertNotNull(t)
        assertEquals("21:30", t!!.hhmm)
        assertTrue(t.explicitMinutes)
        assertTrue(VoiceNlp.timeMatches("21:30:00", t))
        assertFalse("21:30 no debe devolver 21:00", VoiceNlp.timeMatches("21:00:00", t))
    }

    @Test fun `C9 spoken minute variants`() {
        assertEquals("21:30", VoiceNlp.extractTime("a las 21 30")?.hhmm)
        assertEquals("21:30", VoiceNlp.extractTime("a las nueve y media de la noche")?.hhmm)
        assertEquals("21:15", VoiceNlp.extractTime("a las 21 y cuarto")?.hhmm)
        assertEquals("20:45", VoiceNlp.extractTime("a las 21 menos cuarto")?.hhmm)
        assertEquals("21:30", VoiceNlp.extractTime("reserva a las 21h30")?.hhmm)
        val hourOnly = VoiceNlp.extractTime("reservas a las 21")!!
        assertFalse(hourOnly.explicitMinutes)
        assertTrue(VoiceNlp.timeMatches("21:30:00", hourOnly))
    }

    // ── C10: date outside the name in searches ───────────────────────────────

    @Test fun `C10 para anaqa manana - name without the date`() {
        val text = "busca la reserva para anaqa mañana"
        assertEquals("Anaqa", VoiceNlp.extractName(text, allowDe = true))
        assertEquals(LocalDate.parse(tomorrow), VoiceNlp.extractDate(text, today))
    }

    @Test fun `C10 de la manana is a time of day not tomorrow`() {
        assertNull(VoiceNlp.extractDate("a las 10 de la mañana", today))
    }

    // ── C11: phone with spaces / shared phone ────────────────────────────────

    @Test fun `C11 phone with spaces`() {
        assertEquals("600555666", VoiceNlp.extractPhoneDigits("busca la reserva del teléfono 600 555 666"))
        assertEquals("600555666", VoiceNlp.extractPhoneDigits("teléfono +34 600 555 666"))
        assertTrue(VoiceNlp.phoneMatches("600 555 666", "600555666"))
        assertTrue(VoiceNlp.phoneMatches("+34600555666", "600555666"))
        assertFalse(VoiceNlp.phoneMatches("600555667", "600555666"))
    }

    @Test fun `C11 shared phone lists every reservation`() {
        val all = listOf(
            res("Ana Prueba", "600 555 666", "2026-12-16", "21:00:00"),
            res("Luis Prueba", "+34 600555666", "2026-12-17", "14:30:00"),
            res("Otra Persona", "611000000", "2026-12-17", "20:00:00"),
        )
        val q = VoiceNlp.extractPhoneDigits("600 555 666")!!
        val found = all.filter { VoiceNlp.phoneMatches(it.guest_phone, q) }
        assertEquals(2, found.size)
        val text = VoiceNlp.describePhoneResults(found) { it }
        assertTrue(text, text.startsWith("2 reservas"))
        assertTrue(text, text.contains("Ana Prueba"))
        assertTrue(text, text.contains("Luis Prueba"))
        assertTrue(text, text.contains("14:30"))
        assertFalse(text, text.contains("Otra Persona"))
    }

    private fun res(name: String, phone: String, date: String, time: String) = Reservation(
        id = name, guest_name = name, guest_phone = phone, party_size = 2, date = date, time = time,
    )
}
