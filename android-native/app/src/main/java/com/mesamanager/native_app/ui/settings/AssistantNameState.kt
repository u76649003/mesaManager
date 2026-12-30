package com.mesamanager.native_app.ui.settings

/**
 * Settings read for one signed-in user are only reused for that same user
 * (issue 24): after an account change, nothing from the previous session is
 * shown, even while offline.
 */
internal fun sameSession(loadedFor: String?, currentUser: String?): Boolean =
    loadedFor != null && loadedFor == currentUser

/**
 * Text under "Nombre del asistente" so the card never disappears on errors
 * (issue 24). Null when the name was read and is current.
 */
internal fun assistantNameNotice(hasSettings: Boolean, loading: Boolean, error: String?): String? = when {
    hasSettings && error != null -> "No se pudo actualizar. Se muestra el último nombre leído en esta sesión."
    hasSettings -> null
    loading -> "Leyendo el nombre del asistente…"
    else -> "No se pudo leer el nombre del asistente de este restaurante. Pulsa Reintentar."
}
