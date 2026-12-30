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
 * Create/edit/deactivate/reactivate waiters is off in Android: `authenticated`
 * only has SELECT on `waiters` (42501 on write). It comes back with the
 * tenant/role-checked RPCs of #36; no broad GRANT.
 */
internal const val WAITER_MANAGEMENT_ENABLED = false
internal const val WAITER_MANAGEMENT_PENDING_MESSAGE =
    "Alta, edición y baja de camareros: disponible cuando se active la gestión de camareros (#36)."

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
