package com.mesamanager.native_app.ui.hablar

import com.mesamanager.native_app.data.model.Reservation
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import java.text.Normalizer

/**
 * Result of matching the configured wake word at the start of an utterance.
 * [otherName] = the utterance is only «ey/oye <otro nombre>» (e.g. «Oye Pepe» when the
 * assistant is «Mesa»): an activation attempt for someone else — must be ignored.
 */
data class WakeMatch(val activated: Boolean, val command: String, val otherName: Boolean = false)

/** Outcome of one user utterance while a reservation draft is open. */
sealed class DraftStep {
    /** User cancelled: the draft must be discarded (a later «sí» must not create anything). */
    data object Cancel : DraftStep()
    /** User confirmed a complete draft: save it. */
    data class Save(val draft: ReservationDraft) : DraftStep()
    /** Keep collecting / ask to confirm. */
    data class Continue(val draft: ReservationDraft) : DraftStep()
}

/** A spoken time. [explicitMinutes] = the user said the minutes ("21:30", "y media"). */
data class SpokenTime(val hour: Int, val minute: Int, val explicitMinutes: Boolean) {
    val hhmm: String get() = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"
    val totalMinutes: Int get() = hour * 60 + minute
    override fun toString(): String = hhmm
}

/**
 * Pure (Android-free) local NLP for the «Ey Mesa» voice assistant.
 *
 * All keyword matching is done on [fold]ed text: lowercase + accents stripped (NFD) while keeping
 * the same length as the input, so match ranges can be used to slice the original text
 * (names keep their accents: «Íñigo» stays «Íñigo»).
 */
object VoiceNlp {

    // ── Normalisation ─────────────────────────────────────────────────────────

    /** Lowercase + strip diacritics (NFD), 1:1 char mapping (same length as input). */
    fun fold(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) {
            val lower = c.lowercaseChar()
            if (lower.code < 128) { sb.append(lower); continue }
            val base = Normalizer.normalize(lower.toString(), Normalizer.Form.NFD)
                .firstOrNull { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            sb.append(base ?: lower)
        }
        return sb.toString()
    }

    /** Folded words (letters/digits only). */
    fun words(text: String): List<String> =
        fold(text).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    /** Accent-insensitive whole-phrase match with word boundaries. */
    fun hasPhrase(text: String, phrase: String): Boolean {
        val p = fold(phrase).trim().split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
        return Regex("(?<![a-z0-9])$p(?![a-z0-9])").containsMatchIn(fold(text))
    }

    // ── Wake word (C2 / C2b) ─────────────────────────────────────────────────

    private val WAKE_PREFIX = "(?:ey|oye|hey|ei|eh)"

    /**
     * Activation requires the configured name: «ey|oye|hey <name>» at the start, whole word,
     * accent-insensitive. A bare «<name>» activates only when it is the whole utterance.
     * «Oye Pepe» / «Ey Luna» with name «Mesa» do NOT activate; «mesa para cuatro personas»
     * is NOT an activation (passed through unchanged as a query).
     */
    fun matchWakeWord(text: String, assistantName: String): WakeMatch {
        val original = text.trim()
        val folded = fold(original)
        val nameWords = fold(assistantName).trim().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        if (nameWords.isEmpty()) return WakeMatch(false, original)
        val namePattern = nameWords.joinToString("[\\s,]+") { Regex.escape(it) }

        val prefixed = Regex("^[\\s¡!¿?,.]*$WAKE_PREFIX[\\s,!.]+$namePattern(?![a-z0-9])[\\s,.!?:;]*")
        prefixed.find(folded)?.let { m ->
            return WakeMatch(true, original.substring(m.range.last + 1).trim())
        }
        val bare = Regex("^[\\s¡!¿?,.]*$namePattern[\\s,.!?]*$")
        if (bare.matches(folded)) return WakeMatch(true, "")
        val other = Regex("^[\\s¡!¿?,.]*$WAKE_PREFIX[\\s,!.]+[a-z]+[\\s,.!?]*$")
        if (other.matches(folded)) return WakeMatch(false, original, otherName = true)
        return WakeMatch(false, original)
    }

    // ── Yes / No / cancel (C8) ───────────────────────────────────────────────

    private val YES_WORDS = setOf(
        "si", "confirma", "confirmalo", "confirmala", "confirmo", "correcto", "adelante",
        "ok", "okay", "vale", "venga", "perfecto", "afirmativo", "claro", "exacto",
    )
    private val NO_WORDS = setOf(
        "no", "cancela", "cancelala", "cancelalo", "cancelar", "cancelo", "anula", "anulala",
        "olvida", "olvidalo", "olvidala", "olvidate", "dejalo", "dejala", "equivocado", "error", "negativo",
    )
    private val DRAFT_CANCEL_WORDS = NO_WORDS - setOf("no", "error", "equivocado")

    fun isDenial(text: String): Boolean {
        val w = words(text)
        return w.any { it in NO_WORDS } || hasPhrase(text, "mejor no") || hasPhrase(text, "da igual")
    }

    fun isConfirmation(text: String): Boolean {
        if (isDenial(text)) return false
        val w = words(text)
        return w.any { it in YES_WORDS } || hasPhrase(text, "de acuerdo") || hasPhrase(text, "lo confirmo")
    }

    /**
     * Cancels an in-progress reservation draft: an explicit cancel word («olvídalo», «cancela»…),
     * or a plain «no» / «no, gracias» / «mejor no». A «no» inside a data answer
     * («a nombre de Noelia», «no sé, a las 21») does not cancel.
     */
    fun isDraftCancellation(text: String): Boolean {
        val w = words(text)
        if (w.any { it in DRAFT_CANCEL_WORDS }) return true
        if (hasPhrase(text, "mejor no") || hasPhrase(text, "da igual")) return true
        val rest = w.filterNot { it in setOf("no", "gracias", "pues", "que", "nada", "mejor") }
        return w.firstOrNull() == "no" && rest.isEmpty()
    }

    // ── Numbers ───────────────────────────────────────────────────────────────

    val NUMBER_WORDS = mapOf(
        "un" to 1, "uno" to 1, "una" to 1, "dos" to 2, "tres" to 3, "cuatro" to 4,
        "cinco" to 5, "seis" to 6, "siete" to 7, "ocho" to 8, "nueve" to 9,
        "diez" to 10, "once" to 11, "doce" to 12, "trece" to 13,
        "catorce" to 14, "quince" to 15, "dieciseis" to 16, "diecisiete" to 17,
        "dieciocho" to 18, "diecinueve" to 19, "veinte" to 20,
        "veintiuno" to 21, "veintiuna" to 21, "veintidos" to 22, "veintitres" to 23,
    )
    private val NUM = "(\\d{1,3}|${NUMBER_WORDS.keys.sortedByDescending { it.length }.joinToString("|")})"

    private fun numValue(token: String): Int? = token.toIntOrNull() ?: NUMBER_WORDS[token]

    /** Party size: «4 personas», «cuatro comensales», «para 4», «somos seis», «de 4 pax». */
    fun extractGuests(text: String): Int? {
        val f = fold(text)
        Regex("(?<![a-z0-9:])$NUM\\s*(?:personas?|comensales?|pax|cubiertos?|adultos?)(?![a-z])").find(f)
            ?.let { return numValue(it.groupValues[1]) }
        Regex("(?<![a-z0-9])(?:somos|seremos|seriamos)\\s+$NUM(?![a-z0-9:])").find(f)
            ?.let { return numValue(it.groupValues[1]) }
        // «para 4» / «para cuatro» — not «para las 21», «para el 20», «mesa 4»
        Regex("(?<![a-z0-9])para\\s+$NUM(?![a-z0-9:/])(?!\\s+de\\s+(?:la|enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|noviembre|diciembre))").find(f)
            ?.let { return numValue(it.groupValues[1]) }
        return null
    }

    /** A bare number answer («cuatro», «4», «somos 4»). */
    fun extractBareNumber(text: String): Int? {
        val w = words(text).filterNot { it in setOf("somos", "seremos", "pues", "unas", "unos", "son", "seran") }
        if (w.size != 1) return null
        return numValue(w[0])
    }

    // ── Time (C9) ─────────────────────────────────────────────────────────────

    private fun periodAdjust(h: Int, period: String?): Int = when (period) {
        "noche", "tarde" -> if (h in 1..11) h + 12 else h
        else -> h
    }

    /**
     * «a las 21:30», «a las 21 30», «a las nueve y media», «21h30», «a las 9 de la noche».
     * Minutes are always kept (21:30 never collapses to 21:00).
     */
    fun extractTime(text: String): SpokenTime? {
        val f = fold(text)
        val period = "(?:\\s+de\\s+la\\s+(noche|tarde|manana|madrugada))?"
        val suffix = "(?:\\s+y\\s+(media|cuarto)|\\s+menos\\s+cuarto)?"
        // «a las 21:30», «sobre las 21 30», «a la una y media de la tarde»
        Regex("(?<![a-z])(?:a|sobre|hacia|para)\\s+las?\\s+$NUM(?:\\s*(?::|h|\\.|\\s)\\s*(\\d{2})(?!\\s*(?:personas?|comensales?|pax)))?(?![0-9a-gi-z])$suffix$period").find(f)?.let { m ->
            val h0 = numValue(m.groupValues[1]) ?: return@let
            if (h0 > 24) return@let
            return buildTime(h0, m.groupValues[2], m.value, m.groupValues[3], m.groupValues[4])
        }
        // bare «21:30» / «21h30»
        Regex("(?<![0-9/])(\\d{1,2})\\s*(?::|h)\\s*(\\d{2})(?![0-9])").find(f)?.let { m ->
            val h = m.groupValues[1].toInt()
            if (h <= 24) return SpokenTime(h % 24, m.groupValues[2].toInt().coerceIn(0, 59), true)
        }
        // «9 de la noche»
        Regex("(?<![a-z0-9])$NUM$suffix\\s+de\\s+la\\s+(noche|tarde|madrugada)").find(f)?.let { m ->
            val h0 = numValue(m.groupValues[1]) ?: return@let
            return buildTime(h0, "", m.value, m.groupValues[2], m.groupValues[3])
        }
        return null
    }

    private fun buildTime(h0: Int, mm: String, whole: String, frac: String, period: String): SpokenTime {
        var h = periodAdjust(h0, period.ifEmpty { null })
        var min = mm.toIntOrNull()?.coerceIn(0, 59)
        when {
            frac == "media" -> min = 30
            frac == "cuarto" -> min = 15
            whole.contains("menos cuarto") -> { h = (h + 23) % 24; min = 45 }
        }
        return SpokenTime(h % 24, min ?: 0, min != null)
    }

    /** Matches a stored "HH:MM[:SS]" against a spoken time: exact minute if said, else same hour. */
    fun timeMatches(stored: String, asked: SpokenTime): Boolean {
        val parts = stored.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return false
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return if (asked.explicitMinutes) h == asked.hour && m == asked.minute
        else h == asked.hour
    }

    fun storedMinutes(stored: String): Int {
        val parts = stored.split(":")
        return (parts.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (parts.getOrNull(1)?.toIntOrNull() ?: 0)
    }

    // ── Date (C10) ────────────────────────────────────────────────────────────

    private val DAY_NAMES = mapOf(
        "lunes" to DayOfWeek.MONDAY, "martes" to DayOfWeek.TUESDAY, "miercoles" to DayOfWeek.WEDNESDAY,
        "jueves" to DayOfWeek.THURSDAY, "viernes" to DayOfWeek.FRIDAY, "sabado" to DayOfWeek.SATURDAY,
        "domingo" to DayOfWeek.SUNDAY,
    )
    private val MONTHS = mapOf(
        "enero" to 1, "febrero" to 2, "marzo" to 3, "abril" to 4, "mayo" to 5, "junio" to 6,
        "julio" to 7, "agosto" to 8, "septiembre" to 9, "setiembre" to 9, "octubre" to 10,
        "noviembre" to 11, "diciembre" to 12,
    )

    fun extractDate(text: String, today: LocalDate): LocalDate? {
        // «de la mañana» is a time of day, not «tomorrow»
        val f = fold(text).replace(Regex("de\\s+la\\s+manana"), " ")
        fun has(w: String) = Regex("(?<![a-z0-9])$w(?![a-z0-9])").containsMatchIn(f)
        if (Regex("pasado\\s+manana").containsMatchIn(f)) return today.plus(2, DateTimeUnit.DAY)
        if (has("hoy") || has("esta noche")) return today
        if (has("manana")) return today.plus(1, DateTimeUnit.DAY)
        Regex("(?<![0-9])(\\d{1,2})\\s+de\\s+(${MONTHS.keys.joinToString("|")})").find(f)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = MONTHS[m.groupValues[2]] ?: return@let
            val year = if (month < today.monthNumber || (month == today.monthNumber && day < today.dayOfMonth)) today.year + 1 else today.year
            return runCatching { LocalDate(year, month, day) }.getOrNull()
        }
        Regex("(?<![0-9])(\\d{1,2})/(\\d{1,2})(?![0-9])").find(f)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt()
            val year = if (month < today.monthNumber) today.year + 1 else today.year
            return runCatching { LocalDate(year, month, day) }.getOrNull()
        }
        for ((dayName, dow) in DAY_NAMES) {
            if (has(dayName)) {
                var diff = dow.ordinal - today.dayOfWeek.ordinal
                if (diff <= 0) diff += 7
                return today.plus(diff, DateTimeUnit.DAY)
            }
        }
        return null
    }

    // ── Names (C6 / C10) ──────────────────────────────────────────────────────

    private val NAME_STOP_WORDS: Set<String> = setOf(
        "hoy", "manana", "pasado", "proximo", "proxima", "esta", "este", "esa", "ese",
        "el", "la", "las", "los", "lo", "le", "un", "una", "unos", "unas",
        "a", "al", "de", "del", "en", "y", "e", "o", "con", "para", "por", "sobre", "hacia", "sin",
        "mesa", "mesas", "persona", "personas", "comensal", "comensales", "pax", "gente",
        "cena", "comida", "almuerzo", "noche", "tarde", "mediodia", "dia", "dias", "semana",
        "que", "reserva", "reservas", "nombre", "telefono", "hora", "horas", "las",
        "nueva", "otra", "mi", "su", "tu", "todos", "todas", "nadie", "alguien", "mismo",
        "si", "no", "vale", "gracias", "favor",
    ) + NUMBER_WORDS.keys + DAY_NAMES.keys + MONTHS.keys

    private val NAME_WORD = "[a-zñ][a-zñ'\\-]+"

    /**
     * Guest name from «para <Nombre>» / «a nombre de <Nombre>» (and «de <Nombre>» when [allowDe]).
     * Stops at dates, times, tables, numbers: «para Ana mañana a las 21 mesa 1 y 2» → «Ana».
     */
    fun extractName(text: String, allowDe: Boolean = false): String? {
        val lower = text.lowercase()
        val f = fold(text)
        val anchors = buildList {
            add(Regex("(?<![a-z])a\\s+nombre\\s+de\\s+"))
            add(Regex("(?<![a-z])para\\s+"))
            if (allowDe) add(Regex("(?<![a-z])(?:de|del)\\s+"))
        }
        for (anchor in anchors) {
            for (m in anchor.findAll(f)) {
                val name = nameAt(lower, f, m.range.last + 1)
                if (name != null) return name
            }
        }
        return null
    }

    private fun nameAt(lower: String, f: String, start: Int): String? {
        val wordRe = Regex("^\\s*($NAME_WORD)(?![a-z0-9])")
        val picked = mutableListOf<String>()
        var pos = start
        while (picked.size < 2 && pos < f.length) {
            val m = wordRe.find(f.substring(pos)) ?: break
            val g = m.groups[1]!!
            if (g.value in NAME_STOP_WORDS) break
            picked += lower.substring(pos + g.range.first, pos + g.range.last + 1)
            pos += m.range.last + 1
        }
        if (picked.isEmpty()) return null
        return picked.joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
    }

    // ── Tables (C6 / C7) ─────────────────────────────────────────────────────

    /** «mesa 1 y 2», «mesas 3, 4 y 5», «mesa 1 y mesa 2», «la 7» is ignored. */
    fun extractTableNumbers(text: String): List<Int> {
        val f = fold(text)
        val out = mutableListOf<Int>()
        val re = Regex("(?<![a-z])mesas?\\s+(?:la\\s+|numero\\s+)?(\\d+)((?:\\s*(?:,|y|e)\\s*(?:(?:la\\s+)?mesas?\\s+)?\\d+)*)")
        for (m in re.findAll(f)) {
            val after = f.substring(m.range.last + 1)
            val nums = Regex("\\d+").findAll(m.groupValues[1] + " " + m.groupValues[2])
                .mapNotNull { it.value.toIntOrNull() }.toMutableList()
            // «mesa 1 y 2 personas» → the 2 is the party size
            if (nums.size > 1 && Regex("^\\s*(?:personas?|comensales?|pax)").containsMatchIn(after)) nums.removeAt(nums.lastIndex)
            nums.forEach { if (it !in out) out += it }
        }
        return out
    }

    /** True if a floor label («1», «Mesa 1», «M-1») designates table [n]. */
    fun labelMatches(label: String, n: Int): Boolean {
        val nums = Regex("\\d+").findAll(label).map { it.value.toInt() }.toList()
        return nums.size == 1 && nums[0] == n
    }

    // ── Phone (C11) ──────────────────────────────────────────────────────────

    /** «600 555 666», «600-555-666», «+34 600555666» → «600555666» (≥ 6 digits). */
    fun extractPhoneDigits(text: String): String? {
        val m = Regex("\\+?\\d[\\d \\-.]{4,}\\d").findAll(text)
            .map { it.value.filter(Char::isDigit) }
            .firstOrNull { it.length >= 6 } ?: return null
        return stripCountryCode(m)
    }

    private fun stripCountryCode(d: String): String = when {
        d.length == 13 && d.startsWith("0034") -> d.substring(4)
        d.length == 11 && d.startsWith("34") -> d.substring(2)
        else -> d
    }

    /** Compares digits only, ignoring spaces/dashes/+34. */
    fun phoneMatches(stored: String?, query: String): Boolean {
        if (stored.isNullOrBlank()) return false
        val s = stripCountryCode(stored.filter(Char::isDigit))
        val q = stripCountryCode(query.filter(Char::isDigit))
        if (s.isEmpty() || q.length < 6) return false
        return s == q || s.endsWith(q) || (s.length >= 6 && q.endsWith(s))
    }

    // ── Reservation draft (C6 / C7 / C8) ─────────────────────────────────────

    fun extractReservationFields(text: String, today: LocalDate): ReservationDraft = ReservationDraft(
        name         = extractName(text),
        date         = extractDate(text, today)?.toString(),
        time         = extractTime(text)?.hhmm,
        guests       = extractGuests(text),
        tableNumbers = extractTableNumbers(text),
    )

    /** Next field the assistant must ask for, or CONFIRM when complete. */
    fun nextField(d: ReservationDraft): CollectionField = when {
        d.name == null -> CollectionField.NAME
        d.date == null -> CollectionField.DATE
        d.time == null -> CollectionField.TIME
        d.guests == null -> CollectionField.GUESTS
        else -> CollectionField.CONFIRM
    }

    /**
     * Merges one user answer into the draft. Understands contextual answers to the pending
     * question: a bare name («Ana»), a bare number of guests («cuatro»), a bare hour («a las 9»
     * or «21»).
     */
    fun mergeAnswer(draft: ReservationDraft, text: String, today: LocalDate): ReservationDraft {
        val ex = extractReservationFields(text, today)
        var name = ex.name
        var guests = ex.guests
        var time = ex.time
        when (nextField(draft)) {
            CollectionField.NAME -> if (name == null) {
                val w = words(text)
                if (w.isNotEmpty() && w.size <= 2 && w.none { it in NAME_STOP_WORDS || it.any(Char::isDigit) }) {
                    name = text.trim().trim(',', '.', '!', '?').split(Regex("\\s+"))
                        .joinToString(" ") { it.lowercase().replaceFirstChar { c -> c.uppercase() } }
                }
            }
            CollectionField.GUESTS -> if (guests == null) guests = extractBareNumber(text)
            CollectionField.TIME -> if (time == null) {
                extractBareNumber(text)?.takeIf { it in 0..23 }?.let { time = "${it.toString().padStart(2, '0')}:00" }
            }
            else -> {}
        }
        return draft.copy(
            name         = name ?: draft.name,
            date         = ex.date ?: draft.date,
            time         = time ?: draft.time,
            guests       = guests ?: draft.guests,
            tableNumbers = if (ex.tableNumbers.isNotEmpty()) ex.tableNumbers else draft.tableNumbers,
        )
    }

    /** Decides what one utterance does to an open draft (C8: «no, olvídalo» cancels). */
    fun draftStep(draft: ReservationDraft, text: String, today: LocalDate): DraftStep {
        val complete = nextField(draft) == CollectionField.CONFIRM
        if (isDraftCancellation(text) || (complete && isDenial(text))) return DraftStep.Cancel
        if (complete && isConfirmation(text)) return DraftStep.Save(draft)
        return DraftStep.Continue(mergeAnswer(draft, text, today))
    }

    // ── Phone results (C11) ──────────────────────────────────────────────────

    /** Lists EVERY reservation found for a (possibly shared) phone. */
    fun describePhoneResults(results: List<Reservation>, formatDate: (String) -> String): String {
        fun one(r: Reservation) =
            "${r.guest_name}, ${formatDate(r.date)} a las ${r.time.take(5)}, ${r.party_size} ${if (r.party_size == 1) "persona" else "personas"}"
        return when (results.size) {
            0 -> "No encontré reservas con ese teléfono en los próximos 7 días."
            1 -> one(results[0]) + "."
            else -> "${results.size} reservas con ese teléfono: " + results.joinToString("; ") { one(it) } + "."
        }
    }
}
