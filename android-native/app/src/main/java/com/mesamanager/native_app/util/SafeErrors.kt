package com.mesamanager.native_app.util

import android.util.Log

/**
 * Secret-safe error handling.
 *
 * supabase-kt (HttpRequestException / RestException) and Ktor build exception messages that
 * embed the full request: URL, `Authorization: Bearer <jwt>` and `apikey: <anon key>`.
 * Those messages must never reach the screen, the TTS, the AI provider context or logcat.
 *
 * - [userMessage]: generic Spanish text for the UI. NEVER includes the raw exception message;
 *   it only inspects it to map known domain codes (table_conflict…) to friendly text.
 * - [redact]: masks secrets in any free text (used for logs).
 * - [log]: logs class name + redacted message, without the Throwable (its stack trace would
 *   print the unredacted message and causes).
 */
object SafeErrors {

    const val GENERIC_NETWORK = "Error de conexión. Comprueba la red e inténtalo de nuevo."
    const val GENERIC = "Ha habido un error. Inténtalo de nuevo."

    private val SECRET_PATTERNS = listOf(
        // Authorization: Bearer xxx / Authorization=[Bearer xxx]
        Regex("""(?i)(authorization\s*[:=]\s*\[?\s*)(bearer\s+)?[^\s,\]\}]+"""),
        Regex("""(?i)\bbearer\s+[A-Za-z0-9\-_.~+/=]+"""),
        // apikey: xxx / apikey=[xxx] / x-api-key / api_key / key= query params
        Regex("""(?i)((?:x-)?api[-_]?key\s*[:=]\s*\[?\s*)[^\s,\]\}&]+"""),
        Regex("""(?i)([?&](?:key|apikey|api_key|access_token|token)=)[^&\s]+"""),
        // Any JWT-looking token (Supabase anon key / session tokens)
        Regex("""eyJ[A-Za-z0-9\-_]+\.[A-Za-z0-9\-_]+\.[A-Za-z0-9\-_]*"""),
        // Supabase new-style keys
        Regex("""\bsb_(?:publishable|secret)_[A-Za-z0-9\-_]+"""),
    )

    /** Masks bearer tokens, api keys and JWTs. Safe for logs. */
    fun redact(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var out: String = text
        for (re in SECRET_PATTERNS) {
            out = re.replace(out) { m ->
                // keep the "label" group (if any) and mask the value
                val label = m.groups[1]?.value
                if (label != null && m.value.startsWith(label)) "$label***" else "***"
            }
        }
        // Request headers dump from supabase-kt: drop it entirely
        out = Regex("""(?is)\bHeaders:\s*\[.*?\](?=\s*(?:\n|Http Method|$))""").replace(out, "Headers: [***]")
        return out
    }

    /**
     * Generic, user-facing message. Never echoes the exception text.
     * Known server codes are mapped to friendly text.
     */
    fun userMessage(e: Throwable, fallback: String = GENERIC): String {
        val raw = (e.message ?: "") + " " + (e.cause?.message ?: "")
        return when {
            raw.contains("table_conflict") ->
                "La mesa ya está reservada en ese horario."
            raw.contains("not_authenticated") || raw.contains("JWT expired", ignoreCase = true) ->
                "Tu sesión ha caducado. Vuelve a iniciar sesión."
            raw.contains("not_authorized") ->
                "No tienes permiso para esta operación."
            raw.contains("Invalid login credentials", ignoreCase = true) ||
                raw.contains("invalid_credentials") || raw.contains("invalid_grant") ->
                "Email o contraseña incorrectos."
            isNetworkError(e) -> GENERIC_NETWORK
            else -> fallback
        }
    }

    fun isNetworkError(e: Throwable): Boolean {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 6) {
            val name = t::class.java.name
            if (t is java.io.IOException ||
                name.endsWith("HttpRequestException") ||
                name.endsWith("HttpRequestTimeoutException") ||
                name.contains("ConnectTimeout") ||
                name.contains("SocketTimeout") ||
                name.contains("UnresolvedAddress")
            ) return true
            t = t.cause
            depth++
        }
        return false
    }

    /** Logs a redacted one-liner. The Throwable is NOT passed to Log (stack trace = raw message). */
    fun log(tag: String, context: String, e: Throwable) {
        try {
            Log.w(tag, "$context: ${e::class.java.simpleName}: ${redact(e.message).take(300)}")
        } catch (_: Throwable) {
            // android.util.Log unavailable (JVM unit tests) — ignore
        }
    }
}
