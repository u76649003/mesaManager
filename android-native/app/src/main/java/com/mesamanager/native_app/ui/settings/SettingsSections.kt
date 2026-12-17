package com.mesamanager.native_app.ui.settings

/**
 * Configuration sections (AND-006). Content mirrors the web settings page
 * (src/app/dashboard/settings/page.tsx), grouped by the area of the app it affects.
 * Reservas and Plano are their own bottom-bar tabs (founder decision); the rest are
 * listed inside Ajustes, in this order.
 */
enum class SettingsSection(val key: String, val title: String, val subtitle: String, val inAjustes: Boolean = true) {
    SERVICIO("servicio", "Servicio", "Tiempo de cortesía de las mesas"),
    AGENDA("agenda", "Agenda", "Turnos y horarios"),
    RESERVAS("reservas", "Reservas", "Anticipos, Bizum, Stripe y correo", inAjustes = false),
    PLANO("plano", "Plano", "Salas y tipos de mesa", inAjustes = false),
    EQUIPO("equipo", "Equipo", "Tu cuenta y camareros"),
    ASISTENTE("asistente", "Asistente de voz", "Nombre y modelo en el dispositivo"),
    GENERAL("general", "Ajustes", "Restaurante, sesión y versión");

    companion object {
        /** Sections listed in the Ajustes tab. */
        val AJUSTES: List<SettingsSection> = entries.filter { it.inAjustes }

        fun fromKey(key: String?): SettingsSection? = AJUSTES.firstOrNull { it.key == key }
    }
}

/** Pure validation shared by the forms (unit-tested; the RPCs enforce the same limits). */
object SettingsValidation {
    private val timeRe = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
    private val colorRe = Regex("^#[0-9A-Fa-f]{6}$")

    val SHAPES = listOf("square" to "Cuadrada", "rectangle" to "Rectangular", "circle" to "Redonda", "oval" to "Ovalada")
    val DAYS = listOf(1 to "L", 2 to "M", 3 to "X", 4 to "J", 5 to "V", 6 to "S", 7 to "D")

    fun isValidTime(value: String) = timeRe.matches(value)
    fun isValidColor(value: String) = colorRe.matches(value)

    /** "13:00:00" (Postgres time) → "13:00". */
    fun shortTime(value: String) = value.take(5)

    fun gracePeriod(value: String): Int? = value.trim().toIntOrNull()?.takeIf { it in 0..240 }
    fun assistantName(value: String): String? = value.trim().takeIf { it.length in 1..24 }

    fun shiftError(name: String, start: String, end: String, days: Set<Int>): String? = when {
        name.isBlank() -> "Indica el nombre del turno"
        !isValidTime(start) || !isValidTime(end) -> "Usa el formato HH:MM"
        days.isEmpty() -> "Elige al menos un día"
        else -> null
    }

    fun roomError(name: String, width: String, height: String, color: String): String? = when {
        name.isBlank() -> "Indica el nombre de la sala"
        width.toIntOrNull()?.takeIf { it in 200..5000 } == null ||
            height.toIntOrNull()?.takeIf { it in 200..5000 } == null -> "El plano debe medir entre 200 y 5000 px"
        !isValidColor(color) -> "Color en formato #RRGGBB"
        else -> null
    }

    fun tableTypeError(name: String, capacity: String, width: String, height: String, color: String): String? = when {
        name.isBlank() -> "Indica el nombre de la plantilla"
        capacity.toIntOrNull()?.takeIf { it in 1..50 } == null -> "Capacidad entre 1 y 50"
        width.toIntOrNull()?.takeIf { it in 20..1000 } == null ||
            height.toIntOrNull()?.takeIf { it in 20..1000 } == null -> "Medidas entre 20 y 1000 px"
        !isValidColor(color) -> "Color en formato #RRGGBB"
        else -> null
    }

    fun daysLabel(days: List<Int>): String =
        if (days.toSet() == (1..7).toSet()) "Todos los días"
        else DAYS.filter { it.first in days }.joinToString(" ") { it.second }
}
