package com.mesamanager.native_app.ai

import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.repository.ReservationPayload

// ── Pending action waiting for user confirmation ──────────────────────────────

sealed class PendingAction {
    abstract val description: String

    data class CreateReservation(
        val payload: ReservationPayload,
        override val description: String,
    ) : PendingAction()

    data class CancelReservation(
        val reservationId: String,
        val guestName: String,
        val time: String,
        override val description: String,
    ) : PendingAction()

    data class ModifyReservation(
        val seen: String,
        val reservationId: String,
        val newDate: String? = null,
        val newTime: String? = null,
        val newPartySize: Int? = null,
        override val description: String,
    ) : PendingAction()

    data class SeatReservation(
        val reservationId: String,
        val tableId: String,
        val guestName: String,
        override val description: String,
    ) : PendingAction()
}

// ── Conversation session context ──────────────────────────────────────────────

/**
 * Tracks structured state across conversation turns within a session.
 * Allows the AI to resolve references like "esa", "la de Antonio", "resérvamela".
 */
data class ConversationContext(
    // Currently referenced entities
    val activeTableId: String? = null,
    val activeTableName: String? = null,
    val activeReservationId: String? = null,
    val activeReservationGuestName: String? = null,
    val activeRoomId: String? = null,

    // Last search results (for "la segunda", "la primera")
    val lastTableResults: List<Table> = emptyList(),
    val lastReservationResults: List<Reservation> = emptyList(),

    // Last mentioned parameters (for follow-up commands)
    val partySize: Int? = null,
    val date: String? = null,
    val time: String? = null,
    val guestName: String? = null,

    // Pending action awaiting user confirmation
    val pendingAction: PendingAction? = null,

    // Session tracking
    val sessionActive: Boolean = false,
    val lastActivityMs: Long = 0L,
) {
    companion object {
        val EMPTY = ConversationContext()
    }

    fun withTableResult(tables: List<Table>): ConversationContext = copy(
        lastTableResults = tables,
        activeTableId = tables.firstOrNull()?.id,
        activeTableName = tables.firstOrNull()?.label,
    )

    fun withReservationResults(reservations: List<Reservation>): ConversationContext = copy(
        lastReservationResults = reservations,
        activeReservationId = reservations.firstOrNull()?.id,
        activeReservationGuestName = reservations.firstOrNull()?.guest_name,
    )

    fun withPendingAction(action: PendingAction): ConversationContext = copy(pendingAction = action)

    fun clearPending(): ConversationContext = copy(pendingAction = null)

    fun startSession(): ConversationContext = copy(
        sessionActive = true,
        lastActivityMs = System.currentTimeMillis(),
    )

    fun touch(): ConversationContext = copy(lastActivityMs = System.currentTimeMillis())

    fun isTimedOut(timeoutMs: Long = 120_000L): Boolean =
        sessionActive && (System.currentTimeMillis() - lastActivityMs) > timeoutMs
}
