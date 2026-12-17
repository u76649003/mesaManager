package com.mesamanager.native_app.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataQueryGuardTest {
    @Test
    fun `restaurant data requests are guarded`() {
        listOf(
            "¿Hay mesas libres para 4?",
            "cuántas reservas hay hoy",
            "Reserva para Pedro 4 personas a las 21",
            "resumen del servicio",
            "cancela la reserva de Luis",
        ).forEach { assertTrue(it, DataQueryGuard.isDataQuery(it)) }
    }

    @Test
    fun `general questions are not guarded`() {
        listOf("¿Cuál es la capital de España?", "hola", "gracias, eso es todo")
            .forEach { assertFalse(it, DataQueryGuard.isDataQuery(it)) }
    }
}
