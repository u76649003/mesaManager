package com.mesamanager.native_app.ui

/**
 * Date + filters handed between Agenda and Service (issue #27, P1).
 *
 * Set by the source screen right before navigating and consumed by the target
 * ViewModel on its next load, so the plan opens with the same date, room and
 * shift the Agenda had selected. It is in-memory only: surviving process
 * recreation is each ViewModel's `SavedStateHandle` responsibility.
 */
internal data class ScreenFilters(
    val date: String,
    val roomId: String? = null,
    val shiftId: String? = null,
)

internal object Handoff {
    var toService: ScreenFilters? = null
    var toAgenda: ScreenFilters? = null

    fun takeToService(): ScreenFilters? = toService.also { toService = null }

    fun takeToAgenda(): ScreenFilters? = toAgenda.also { toAgenda = null }
}
