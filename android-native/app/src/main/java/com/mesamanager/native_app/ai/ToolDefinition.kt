package com.mesamanager.native_app.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// ── Tool parameter type ───────────────────────────────────────────────────────

sealed class ParamType {
    object StringType : ParamType()
    object IntType : ParamType()
    object BoolType : ParamType()
}

data class ToolParam(
    val name: String,
    val description: String,
    val type: ParamType = ParamType.StringType,
    val required: Boolean = true,
    val enum: List<String>? = null,
)

data class ToolDefinition(
    val name: String,
    val description: String,
    val params: List<ToolParam> = emptyList(),
    val requiresConfirmation: Boolean = false,
    val isMutation: Boolean = false,
) {
    /** Serialise to Ollama/OpenAI tool calling JSON */
    fun toJson(): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", name)
            put("description", description)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    params.forEach { p ->
                        putJsonObject(p.name) {
                            put("type", when (p.type) {
                                ParamType.StringType -> "string"
                                ParamType.IntType    -> "integer"
                                ParamType.BoolType   -> "boolean"
                            })
                            put("description", p.description)
                            if (p.enum != null) {
                                putJsonArray("enum") { p.enum.forEach { add(JsonPrimitive(it)) } }
                            }
                        }
                    }
                }
                if (params.any { it.required }) {
                    putJsonArray("required") {
                        params.filter { it.required }.forEach { add(JsonPrimitive(it.name)) }
                    }
                }
            }
        }
    }
}

// ── Tool registry ─────────────────────────────────────────────────────────────

object ToolRegistry {
    val CONSULTAR_ESTADO = ToolDefinition(
        name = "consultar_estado_restaurante",
        description = "Devuelve el estado actual del restaurante: mesas libres, ocupadas, reservadas, y número de reservas para hoy.",
        params = emptyList(),
    )

    val CONSULTAR_MESAS = ToolDefinition(
        name = "consultar_mesas",
        description = "Lista todas las mesas con su estado (disponible, ocupada, reservada) y capacidad.",
        params = emptyList(),
    )

    val CONSULTAR_MESAS_LIBRES = ToolDefinition(
        name = "consultar_mesas_libres",
        description = "Lista las mesas disponibles ahora mismo, opcionalmente filtradas por capacidad mínima.",
        params = listOf(
            ToolParam("party_size", "Número mínimo de personas que debe caber", ParamType.IntType, required = false),
            ToolParam("room_id", "ID de sala específica (opcional)", required = false),
        ),
    )

    val BUSCAR_MEJOR_MESA = ToolDefinition(
        name = "buscar_mejor_mesa",
        description = "Encuentra la mesa más adecuada para el número de personas indicado.",
        params = listOf(
            ToolParam("party_size", "Número de personas", ParamType.IntType),
        ),
    )

    val CONSULTAR_RESERVAS = ToolDefinition(
        name = "consultar_reservas",
        description = "Lista las reservas de un día concreto.",
        params = listOf(
            ToolParam("date", "Fecha en formato YYYY-MM-DD. Usa 'today' para hoy o 'tomorrow' para mañana."),
        ),
    )

    val BUSCAR_RESERVA = ToolDefinition(
        name = "buscar_reserva",
        description = "Busca reservas por nombre de cliente y/o fecha.",
        params = listOf(
            ToolParam("guest_name", "Nombre del cliente (parcial o completo)"),
            ToolParam("date", "Fecha en formato YYYY-MM-DD (opcional)", required = false),
        ),
    )

    val CREAR_RESERVA = ToolDefinition(
        name = "crear_reserva",
        description = "Crea una nueva reserva. Esta acción requiere confirmación del usuario.",
        params = listOf(
            ToolParam("guest_name", "Nombre del cliente"),
            ToolParam("party_size", "Número de personas", ParamType.IntType),
            ToolParam("date", "Fecha en formato YYYY-MM-DD"),
            ToolParam("time", "Hora en formato HH:MM"),
            ToolParam("table_id", "ID de la mesa (opcional, si ya se seleccionó una)", required = false),
            ToolParam("notes", "Notas adicionales (opcional)", required = false),
        ),
        requiresConfirmation = true,
        isMutation = true,
    )

    val MODIFICAR_RESERVA = ToolDefinition(
        name = "modificar_reserva",
        description = "Modifica la hora o fecha de una reserva existente. Requiere confirmación.",
        params = listOf(
            ToolParam("reservation_id", "ID de la reserva a modificar"),
            ToolParam("new_date", "Nueva fecha YYYY-MM-DD (opcional)", required = false),
            ToolParam("new_time", "Nueva hora HH:MM (opcional)", required = false),
            ToolParam("new_party_size", "Nuevo número de personas (opcional)", required = false),
        ),
        requiresConfirmation = true,
        isMutation = true,
    )

    val CANCELAR_RESERVA = ToolDefinition(
        name = "cancelar_reserva",
        description = "Cancela una reserva existente. Requiere confirmación.",
        params = listOf(
            ToolParam("reservation_id", "ID de la reserva a cancelar"),
        ),
        requiresConfirmation = true,
        isMutation = true,
    )

    val SENTAR_RESERVA = ToolDefinition(
        name = "sentar_reserva",
        description = "Sienta a los clientes de una reserva en una mesa (actualiza estado de mesa a ocupado). Requiere confirmación.",
        params = listOf(
            ToolParam("reservation_id", "ID de la reserva"),
            ToolParam("table_id", "ID de la mesa donde sentarlos"),
        ),
        requiresConfirmation = true,
        isMutation = true,
    )

    val ALL: List<ToolDefinition> = listOf(
        CONSULTAR_ESTADO,
        CONSULTAR_MESAS,
        CONSULTAR_MESAS_LIBRES,
        BUSCAR_MEJOR_MESA,
        CONSULTAR_RESERVAS,
        BUSCAR_RESERVA,
        CREAR_RESERVA,
        MODIFICAR_RESERVA,
        CANCELAR_RESERVA,
        SENTAR_RESERVA,
    )

    val QUERY_ONLY: List<ToolDefinition> = ALL.filter { !it.isMutation }

    val byName: Map<String, ToolDefinition> = ALL.associateBy { it.name }
}
