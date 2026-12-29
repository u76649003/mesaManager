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
    data class Failed(val retryable: Boolean, val message: String) : CreateOutcome()
}

private val fingerprintJson = Json { encodeDefaults = true }

/** Huella del cuerpo sin la clave ni la lista auxiliar de mesas. */
fun ReservationPayload.fingerprint(): String =
    fingerprintJson.encodeToString(copy(request_id = null, table_ids = null))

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
        table_id == p.table_id &&
        group_id == p.group_id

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

        suspend fun reconcileWith(body: ReservationPayload): Reservation? = try {
            findExisting(body, intent.startedAt).firstOrNull { it.matches(body) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        if (previous != null && previous.fingerprint() != payload.fingerprint() && reconcileWith(previous) != null) {
            return CreateOutcome.KeyReused
        }

        for (attempt in 1..maxAttempts) {
            if (uncertain) reconcileWith(payload)?.let { return CreateOutcome.Created(it, true) }
            try {
                return CreateOutcome.Created(rpc(payload.copy(request_id = intent.id)), false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: CallFailure.KeyReused) {
                return CreateOutcome.KeyReused
            } catch (e: CallFailure.TableConflict) {
                if (uncertain) reconcileWith(payload)?.let { return CreateOutcome.Created(it, true) }
                return CreateOutcome.TableConflict
            } catch (e: CallFailure.Rejected) {
                return CreateOutcome.Failed(false, e.message.orEmpty())
            } catch (e: CallFailure.Transient) {
                uncertain = true
            }
            if (attempt < maxAttempts) sleep(backoffMillis(attempt))
        }
        reconcileWith(payload)?.let { return CreateOutcome.Created(it, true) }
        return CreateOutcome.Failed(true, "Sin conexión con el servidor")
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
