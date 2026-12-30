package com.mesamanager.native_app.ui.reservation

/**
 * Footer of Nueva reserva (issue 24): what is missing before Guardar can be
 * pressed. Shown next to the disabled button so the reason stays visible above
 * the keyboard, also with large font sizes.
 */
internal fun saveBlockedReason(guestName: String, time: String, saving: Boolean): String? = when {
    saving -> null
    guestName.isBlank() && time.isBlank() -> "Para guardar falta el nombre del cliente y la hora."
    guestName.isBlank() -> "Para guardar falta el nombre del cliente."
    time.isBlank() -> "Para guardar falta elegir la hora."
    else -> null
}

/** One compact line for the summary that sits above Guardar (issue 24). */
internal fun reservationSummary(
    dateLabel: String,
    time: String,
    people: Int,
    durationMinutes: Int,
    tableLabel: String,
    guestName: String,
): String = listOfNotNull(
    dateLabel,
    time.take(5).ifBlank { "sin hora" },
    "$people personas",
    "$durationMinutes min",
    tableLabel,
    guestName.trim().ifBlank { null },
).joinToString(" · ")
