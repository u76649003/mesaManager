package com.mesamanager.native_app.data.repository

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** QA C7: a section must never send another section's (possibly stale) values. */
class TenantSettingsUpdateTest {

    @Test
    fun `grace period save leaves bizum and assistant untouched`() {
        val params = TenantSettingsUpdate(gracePeriodMinutes = 15).toRpcParams()
        assertEquals(JsonPrimitive(15), params["p_grace_period_minutes"])
        assertEquals(JsonNull, params["p_bizum_phone"])
        assertEquals(JsonNull, params["p_bizum_name"])
        assertEquals(JsonNull, params["p_assistant_name"])
    }

    @Test
    fun `bizum save sends only bizum fields, empty string clears`() {
        val params = TenantSettingsUpdate(bizumPhone = "699888777", bizumName = "").toRpcParams()
        assertEquals(JsonPrimitive("699888777"), params["p_bizum_phone"])
        assertEquals(JsonPrimitive(""), params["p_bizum_name"])
        assertEquals(JsonNull, params["p_grace_period_minutes"])
        assertEquals(JsonNull, params["p_assistant_name"])
    }

    @Test
    fun `empty update is detected`() {
        assertTrue(TenantSettingsUpdate().isEmpty())
    }
}
