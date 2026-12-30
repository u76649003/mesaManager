package com.mesamanager.native_app.data.repository

import com.mesamanager.native_app.data.model.Reservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/*
 * Alta de reservas idempotente (#28), mismo contrato que la web:
 * - `request_id` estable hasta que el servidor confirma la reserva.
 * - Un servidor con claves (pendiente de #25) devuelve 409 / PT409 si la clave
 *   llega con otro cuerpo. El servidor actual la ignora, así que antes de repetir
 *   se busca la reserva que pudo crear el intento anterior y se reutiliza.
 */

const val DURATION_MIN = 15
const val DURATION_MAX = 720

fun validDuration(minutes: Int) = minutes in DURATION_MIN..DURATION_MAX

/** Fallo de una llamada ya clasificado, para que la lógica no dependa de supabase-kt. */
sealed class CallFailure(message: String) : Exception(message) {
    /** Red, timeout o 5xx: el alta pudo llegar o no. */
    class Transient(message: String) : CallFailure(message)
    /** Misma clave con otro cuerpo. */
    class KeyReused(message: String) : CallFailure(message)
    /** Mesa o grupo ocupado en ese intervalo. */
    class TableConflict(message: String) : CallFailure(message)
    class Rejected(message: String) : CallFailure(message)
}

fun classifyFailure(statusCode: Int?, message: String?, isNetwork: Boolean): CallFailure {
    val msg = message.orEmpty()
    return when {
        msg.contains("key_reused") || msg.contains("PT409") -> CallFailure.KeyReused(msg)
        msg.contains("table_conflict") -> CallFailure.TableConflict(msg)
        statusCode == 409 -> CallFailure.KeyReused(msg)
        isNetwork || statusCode == null || statusCode == 408 || statusCode == 429 || statusCode >= 500 ->
            CallFailure.Transient(msg)
        else -> CallFailure.Rejected(msg)
    }
}

sealed class CreateOutcome {
    data class Created(val reservation: Reservation, val reconciled: Boolean) : CreateOutcome()
    object KeyReused : CreateOutcome()
    object TableConflict : CreateOutcome()
    /**
     * [unverified]: el alta pudo guardarse y no se ha podido comprobar. No se ha
     * vuelto a enviar, porque con el servidor actual eso la duplicaría.
     */
    data class Failed(val retryable: Boolean, val message: String, val unverified: Boolean = false) : CreateOutcome()
}

/** Búsqueda del alta de un intento anterior. Un error de lectura no equivale a "no existe". */
sealed class CheckResult {
    data class Found(val reservation: Reservation) : CheckResult()
    object Absent : CheckResult()
    data class Unknown(val message: String) : CheckResult()
}

const val CHECK_ATTEMPTS = 3

private val fingerprintJson = Json { encodeDefaults = true }

/** Huella del cuerpo sin la clave. table_ids forma parte de la asignación (varias mesas, #51). */
fun ReservationPayload.fingerprint(): String =
    fingerprintJson.encodeToString(copy(request_id = null, table_ids = table_ids?.sorted(), expected_table_ids = expected_table_ids?.sorted()))

private fun normalizeTime(t: String) = t.split(":").let {
    "${it.getOrElse(0) { "0" }.padStart(2, '0')}:${it.getOrElse(1) { "0" }.padStart(2, '0')}"
}

fun Reservation.matches(p: ReservationPayload): Boolean =
    status != "cancelled" &&
        guest_name.trim() == p.guest_name.trim() &&
        party_size == p.party_size &&
        date == p.date &&
        normalizeTime(time) == normalizeTime(p.time) &&
        duration_minutes == p.duration_minutes &&
        if ((p.table_ids?.size ?: 0) > 1) {
            // El grupo lo elige o crea el servidor: se compara por las mesas asignadas.
            table_id == null && group_id != null && assigned_tables.sorted() == p.table_ids!!.sorted()
        } else {
            table_id == p.table_id && group_id == p.group_id
        }

fun backoffMillis(attempt: Int): Long = minOf(4000L, 500L shl (attempt - 1))

class IdempotentCreator(
    private val rpc: suspend (ReservationPayload) -> Reservation,
    /** Candidatas creadas desde [since] con la misma fecha y cliente. */
    private val findExisting: suspend (ReservationPayload, since: String) -> List<Reservation>,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun create(
        payload: ReservationPayload,
        intent: StoredIntent,
        previous: ReservationPayload?,
        maxAttempts: Int = 3,
    ): CreateOutcome {
        var uncertain = previous != null

        // Solo se repite la lectura, nunca el alta.
        suspend fun check(body: ReservationPayload): CheckResult {
            var message = "No se ha podido comprobar el alta"
            for (i in 1..CHECK_ATTEMPTS) {
                try {
                    val found = findExisting(body, intent.startedAt).firstOrNull { it.matches(body) }
                    return if (found != null) CheckResult.Found(found) else CheckResult.Absent
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message ?: message
                    if (i < CHECK_ATTEMPTS) sleep(backoffMillis(i))
                }
            }
            return CheckResult.Unknown(message)
        }
        val unverified = CreateOutcome.Failed(true, "No se ha podido comprobar si el alta se guardó", unverified = true)

        if (previous != null && previous.fingerprint() != payload.fingerprint()) {
            when (check(previous)) {
                is CheckResult.Found -> return CreateOutcome.KeyReused
                is CheckResult.Unknown -> return unverified
                CheckResult.Absent -> Unit
            }
        }

        for (attempt in 1..maxAttempts) {
            if (uncertain) {
                // Un alta en duda solo se repite si la comprobación confirma que no existe.
                when (val prior = check(payload)) {
                    is CheckResult.Found -> return CreateOutcome.Created(prior.reservation, true)
                    is CheckResult.Unknown -> return unverified
                    CheckResult.Absent -> Unit
                }
            }
            try {
                return CreateOutcome.Created(rpc(payload.copy(request_id = intent.id)), false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CallFailure.KeyReused) {
                return CreateOutcome.KeyReused
            } catch (e: CallFailure.TableConflict) {
                if (uncertain) {
                    when (val prior = check(payload)) {
                        is CheckResult.Found -> return CreateOutcome.Created(prior.reservation, true)
                        is CheckResult.Unknown -> return unverified
                        CheckResult.Absent -> Unit
                    }
                }
                return CreateOutcome.TableConflict
            } catch (e: CallFailure.Rejected) {
                return CreateOutcome.Failed(false, e.message.orEmpty())
            } catch (e: CallFailure.Transient) {
                uncertain = true
            }
            if (attempt < maxAttempts) sleep(backoffMillis(attempt))
        }
        return when (val prior = check(payload)) {
            is CheckResult.Found -> CreateOutcome.Created(prior.reservation, true)
            is CheckResult.Unknown -> unverified
            CheckResult.Absent -> CreateOutcome.Failed(true, "Sin conexión con el servidor")
        }
    }
}

/* ── Intención persistente ─────────────────────────────────────────── */

interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

@Serializable
data class StoredIntent(
    val id: String,
    val fingerprint: String,
    val startedAt: String,
    val body: ReservationPayload,
)

data class ClaimedIntent(val intent: StoredIntent, val resumed: Boolean, val changed: Boolean)

class ReservationIntents(
    private val store: KeyValueStore,
    private val now: () -> String,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun slot(actor: String, channel: String) = "reservation-intent-v1:$actor:$channel"

    fun claim(slot: String, body: ReservationPayload): ClaimedIntent {
        val clean = body.copy(request_id = null)
        val fp = clean.fingerprint()
        store.get(slot)?.let { raw ->
            runCatching { json.decodeFromString<StoredIntent>(raw) }.getOrNull()?.let {
                return ClaimedIntent(it, resumed = true, changed = it.fingerprint != fp)
            }
        }
        val intent = StoredIntent(newId(), fp, now(), clean)
        store.put(slot, json.encodeToString(intent))
        return ClaimedIntent(intent, resumed = false, changed = false)
    }

    fun release(slot: String, id: String) {
        val raw = store.get(slot) ?: return
        val current = runCatching { json.decodeFromString<StoredIntent>(raw) }.getOrNull()
        if (current == null || current.id == id) store.remove(slot)
    }
}

/* ── Grupos ───────────────────────────────────────────────────────── */

data class GroupMembers(val id: String, val memberIds: List<String>, val isActive: Boolean = true)

fun List<GroupMembers>.exactGroup(tableIds: List<String>): GroupMembers? {
    val wanted = tableIds.toSet()
    return firstOrNull { it.isActive && it.memberIds.size == wanted.size && it.memberIds.toSet() == wanted }
}
