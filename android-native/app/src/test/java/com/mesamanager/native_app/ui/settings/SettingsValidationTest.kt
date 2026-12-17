package com.mesamanager.native_app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsValidationTest {

    @Test
    fun `sections follow the approved order`() {
        assertEquals(
            listOf("Servicio", "Agenda", "Equipo", "Asistente de voz", "Ajustes"),
            SettingsSection.AJUSTES.map { it.title },
        )
        assertEquals(SettingsSection.ASISTENTE, SettingsSection.fromKey("asistente"))
        // Reservas and Plano are bottom-bar tabs, not Ajustes sections.
        assertNull(SettingsSection.fromKey("reservas"))
        assertNull(SettingsSection.fromKey("plano"))
        assertNull(SettingsSection.fromKey("nope"))
        assertNull(SettingsSection.fromKey(null))
    }

    @Test
    fun `time and color formats`() {
        assertTrue(SettingsValidation.isValidTime("13:00"))
        assertTrue(SettingsValidation.isValidTime("23:59"))
        assertFalse(SettingsValidation.isValidTime("24:00"))
        assertFalse(SettingsValidation.isValidTime("9:00"))
        assertTrue(SettingsValidation.isValidColor("#0f172A"))
        assertFalse(SettingsValidation.isValidColor("0f172a"))
        assertEquals("13:00", SettingsValidation.shortTime("13:00:00"))
    }

    @Test
    fun `grace period and assistant name limits`() {
        assertEquals(10, SettingsValidation.gracePeriod(" 10 "))
        assertNull(SettingsValidation.gracePeriod("-1"))
        assertNull(SettingsValidation.gracePeriod("241"))
        assertNull(SettingsValidation.gracePeriod("diez"))
        assertEquals("Mara", SettingsValidation.assistantName(" Mara "))
        assertNull(SettingsValidation.assistantName(" "))
        assertNull(SettingsValidation.assistantName("x".repeat(25)))
    }

    @Test
    fun `form errors`() {
        assertNull(SettingsValidation.shiftError("Comidas", "13:00", "16:30", setOf(1)))
        assertNotNull(SettingsValidation.shiftError("Comidas", "13:00", "16:30", emptySet()))
        assertNotNull(SettingsValidation.shiftError("", "13:00", "16:30", setOf(1)))
        assertNull(SettingsValidation.roomError("Terraza", "1000", "800", "#0f172a"))
        assertNotNull(SettingsValidation.roomError("Terraza", "100", "800", "#0f172a"))
        assertNull(SettingsValidation.tableTypeError("Mesa 4", "4", "80", "80", "#3b82f6"))
        assertNotNull(SettingsValidation.tableTypeError("Mesa 4", "0", "80", "80", "#3b82f6"))
    }

    @Test
    fun `days label`() {
        assertEquals("Todos los días", SettingsValidation.daysLabel(listOf(1, 2, 3, 4, 5, 6, 7)))
        assertEquals("V S D", SettingsValidation.daysLabel(listOf(7, 5, 6)))
    }
}
