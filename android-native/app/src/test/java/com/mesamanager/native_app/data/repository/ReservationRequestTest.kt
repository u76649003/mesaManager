package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.model.Reservation
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Datos ficticios. Servidor simulado sin soporte de claves, como el actual.
class ReservationRequestTest {
    private val base = ReservationPayload(
        guest_name = "Cliente Prueba G56", party_size = 6, date = "2026-12-31", time = "14:00",
        duration_minutes = 90, group_id = "g-56", room_id = "room-1",
    )
    private val intent = StoredIntent("k-1", base.fingerprint(), "2026-12-29T10:00:00Z", base)

    private class FakeServer(var loseResponses: Int = 0, var failBefore: Int = 0) {
        val rows = mutableListOf<Reservation>()
        val keys = mutableListOf<String?>()
        suspend fun rpc(p: ReservationPayload): Reservation {
            keys += p.request_id
            if (failBefore > 0) { failBefore--; throw CallFailure.Transient("timeout") }
            synchronized(rows) {
                if (rows.any { it.date == p.date && it.group_id == p.group_id && it.table_id == p.table_id && it.time.take(5) == p.time.take(5) }) {
                    throw CallFailure.TableConflict("table_conflict")
                }
                val row = Reservation(
                    id = "r-${rows.size + 1}", guest_name = p.guest_name, party_size = p.party_size, date = p.date,
                    time = "${p.time}:00", duration_minutes = p.duration_minutes, table_id = p.table_id, group_id = p.group_id,
                )
                rows += row
                if (loseResponses > 0) { loseResponses--; throw CallFailure.Transient("connection reset") }
                return row
            }
        }
        fun creator() = IdempotentCreator(::rpc, { _, _ -> synchronized(rows) { rows.toList() } }, sleep = {})
    }

    @Test fun classifiesFailures() {
        assertTrue(classifyFailure(409, "key_reused", false) is CallFailure.KeyReused)
        assertTrue(classifyFailure(400, "table_conflict", false) is CallFailure.TableConflict)
        assertTrue(classifyFailure(503, "upstream", false) is CallFailure.Transient)
        assertTrue(classifyFailure(null, "reset", true) is CallFailure.Transient)
        assertTrue(classifyFailure(400, "not_authorized", false) is CallFailure.Rejected)
    }

    @Test fun durationRange() {
        assertTrue(validDuration(15)); assertTrue(validDuration(720))
        assertFalse(validDuration(14)); assertFalse(validDuration(721))
    }

    @Test fun sendsKeyAndCreatesOnce() = runBlocking {
        val s = FakeServer()
        val out = s.creator().create(base, intent, previous = null)
        assertTrue(out is CreateOutcome.Created)
        assertEquals(listOf<String?>("k-1"), s.keys)
        assertEquals(1, s.rows.size)
    }

    @Test fun lostResponseReusesReservation() = runBlocking {
        val s = FakeServer(loseResponses = 1)
        val out = s.creator().create(base, intent, previous = null)
        assertTrue(out is CreateOutcome.Created && out.reconciled)
        assertEquals(1, s.rows.size)
    }

    @Test fun offlineThenOnlineCreatesOnceWithSameKey() = runBlocking {
        val s = FakeServer(failBefore = 2)
        val out = s.creator().create(base, intent, previous = null)
        assertTrue(out is CreateOutcome.Created)
        assertEquals(listOf<String?>("k-1", "k-1", "k-1"), s.keys)
        assertEquals(1, s.rows.size)
    }

    @Test fun persistentOfflineIsRetryableWithoutRows() = runBlocking {
        val s = FakeServer(failBefore = 99)
        val out = s.creator().create(base, intent, previous = null)
        assertEquals(CreateOutcome.Failed(true, "Sin conexión con el servidor"), out)
        assertEquals(0, s.rows.size)
    }

    @Test fun resumedAfterAppRestartFindsPriorReservation() = runBlocking {
        val s = FakeServer(loseResponses = 1)
        runCatching { s.rpc(base.copy(request_id = "k-1")) }
        val out = s.creator().create(base, intent, previous = base)
        assertTrue(out is CreateOutcome.Created && out.reconciled)
        assertEquals(1, s.rows.size)
    }

    @Test fun sameKeyDifferentBodyIs409() = runBlocking {
        val s = FakeServer(loseResponses = 1)
        runCatching { s.rpc(base.copy(request_id = "k-1")) }
        val out = s.creator().create(base.copy(party_size = 7), intent, previous = base)
        assertEquals(CreateOutcome.KeyReused, out)
        assertEquals(1, s.rows.size)
    }

    @Test fun serverKeyConflictIsReported() = runBlocking {
        val c = IdempotentCreator({ throw CallFailure.KeyReused("PT409") }, { _, _ -> emptyList() }, sleep = {})
        assertEquals(CreateOutcome.KeyReused, c.create(base, intent, previous = null))
    }

    @Test fun simultaneousWebAndAndroidCreateOnlyOne() = runBlocking {
        val s = FakeServer()
        val c = s.creator()
        val results = listOf(
            async { c.create(base, intent.copy(id = "web"), null) },
            async { c.create(base.copy(guest_name = "Cliente Android"), intent.copy(id = "android"), null) },
        ).awaitAll()
        assertEquals(1, results.count { it is CreateOutcome.Created })
        assertEquals(1, results.count { it == CreateOutcome.TableConflict })
        assertEquals(1, s.rows.size)
    }

    @Test fun matchingRequiresSameAllocationAndActiveStatus() {
        val row = Reservation(guest_name = "Cliente Prueba G56", party_size = 6, date = "2026-12-31", time = "14:00:00", group_id = "g-56")
        assertTrue(row.matches(base))
        assertFalse(row.copy(status = "cancelled").matches(base))
        assertFalse(row.copy(group_id = null, table_id = "t6").matches(base))
        assertFalse(row.copy(duration_minutes = 120).matches(base))
    }

    @Test fun intentPersistsUntilReleased() {
        val map = mutableMapOf<String, String>()
        val store = object : KeyValueStore {
            override fun get(key: String) = map[key]
            override fun put(key: String, value: String) { map[key] = value }
            override fun remove(key: String) { map.remove(key) }
        }
        var n = 0
        val intents = ReservationIntents(store, { "2026-12-29T10:00:00Z" }, { "id-${++n}" })
        val slot = intents.slot("u1", "android-sheet")
        val first = intents.claim(slot, base.copy(request_id = "ignored"))
        assertFalse(first.resumed)
        assertNull(first.intent.body.request_id)
        val again = intents.claim(slot, base)
        assertEquals("id-1", again.intent.id)
        assertTrue(again.resumed); assertFalse(again.changed)
        assertTrue(intents.claim(slot, base.copy(party_size = 8)).changed)
        intents.release(slot, "other")
        assertEquals(1, map.size)
        intents.release(slot, "id-1")
        assertEquals(0, map.size)
    }

    @Test fun reusesExactActiveGroup() {
        val groups = listOf(
            GroupMembers("g1", listOf("a", "b", "c")),
            GroupMembers("g2", listOf("b", "a")),
            GroupMembers("g3", listOf("a", "b"), isActive = false),
        )
        assertEquals("g2", groups.exactGroup(listOf("a", "b"))?.id)
        assertNull(groups.exactGroup(listOf("a", "d")))
    }
}
