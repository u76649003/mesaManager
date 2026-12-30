package com.mesamanager.native_app.ui.equipo

import com.mesamanager.native_app.data.model.Waiter

/**
 * `waiters.is_active` rules (issue #27, P3).
 *
 * "Eliminar" in Equipo is a soft delete (`is_active = false`), so an inactive
 * waiter still exists and can still be the `waiter_id` of past or future
 * reservations. Equipo can list them; table assignment never offers them as a
 * new choice, but keeps showing one that is already assigned.
 */
/**
 * Waiter management (issue #36): create, edit, deactivate/reactivate and delete
 * go through ui_upsert_waiter / ui_delete_waiter. Only the owner or a manager
 * can use them in Android; other roles see Equipo read-only.
 */
internal fun canManageWaiters(role: String?): Boolean = role == "owner" || role == "manager"

/** Read-only notice for Equipo, or null when the user can manage waiters. */
internal fun waiterReadOnlyNotice(role: String?, roleError: Boolean): String? = when {
    canManageWaiters(role) -> null
    roleError || role == null ->
        "No se pudo comprobar tu rol. Equipo queda en solo lectura hasta que reintentes."
    else -> "Solo el propietario o un encargado pueden dar de alta, editar o dar de baja camareros."
}

/**
 * User-facing text for a failed waiter write (H8): never the raw RPC code. The
 * form shows it inside the sheet, not in a snackbar behind it.
 */
internal fun waiterErrorMessage(error: Throwable): String {
    val text = error.message.orEmpty()
    return when {
        "settings_invalid" in text || "22023" in text ->
            "Revisa los datos: el nombre es obligatorio (hasta 120 caracteres), el teléfono hasta 50 y el email hasta 254."
        "settings_forbidden" in text || "42501" in text ->
            WAITER_FORBIDDEN_MESSAGE
        else -> "No se pudo completar la operación. Revisa la conexión y vuelve a intentarlo."
    }
}

enum class WaiterFilter(val label: String) {
    ACTIVE("Activos"),
    INACTIVE("Inactivos"),
    ALL("Todos"),
}

/** Waiters for the Equipo filter: active first, then by name (case-insensitive). */
internal fun List<Waiter>.filterBy(mode: WaiterFilter): List<Waiter> =
    filter { waiter ->
        when (mode) {
            WaiterFilter.ACTIVE -> waiter.is_active
            WaiterFilter.INACTIVE -> !waiter.is_active
            WaiterFilter.ALL -> true
        }
    }.sortedWith(compareByDescending<Waiter> { it.is_active }.thenBy { it.name.lowercase() })

internal fun List<Waiter>.countBy(mode: WaiterFilter): Int = count { waiter ->
    when (mode) {
        WaiterFilter.ACTIVE -> waiter.is_active
        WaiterFilter.INACTIVE -> !waiter.is_active
        WaiterFilter.ALL -> true
    }
}

/**
 * Choices for assigning a waiter to a table/reservation: only active waiters,
 * plus the currently assigned one even if it was deactivated (so the current
 * value is never silently dropped). Unknown ids are ignored.
 */
internal fun List<Waiter>.assignable(currentWaiterId: String?): List<Waiter> =
    filter { it.is_active || (currentWaiterId != null && it.id == currentWaiterId) }
        .sortedWith(compareByDescending<Waiter> { it.is_active }.thenBy { it.name.lowercase() })

/** Display name for an assignment; an inactive waiter is marked as such. */
internal fun Waiter.assignmentLabel(): String = if (is_active) name else "$name (inactivo)"

/** Label of the waiter assigned to a reservation, or null when none/unknown. */
internal fun List<Waiter>.labelFor(waiterId: String?): String? =
    waiterId?.let { id -> firstOrNull { it.id == id }?.assignmentLabel() }

internal const val WAITER_FORBIDDEN_MESSAGE = "No tienes permiso para gestionar el personal."
