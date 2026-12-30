package com.mesamanager.native_app.ui.reservation

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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

/** How the Nueva reserva footer shares the height left above the keyboard (QA F1/O1, #64). */
internal data class FooterLayout(val textMax: Dp, val summaryLines: Int, val messageFirst: Boolean)

/** Height kept for the scrolling fields, so the field being typed stays visible. */
internal val MIN_FIELDS_HEIGHT = 80.dp

/** Guardar (52dp minimum) with its spacing. */
internal val SAVE_BLOCK_HEIGHT = 68.dp

internal fun footerLayout(available: Dp): FooterLayout {
    val compact = available < 420.dp
    val textMax = (available - SAVE_BLOCK_HEIGHT - MIN_FIELDS_HEIGHT).coerceAtLeast(40.dp)
    return FooterLayout(
        textMax = textMax,
        summaryLines = if (compact) 1 else 2,
        messageFirst = compact,
    )
}
