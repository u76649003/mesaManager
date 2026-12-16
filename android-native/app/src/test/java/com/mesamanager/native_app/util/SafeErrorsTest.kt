package com.mesamanager.native_app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AND-005 C1: network errors must never expose Authorization / apikey. Fake tokens only. */
class SafeErrorsTest {

    private val fakeJwt = "eyJhbGciOiJIUzI1NiJ9.eyJyb2xlIjoiYW5vbiJ9.ZmFrZS1zaWduYXR1cmU"

    // Shape of supabase-kt HttpRequestException / RestException messages
    private val leakyMessage = """
        HTTP request to https://example.supabase.co/rest/v1/rpc/ui_create_reservation (POST) failed with message: Unable to resolve host
        URL: https://example.supabase.co/rest/v1/rpc/ui_create_reservation
        Headers: [Authorization=[Bearer $fakeJwt], apikey=[$fakeJwt], Content-Type=[application/json]]
        Http Method: POST
    """.trimIndent()

    private fun assertNoSecrets(s: String) {
        assertFalse(s, s.contains(fakeJwt))
        assertFalse(s, s.contains("eyJ"))
        assertFalse(s, s.contains("Bearer", ignoreCase = true) && s.contains(fakeJwt))
    }

    @Test fun `user message is generic and has no secrets`() {
        val e = java.io.IOException(leakyMessage)
        val msg = SafeErrors.userMessage(e)
        assertEquals(SafeErrors.GENERIC_NETWORK, msg)
        assertNoSecrets(msg)
        assertFalse(msg.contains("apikey", ignoreCase = true))
        assertFalse(msg.contains("Authorization", ignoreCase = true))
        assertFalse(msg.contains("supabase.co"))
    }

    @Test fun `unknown error falls back to generic text, never the raw message`() {
        val msg = SafeErrors.userMessage(RuntimeException(leakyMessage), "Error al guardar")
        assertEquals("Error al guardar", msg)
    }

    @Test fun `wrapped network cause is detected`() {
        val e = RuntimeException(leakyMessage, java.net.UnknownHostException("example.supabase.co"))
        assertEquals(SafeErrors.GENERIC_NETWORK, SafeErrors.userMessage(e))
    }

    @Test fun `domain codes map to friendly text`() {
        assertEquals(
            "La mesa ya está reservada en ese horario.",
            SafeErrors.userMessage(RuntimeException("table_conflict\n$leakyMessage")),
        )
    }

    @Test fun `redact masks bearer, apikey and jwt for logs`() {
        val r = SafeErrors.redact(leakyMessage)
        assertNoSecrets(r)
        assertTrue(r, r.contains("***"))
        val r2 = SafeErrors.redact("Authorization: Bearer abc.def.ghi apikey: sb_publishable_FAKE123 url?key=FAKEKEY&x=1")
        assertFalse(r2, r2.contains("abc.def.ghi"))
        assertFalse(r2, r2.contains("sb_publishable_FAKE123"))
        assertFalse(r2, r2.contains("FAKEKEY"))
    }
}
