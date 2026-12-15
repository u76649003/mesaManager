package com.mesamanager.native_app.ui.reservation

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.repository.ReservationRepository
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.*

// ---------------------------------------------------------------------------
// Status helpers (kept private — AgendaScreen has its own copies)
// ---------------------------------------------------------------------------

private fun statusColor(status: String): Color = when (status) {
    "confirmed" -> Color(0xFF166534)   // verde
    "pending"   -> Color(0xFFD97706)   // amarillo
    "seated"    -> Color(0xFF1D4ED8)   // azul
    "completed" -> Stone500            // gris
    "cancelled" -> Color(0xFFEF4444)   // rojo
    "no_show"   -> Color(0xFFF97316)   // naranja
    else        -> Stone500
}

private fun statusLabel(status: String): String = when (status) {
    "confirmed" -> "Confirmada"
    "pending"   -> "Pendiente"
    "seated"    -> "En mesa"
    "completed" -> "Completada"
    "cancelled" -> "Cancelada"
    "no_show"   -> "No presentado"
    else        -> status
}

private fun formatDateLong(date: String): String = try {
    val d = LocalDate.parse(date)
    val formatter = DateTimeFormatter.ofPattern("EEE d 'de' MMM yyyy", Locale("es"))
    d.format(formatter).replaceFirstChar { it.uppercase() }
} catch (_: Exception) { date }

// ---------------------------------------------------------------------------
// Public composable
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReservationDetailSheet(
    reservation: Reservation,
    onDismiss: () -> Unit,
    onStatusChanged: () -> Unit,
    onEditRequest: (Reservation) -> Unit,
    updateStatus: suspend (String, String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reservationRepo = remember { ReservationRepository() }

    // local mutable copy so PrepaymentSection can react to changes within the sheet
    var currentReservation by remember { mutableStateOf(reservation) }

    // --- dialogs ---
    var showCancelDialog by remember { mutableStateOf(false) }
    var showNoShowDialog by remember { mutableStateOf(false) }

    // --- late check: confirmed with time > 15 min ago ---
    val isPastWindow: Boolean = remember(reservation.date, reservation.time, reservation.status) {
        if (reservation.status != "confirmed") return@remember false
        try {
            val resDateTime = java.time.LocalDateTime.of(
                LocalDate.parse(reservation.date),
                LocalTime.parse(reservation.time),
            )
            val now = java.time.LocalDateTime.now()
            java.time.Duration.between(resDateTime, now).toMinutes() > 15
        } catch (_: Exception) { false }
    }

    val isReadOnly = reservation.status in listOf("completed", "cancelled", "no_show")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Stone50,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // ----------------------------------------------------------------
            // Header: nombre + badge de estado + botón cerrar
            // ----------------------------------------------------------------
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        reservation.guest_name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 22.sp,
                        color = Stone900,
                    )
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = statusColor(reservation.status).copy(alpha = 0.12f),
                    ) {
                        Text(
                            statusLabel(reservation.status),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            color = statusColor(reservation.status),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar", tint = Stone500)
                }
            }

            HorizontalDivider(color = Stone200)

            // ----------------------------------------------------------------
            // Fecha / hora / comensales
            // ----------------------------------------------------------------
            DetailRow(
                label = "Fecha",
                value = formatDateLong(reservation.date),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                DetailRow(label = "Hora", value = reservation.time.take(5))
                DetailRow(label = "Comensales", value = "${reservation.party_size} personas")
            }

            // ----------------------------------------------------------------
            // Salón + mesa
            // ----------------------------------------------------------------
            DetailRow(
                label = "Mesa",
                value = if (reservation.table_id != null) reservation.table_id else "Sin mesa asignada",
            )

            HorizontalDivider(color = Stone200)

            // ----------------------------------------------------------------
            // Contacto
            // ----------------------------------------------------------------
            reservation.guest_phone?.takeIf { it.isNotBlank() }?.let { phone ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text("Teléfono", fontSize = 12.sp, color = Stone500)
                        Text(phone, fontSize = 15.sp, color = Stone900)
                    }
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
                            context.startActivity(intent)
                        },
                        border = androidx.compose.foundation.BorderStroke(1.dp, Green800),
                    ) {
                        Icon(
                            Icons.Default.Call,
                            contentDescription = "Llamar",
                            tint = Green800,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Llamar", color = Green800, fontSize = 13.sp)
                    }
                }
            }

            reservation.guest_email?.takeIf { it.isNotBlank() }?.let { email ->
                DetailRow(label = "Email", value = email)
            }

            // ----------------------------------------------------------------
            // Notas
            // ----------------------------------------------------------------
            reservation.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                Column {
                    Text("Notas", fontSize = 12.sp, color = Stone500)
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Stone100,
                    ) {
                        Text(
                            notes,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(10.dp),
                            fontSize = 14.sp,
                            color = Stone500,
                        )
                    }
                }
            }

            // ----------------------------------------------------------------
            // Anticipo
            // ----------------------------------------------------------------
            PrepaymentSection(
                reservation = currentReservation,
                onRequestPrepayment = { amount ->
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        reservationRepo.updateReservationFields(
                            currentReservation.id,
                            mapOf(
                                "is_prepayment"    to "true",
                                "prepayment_amount" to amount.toString(),
                                "payment_status"   to "prepayment_pending",
                            ),
                        )
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            currentReservation = currentReservation.copy(
                                is_prepayment     = true,
                                prepayment_amount = amount,
                                payment_status    = "prepayment_pending",
                            )
                        }
                    }
                },
                onRegisterManualPayment = { amount, method ->
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        reservationRepo.updateReservationFields(
                            currentReservation.id,
                            mapOf(
                                "prepayment_amount" to amount.toString(),
                                "payment_status"   to "prepayment_paid",
                            ),
                        )
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            currentReservation = currentReservation.copy(
                                prepayment_amount = amount,
                                payment_status    = "prepayment_paid",
                            )
                            onStatusChanged()
                        }
                    }
                },
            )

            HorizontalDivider(color = Stone200)

            // ----------------------------------------------------------------
            // Footer de acciones
            // ----------------------------------------------------------------
            if (!isReadOnly) {
                when (reservation.status) {
                    "confirmed", "pending" -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                        updateStatus(reservation.id, "seated")
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                            onStatusChanged()
                                            onDismiss()
                                        }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                                modifier = Modifier.weight(1f),
                            ) { Text("Sentar") }

                            OutlinedButton(
                                onClick = { onEditRequest(reservation) },
                                modifier = Modifier.weight(1f),
                            ) { Text("Editar", color = Stone900) }

                            OutlinedButton(
                                onClick = { showCancelDialog = true },
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF4444)),
                                modifier = Modifier.weight(1f),
                            ) { Text("Cancelar", color = Color(0xFFEF4444)) }
                        }

                        if (isPastWindow) {
                            OutlinedButton(
                                onClick = { showNoShowDialog = true },
                                modifier = Modifier.fillMaxWidth(),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp, Color(0xFFF97316)
                                ),
                            ) { Text("No presentado", color = Color(0xFFF97316)) }
                        }
                    }

                    "seated" -> {
                        Button(
                            onClick = {
                                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    updateStatus(reservation.id, "completed")
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                        onStatusChanged()
                                        onDismiss()
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Finalizar") }
                    }
                }
            } else {
                // Solo lectura
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Cerrar", color = Stone500) }
            }
        }
    }

    // ----------------------------------------------------------------
    // Diálogo de cancelación
    // ----------------------------------------------------------------
    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = { Text("Cancelar reserva") },
            text = {
                Text(
                    "¿Cancelar la reserva de ${reservation.guest_name} " +
                        "del ${formatDateLong(reservation.date)} a las ${reservation.time.take(5)}?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCancelDialog = false
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            updateStatus(reservation.id, "cancelled")
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                onStatusChanged()
                                onDismiss()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                ) { Text("Sí, cancelar") }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) { Text("Volver") }
            },
        )
    }

    // ----------------------------------------------------------------
    // Diálogo de no presentado
    // ----------------------------------------------------------------
    if (showNoShowDialog) {
        AlertDialog(
            onDismissRequest = { showNoShowDialog = false },
            title = { Text("No presentado") },
            text = {
                Text(
                    "¿Marcar como no presentado a ${reservation.guest_name} " +
                        "del ${formatDateLong(reservation.date)} a las ${reservation.time.take(5)}?"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNoShowDialog = false
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            updateStatus(reservation.id, "no_show")
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                onStatusChanged()
                                onDismiss()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFF97316)),
                ) { Text("Confirmar") }
            },
            dismissButton = {
                TextButton(onClick = { showNoShowDialog = false }) { Text("Volver") }
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Helper composable
// ---------------------------------------------------------------------------

@Composable
private fun DetailRow(label: String, value: String) {
    Column {
        Text(label, fontSize = 12.sp, color = Stone500)
        Text(value, fontSize = 15.sp, color = Stone900)
    }
}
