package com.mesamanager.native_app.ui.reservation

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.repository.EditFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/**
 * Contrato de la edición contra una pila Supabase LOCAL con las migraciones de main.
 * Se salta si no hay variables; solo acepta 127.0.0.1/localhost para no tocar un remoto.
 *
 *   MM_LOCAL_URL=http://127.0.0.1:<puerto> MM_LOCAL_ANON=<anon local> \
 *   MM_LOCAL_EMAIL=<usuario owner de prueba> MM_LOCAL_PASSWORD=<su contraseña> \
 *   MM_LOCAL_TABLES=<M1>,<M2>,<M3>,<M4>,<T1> MM_LOCAL_ROOMS=<sala>,<terraza>
 *   ./gradlew :app:testPlayDebugUnitTest --tests '*ReservationEditLocalStackTest*'
 *
 * M1–M4 en la sala, T1 en la terraza, todas de 4 plazas (tipo con capacidad).
 */
class ReservationEditLocalStackTest {
    private val env = System.getenv()
    private val url = env["MM_LOCAL_URL"].orEmpty().trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var token: String
    private lateinit var m: List<String>
    private lateinit var rooms: List<String>
    private val created = mutableListOf<String>()
    private val date = "2027-03-${(10..28).random()}"

    @Before
    fun setUp() {
        assumeTrue("Sin pila local", Regex("""http://(127\.0\.0\.1|localhost):\d+""").matches(url))
        m = env["MM_LOCAL_TABLES"].orEmpty().split(",")
        rooms = env["MM_LOCAL_ROOMS"].orEmpty().split(",")
        val (code, body) = http(
            "POST", "/auth/v1/token?grant_type=password",
            buildJsonObject { put("email", env["MM_LOCAL_EMAIL"]); put("password", env["MM_LOCAL_PASSWORD"]) }, auth = false,
        )
        check(code == 200) { "login local $code" }
        token = json.parseToJsonElement(body).jsonObject["access_token"]!!.jsonPrimitive.content
    }

    @After
    fun tearDown() {
        if (::token.isInitialized) created.forEach { rpc("ui_delete_reservation", buildJsonObject { put("p_id", it) }) }
    }

    private fun http(method: String, path: String, body: JsonElement?, auth: Boolean = true): Pair<Int, String> {
        val c = URL(url + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("apikey", env["MM_LOCAL_ANON"])
        c.setRequestProperty("Authorization", "Bearer " + if (auth) token else env["MM_LOCAL_ANON"])
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        return code to text
    }

    private fun rpc(name: String, body: JsonObject) = http("POST", "/rest/v1/rpc/$name", body)

    private fun create(name: String, tables: List<String>, time: String = "14:00", people: Int = 6): Reservation {
        val (code, body) = rpc("ui_create_reservation", buildJsonObject {
            put("p_data", buildJsonObject {
                put("guest_name", name); put("party_size", people); put("date", date); put("time", time)
                put("duration_minutes", 90); put("room_id", rooms[0]); put("status", "confirmed")
                put("payment_status", "no_payment_required")
                if (tables.size == 1) put("table_id", tables[0])
                else put("table_ids", JsonArray(tables.map(::JsonPrimitive)))
            })
        })
        check(code == 200) { "alta local $code $body" }
        return json.decodeFromString<Reservation>(body).also { created += it.id }
    }

    private suspend fun read(id: String): Reservation? {
        val (code, body) = http("GET", "/rest/v1/reservations?id=eq.$id&select=*", null)
        if (code != 200) throw java.io.IOException("lectura $code")
        return json.decodeFromString<List<Reservation>>(body).firstOrNull()
    }

    // Igual que ReservationRepository.updateReservation: p_id + p_data; los errores como EditFailure.
    private suspend fun update(id: String, data: JsonObject): Reservation {
        val (code, body) = rpc("ui_update_reservation", buildJsonObject { put("p_id", id); put("p_data", data) })
        if (code != 200) throw EditFailure(code, body, isNetwork = false)
        return json.decodeFromString(body)
    }

    private val editor = ReservationEditor(::read, ::update)
    private val roomOf: (String) -> String? = { id -> if (id == m[4]) rooms[1] else rooms[0] }

    private suspend fun edit(r: Reservation, force: Boolean = false, change: (EditForm) -> EditForm): EditOutcome {
        val t = originalTables(r, null)
        return editor.save(r, t, change(EditForm.from(r, t)), roomOf, null, force)
    }

    @Test
    fun editKeepsTablesAndHandlesConflictsAndErrors() = runBlocking {
        val r = create("QA edit ${System.nanoTime()}", listOf(m[2], m[3]))
        val group = r.group_id!!
        assertEquals(listOf(m[2], m[3]).sorted(), r.assigned_tables.sorted())

        // F1 web: cambiar nombre y hora conserva el grupo M3+M4.
        val s1 = (edit(r) { it.copy(guestName = "QA editado", time = "14:30") } as EditOutcome.Saved).reservation
        assertEquals("QA editado", s1.guest_name)
        assertEquals("14:30", hhmm(s1.time))
        assertEquals(group, s1.group_id)
        assertEquals(listOf(m[2], m[3]).sorted(), s1.assigned_tables.sorted())
        assertEquals("confirmed", s1.status)
        assertEquals("no_payment_required", s1.payment_status)

        // Otro cliente cambia las notas: mi cambio de personas no choca y no pisa sus notas.
        rpc("ui_update_reservation", buildJsonObject { put("p_id", r.id); put("p_data", buildJsonObject { put("notes", "Alergia") }) })
        val s2 = (edit(s1) { it.copy(partySize = 7) } as EditOutcome.Saved).reservation
        assertEquals(7, s2.party_size)
        assertEquals("Alergia", s2.notes)

        // Otro cliente cambia la hora: mi cambio de hora es conflicto y no se envía; con force, sí.
        rpc("ui_update_reservation", buildJsonObject { put("p_id", r.id); put("p_data", buildJsonObject { put("time", "15:00") }) })
        val conflict = edit(s2) { it.copy(time = "16:00") }
        assertEquals(setOf("time"), (conflict as EditOutcome.Conflict).keys)
        assertEquals("15:00", hhmm(read(r.id)!!.time))
        val forced = (edit(s2, force = true) { it.copy(time = "16:00") } as EditOutcome.Saved).reservation
        assertEquals("16:00", hhmm(forced.time))

        // Cambio a una mesa: M1.
        val s3 = (edit(forced) { it.copy(tableIds = listOf(m[0]), partySize = 4) } as EditOutcome.Saved).reservation
        assertEquals(m[0], s3.table_id)
        assertNull(s3.group_id)
        assertEquals(listOf(m[0]), s3.assigned_tables)

        // Más personas que plazas: mensaje de aforo.
        assertEquals(
            EditOutcome.Failed("Las mesas asignadas no tienen plazas suficientes para esas personas. Elige otra mesa o reduce las personas."),
            edit(s3) { it.copy(partySize = 9) },
        )

        // Mesa ocupada a esa hora: table_conflict legible.
        create("QA otra ${System.nanoTime()}", listOf(m[1]), time = "16:00", people = 2)
        assertEquals(
            EditOutcome.Failed("La mesa ya está reservada a esa hora. Elige otra mesa u otra hora."),
            edit(s3) { it.copy(tableIds = listOf(m[1])) },
        )

        // Otra sala: T1 en la terraza.
        val s4 = (edit(s3) { it.copy(tableIds = listOf(m[4])) } as EditOutcome.Saved).reservation
        assertEquals(m[4], s4.table_id)
        assertEquals(rooms[1], s4.room_id)

        // Quitar mesas de forma explícita.
        val s5 = (edit(s4) { it.copy(tableIds = emptyList()) } as EditOutcome.Saved).reservation
        assertNull(s5.table_id)
        assertNull(s5.group_id)
        assertTrue(s5.assigned_tables.isEmpty())

        // Datos no válidos (correo vacío no; duración fuera de rango se para en el cliente).
        assertEquals(EditOutcome.Failed("La duración debe estar entre 15 y 720 minutos."), edit(s5) { it.copy(durationMinutes = 5) })
        assertEquals("confirmed", read(r.id)!!.status)
    }
}
