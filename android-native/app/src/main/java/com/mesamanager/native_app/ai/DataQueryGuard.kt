package com.mesamanager.native_app.ai

/**
 * AND-006: small on-device models may skip the tool call and invent restaurant data
 * (TinyLlama answered "mesas libres para 4" with made-up availability in the emulator;
 * that is why the assistant uses Qwen2.5 0.5B, which does call tools). Safety net:
 * when the local model answers a restaurant-data request with plain text (no tool
 * call), that text cannot be trusted. Requests matched here are then answered by
 * the rule-based NLP, which reads the real data (or asks to confirm a booking).
 * Small talk / general questions still get the model's answer.
 */
object DataQueryGuard {
    private val keywords = listOf(
        "mesa", "reserva", "libre", "ocupad", "disponib", "comensal", "persona", "pax",
        "resumen", "servicio", "turno", "cancela", "anticipo", "bizum", "llegad",
    )

    fun isDataQuery(command: String): Boolean {
        val text = command.lowercase()
        return keywords.any { it in text }
    }
}
