package com.mesamanager.native_app.data.repository

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

/** Edición de campos por ui_update_reservation en lugar de PATCH directo. */
class ReservationUpdateParamsTest {

    @Test
    fun `sends id and only the received fields`() {
        val params = reservationUpdateParams("r-1", mapOf("date" to "2026-12-31", "time" to "21:30"))
        assertEquals(setOf("p_id", "p_data"), params.keys)
        assertEquals(JsonPrimitive("r-1"), params["p_id"])
        val data = params["p_data"] as JsonObject
        assertEquals(setOf("date", "time"), data.keys)
        assertEquals(JsonPrimitive("2026-12-31"), data["date"])
        assertEquals(JsonPrimitive("21:30"), data["time"])
    }

    @Test
    fun `party size goes as a number`() {
        val data = reservationUpdateParams("r-1", mapOf("party_size" to " 6 "))["p_data"] as JsonObject
        assertEquals(JsonPrimitive(6), data["party_size"])
    }

    @Test
    fun `non numeric party size is passed as text for the server to reject`() {
        val data = reservationUpdateParams("r-1", mapOf("party_size" to "seis"))["p_data"] as JsonObject
        assertEquals(JsonPrimitive("seis"), data["party_size"])
    }
}
