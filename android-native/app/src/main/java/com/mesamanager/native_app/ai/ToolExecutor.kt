package com.mesamanager.native_app.ai

import com.mesamanager.native_app.util.SafeErrors

import android.util.Log
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.FloorRepository
import com.mesamanager.native_app.data.repository.ReservationPayload
import com.mesamanager.native_app.data.repository.ReservationRepository
import kotlinx.datetime.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn

private const val TAG = "ToolExecutor"

sealed class ToolResult {
    /** Tool executed; response is a string to feed back to AI */
    data class Success(val result: String) : ToolResult()
    /** Tool needs user confirmation before executing */
    data class NeedsConfirmation(val action: PendingAction, val confirmationQuestion: String) : ToolResult()
    /** Tool failed — descriptive error message */
    data class Failure(val message: String) : ToolResult()
    /** Unknown tool name */
    data class UnknownTool(val name: String) : ToolResult()
}

/**
 * Executes tool calls from the AI against real MesaManager repositories.
 * The AI never touches Supabase directly — all mutations go through here.
 */
class ToolExecutor(
    private val floorRepo: FloorRepository,
    private val reservationRepo: ReservationRepository,
) {
    private val today get() = Clock.System.todayIn(TimeZone.currentSystemDefault())
    private val todayStr get() = today.toString()
    private val tomorrowStr get() = today.plus(1, DateTimeUnit.DAY).toString()

    suspend fun execute(call: AIToolCall, context: ConversationContext): ToolResult {
        Log.d(TAG, "Execute tool: ${call.name} args=${call.arguments}")
        return when (call.name) {
            "consultar_estado_restaurante"  -> consultarEstado()
            "consultar_mesas"               -> consultarMesas()
            "consultar_mesas_libres"        -> consultarMesasLibres(call.arguments)
            "buscar_mejor_mesa"             -> buscarMejorMesa(call.arguments)
            "consultar_reservas"            -> consultarReservas(call.arguments)
            "buscar_reserva"                -> buscarReserva(call.arguments, context)
            "crear_reserva"                 -> buildCreateReservation(call.arguments)
            "modificar_reserva"             -> buildModifyReservation(call.arguments, context)
            "cancelar_reserva"              -> buildCancelReservation(call.arguments, context)
            "sentar_reserva"                -> buildSeatReservation(call.arguments, context)
            else                            -> ToolResult.UnknownTool(call.name)
        }
    }

    // ── CONFIRMATIONS: execute the pending action after user says "sí" ────────

    suspend fun executePendingAction(action: PendingAction): ToolResult {
        return when (action) {
            is PendingAction.CreateReservation -> {
                try {
                    reservationRepo.createReservation(action.payload)
                    ToolResult.Success("Reserva creada. ${action.description}")
                } catch (e: Exception) {
                    SafeErrors.log(TAG, "createReservation failed", e)
                    ToolResult.Failure("No se pudo crear la reserva: ${SafeErrors.userMessage(e)}")
                }
            }
            is PendingAction.CancelReservation -> {
                try {
                    reservationRepo.cancelReservation(action.reservationId)
                    ToolResult.Success("Reserva cancelada. ${action.description}")
                } catch (e: Exception) {
                    SafeErrors.log(TAG, "cancelReservation failed", e)
                    ToolResult.Failure("No se pudo cancelar la reserva: ${SafeErrors.userMessage(e)}")
                }
            }
            is PendingAction.ModifyReservation -> {
                try {
                    val updates = mutableMapOf<String, String>()
                    action.newDate?.let { updates["date"] = it }
                    action.newTime?.let { updates["time"] = it }
                    action.newPartySize?.let { updates["party_size"] = it.toString() }
                    // Note: Supabase update with arbitrary fields
                    reservationRepo.updateReservationFields(action.reservationId, updates)
                    ToolResult.Success("Reserva modificada. ${action.description}")
                } catch (e: Exception) {
                    SafeErrors.log(TAG, "modifyReservation failed", e)
                    ToolResult.Failure("No se pudo modificar la reserva: ${SafeErrors.userMessage(e)}")
                }
            }
            is PendingAction.SeatReservation -> {
                try {
                    floorRepo.updateTableStatus(action.tableId, "occupied")
                    reservationRepo.updateReservationStatus(action.reservationId, "seated")
                    ToolResult.Success("${action.guestName} sentado. ${action.description}")
                } catch (e: Exception) {
                    SafeErrors.log(TAG, "seatReservation failed", e)
                    ToolResult.Failure("No se pudo sentar la reserva: ${SafeErrors.userMessage(e)}")
                }
            }
        }
    }

    // ── Query tools (no confirmation needed) ─────────────────────────────────

    private suspend fun consultarEstado(): ToolResult {
        return try {
            val tables = floorRepo.getAllTables()
            val available = tables.count { it.status == "available" }
            val occupied = tables.count { it.status == "occupied" }
            val reserved = tables.count { it.status == "reserved" }
            val reservations = reservationRepo.getReservationsByDate(todayStr)
            ToolResult.Success(
                "Estado: ${tables.size} mesas en total. " +
                "$available libres, $occupied ocupadas, $reserved reservadas. " +
                "${reservations.size} reservas para hoy."
            )
        } catch (e: Exception) {
            ToolResult.Failure("Error consultando estado: ${SafeErrors.userMessage(e)}")
        }
    }

    private suspend fun consultarMesas(): ToolResult {
        return try {
            val tables = floorRepo.getAllTables()
            if (tables.isEmpty()) return ToolResult.Success("No hay mesas configuradas.")
            val lines = tables.map { t ->
                "${t.label ?: "Mesa ${t.id.take(6)}"}: cap=${t.capacity}, estado=${t.status}"
            }
            ToolResult.Success(lines.joinToString("\n"))
        } catch (e: Exception) {
            ToolResult.Failure("Error consultando mesas: ${SafeErrors.userMessage(e)}")
        }
    }

    private suspend fun consultarMesasLibres(args: Map<String, Any?>): ToolResult {
        return try {
            val partySize = (args["party_size"] as? Number)?.toInt()
            val roomId = args["room_id"] as? String
            var tables = floorRepo.getAllTables().filter { it.status == "available" }
            if (partySize != null) tables = tables.filter { (it.capacity ?: 0) >= partySize }
            if (roomId != null) tables = tables.filter { it.room_id == roomId }
            if (tables.isEmpty()) return ToolResult.Success("No hay mesas libres${if (partySize != null) " para $partySize personas" else ""}.")
            val lines = tables.map { t ->
                "${t.label ?: "Mesa ${t.id.take(6)}"} (${t.capacity ?: "?"} personas)"
            }
            ToolResult.Success("Mesas libres: ${lines.joinToString(", ")}")
        } catch (e: Exception) {
            ToolResult.Failure("Error consultando mesas libres: ${SafeErrors.userMessage(e)}")
        }
    }

    private suspend fun buscarMejorMesa(args: Map<String, Any?>): ToolResult {
        return try {
            val partySize = (args["party_size"] as? Number)?.toInt()
                ?: return ToolResult.Failure("Falta el número de personas")
            val tables = floorRepo.getAllTables()
                .filter { it.status == "available" && (it.capacity ?: 0) >= partySize }
                .sortedBy { it.capacity ?: 0 }  // smallest fitting table first
            val best = tables.firstOrNull()
                ?: return ToolResult.Success("No hay mesas libres para $partySize personas.")
            ToolResult.Success("Mejor mesa: ${best.label ?: "Mesa ${best.id.take(6)}"} (${best.capacity ?: "?"} personas) [id=${best.id}]")
        } catch (e: Exception) {
            ToolResult.Failure("Error buscando mesa: ${SafeErrors.userMessage(e)}")
        }
    }

    private suspend fun consultarReservas(args: Map<String, Any?>): ToolResult {
        return try {
            val dateArg = args["date"] as? String ?: "today"
            val date = when (dateArg) {
                "today", "hoy" -> todayStr
                "tomorrow", "mañana" -> tomorrowStr
                else -> dateArg
            }
            val reservations = reservationRepo.getReservationsByDate(date)
            if (reservations.isEmpty()) return ToolResult.Success("No hay reservas para $date.")
            val lines = reservations.sortedBy { it.time }.map { r ->
                "${r.time} — ${r.guest_name}, ${r.party_size} personas (${r.status}) [id=${r.id}]"
            }
            ToolResult.Success("Reservas para $date:\n${lines.joinToString("\n")}")
        } catch (e: Exception) {
            ToolResult.Failure("Error consultando reservas: ${SafeErrors.userMessage(e)}")
        }
    }

    private suspend fun buscarReserva(args: Map<String, Any?>, context: ConversationContext): ToolResult {
        return try {
            val guestName = args["guest_name"] as? String
                ?: return ToolResult.Failure("Falta el nombre del cliente")
            val dateArg = args["date"] as? String
            val date = when (dateArg) {
                null -> todayStr
                "today", "hoy" -> todayStr
                "tomorrow", "mañana" -> tomorrowStr
                else -> dateArg
            }
            val reservations = reservationRepo.getReservationsByDate(date)
                .filter { it.guest_name.contains(guestName, ignoreCase = true) }
            when {
                reservations.isEmpty() -> ToolResult.Success("No encontré reservas de $guestName para $date.")
                reservations.size == 1 -> {
                    val r = reservations[0]
                    ToolResult.Success("${r.guest_name}: ${r.time}, ${r.party_size} personas, estado=${r.status} [id=${r.id}]")
                }
                else -> {
                    val lines = reservations.sortedBy { it.time }.map { r ->
                        "${r.time} — ${r.party_size} personas [id=${r.id}]"
                    }
                    ToolResult.Success("Hay ${reservations.size} reservas de $guestName: ${lines.joinToString(" / ")}")
                }
            }
        } catch (e: Exception) {
            ToolResult.Failure("Error buscando reserva: ${SafeErrors.userMessage(e)}")
        }
    }

    // ── Mutation builders (return NeedsConfirmation) ──────────────────────────

    private fun buildCreateReservation(args: Map<String, Any?>): ToolResult {
        val name = args["guest_name"] as? String ?: return ToolResult.Failure("Falta el nombre del cliente")
        val size = (args["party_size"] as? Number)?.toInt() ?: return ToolResult.Failure("Falta el número de personas")
        val date = when (val d = args["date"] as? String) {
            null, "today", "hoy" -> todayStr
            "tomorrow", "mañana" -> tomorrowStr
            else -> d
        }
        val time = args["time"] as? String ?: return ToolResult.Failure("Falta la hora")
        val tableId = args["table_id"] as? String
        val notes = args["notes"] as? String
        val displayDate = if (date == todayStr) "hoy" else date

        val payload = ReservationPayload(
            guest_name = name,
            party_size = size,
            date = date,
            time = time,
            table_id = tableId,
            notes = notes,
        )
        val action = PendingAction.CreateReservation(
            payload = payload,
            description = "$name, $size personas $displayDate a las $time",
        )
        return ToolResult.NeedsConfirmation(
            action = action,
            confirmationQuestion = "¿Confirmo reserva de $name para $size personas $displayDate a las $time?",
        )
    }

    private suspend fun buildModifyReservation(args: Map<String, Any?>, context: ConversationContext): ToolResult {
        val reservationId = args["reservation_id"] as? String
            ?: context.activeReservationId
            ?: return ToolResult.Failure("No sé qué reserva modificar")
        val newDate = args["new_date"] as? String
        val newTime = args["new_time"] as? String
        val newPartySize = (args["new_party_size"] as? Number)?.toInt()

        if (newDate == null && newTime == null && newPartySize == null) {
            return ToolResult.Failure("No se especificaron cambios")
        }

        // Look up reservation for confirmation message
        val guestName = context.activeReservationGuestName ?: "la reserva"
        val changes = listOfNotNull(
            newDate?.let { "fecha a $it" },
            newTime?.let { "hora a $it" },
            newPartySize?.let { "personas a $it" },
        ).joinToString(", ")

        val action = PendingAction.ModifyReservation(
            reservationId = reservationId,
            newDate = newDate,
            newTime = newTime,
            newPartySize = newPartySize,
            description = "Modificar $guestName: $changes",
        )
        return ToolResult.NeedsConfirmation(
            action = action,
            confirmationQuestion = "¿Modifico $guestName — $changes?",
        )
    }

    private suspend fun buildCancelReservation(args: Map<String, Any?>, context: ConversationContext): ToolResult {
        val reservationId = args["reservation_id"] as? String
            ?: context.activeReservationId
            ?: return ToolResult.Failure("No sé qué reserva cancelar")
        val guestName = context.activeReservationGuestName ?: "la reserva"
        val time = try {
            reservationRepo.getReservationsByDate(todayStr)
                .firstOrNull { it.id == reservationId }?.time ?: ""
        } catch (_: Exception) { "" }

        val action = PendingAction.CancelReservation(
            reservationId = reservationId,
            guestName = guestName,
            time = time,
            description = "Cancelar reserva de $guestName${if (time.isNotEmpty()) " a las $time" else ""}",
        )
        return ToolResult.NeedsConfirmation(
            action = action,
            confirmationQuestion = "¿Cancelo la reserva de $guestName${if (time.isNotEmpty()) " a las $time" else ""}?",
        )
    }

    private fun buildSeatReservation(args: Map<String, Any?>, context: ConversationContext): ToolResult {
        val reservationId = args["reservation_id"] as? String
            ?: context.activeReservationId
            ?: return ToolResult.Failure("No sé qué reserva sentar")
        val tableId = args["table_id"] as? String
            ?: context.activeTableId
            ?: return ToolResult.Failure("No sé en qué mesa sentar")
        val guestName = context.activeReservationGuestName ?: "los clientes"
        val tableName = context.activeTableName ?: "la mesa seleccionada"

        val action = PendingAction.SeatReservation(
            reservationId = reservationId,
            tableId = tableId,
            guestName = guestName,
            description = "Sentar $guestName en $tableName",
        )
        return ToolResult.NeedsConfirmation(
            action = action,
            confirmationQuestion = "¿Siento a $guestName en $tableName?",
        )
    }
}
