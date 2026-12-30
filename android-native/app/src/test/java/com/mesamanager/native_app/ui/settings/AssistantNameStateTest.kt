package com.mesamanager.native_app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Issue 24: the assistant name stays visible on errors, never from another session. */
class AssistantNameStateTest {
    @Test fun settingsAreOnlyReusedForTheSameUser() {
        assertTrue(sameSession("user-a", "user-a"))
        assertFalse(sameSession("user-a", "user-b"))
        assertFalse(sameSession(null, "user-a"))
        assertFalse(sameSession("user-a", null))
        assertFalse(sameSession(null, null))
    }

    @Test fun noticeExplainsEveryErrorState() {
        assertNull(assistantNameNotice(hasSettings = true, loading = false, error = null))
        assertEquals(
            "No se pudo actualizar. Se muestra el último nombre leído en esta sesión.",
            assistantNameNotice(hasSettings = true, loading = false, error = "x"),
        )
        assertEquals("Leyendo el nombre del asistente…", assistantNameNotice(false, true, null))
        assertEquals(
            "No se pudo leer el nombre del asistente de este restaurante. Pulsa Reintentar.",
            assistantNameNotice(false, false, "x"),
        )
    }
}
