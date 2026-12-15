package com.mesamanager.native_app.ui.service

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.ui.theme.*
import kotlinx.coroutines.delay

private val DelayRed = Color(0xFFEF4444)
private val DelayOrange = Color(0xFFF97316)

/** Minutos de retraso calculados en tiempo real (sin depender de currentTime del VM). */
private fun minutesLate(reservationTime: String): Int {
    val parts = reservationTime.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull() ?: return 0
    val m = parts.getOrNull(1)?.toIntOrNull() ?: return 0
    val cal = java.util.Calendar.getInstance()
    val nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
    return maxOf(0, nowMin - (h * 60 + m))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DelayAlertsScreen(
    onBack: () -> Unit,
    viewModel: ServiceViewModel = viewModel(),
) {
    val overdueList by viewModel.overdueReservations.collectAsState()

    // Ordenar por minutos de retraso DESC (más tarde primero)
    val sorted = remember(overdueList) {
        overdueList.sortedByDescending { minutesLate(it.time) }
    }

    // Cargar al entrar y refrescar cada 60 segundos
    LaunchedEffect(Unit) {
        viewModel.load()
        while (true) {
            delay(60_000)
            viewModel.load()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "Llegadas con retraso",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        if (sorted.isNotEmpty()) {
                            Text(
                                "${sorted.size} ${if (sorted.size == 1) "reserva" else "reservas"} pendiente${if (sorted.size == 1) "" else "s"}",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.8f),
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.Default.ArrowBack,
                            contentDescription = "Volver",
                            tint = Color.White,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Stone50),
        ) {
            if (sorted.isEmpty()) {
                // Empty state
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = Green800,
                        modifier = Modifier.size(64.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Sin llegadas con retraso",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 18.sp,
                        color = Stone900,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Todas las reservas están al día",
                        fontSize = 14.sp,
                        color = Stone500,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(sorted, key = { it.id }) { reservation ->
                        DelayAlertCard(
                            reservation = reservation,
                            viewModel = viewModel,
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun DelayAlertCard(
    reservation: Reservation,
    viewModel: ServiceViewModel,
) {
    val late = minutesLate(reservation.time)
    val accentColor = if (late > 15) DelayRed else DelayOrange

    var showPostponeDialog by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        shape = RoundedCornerShape(12.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            // Franja lateral de color
            Box(
                modifier = Modifier
                    .width(5.dp)
                    .fillMaxHeight()
                    .background(
                        color = accentColor,
                        shape = RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp),
                    ),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Fila: nombre + badge de retraso
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        reservation.guest_name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = Stone900,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Badge de minutos de retraso
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = accentColor.copy(alpha = 0.12f),
                    ) {
                        Text(
                            "${late}min de retraso",
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            color = accentColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

                // Hora reservada
                Text(
                    reservation.time.take(5),
                    fontSize = 13.sp,
                    color = Stone500,
                )

                // Comensales
                Text(
                    "${reservation.party_size} personas",
                    fontSize = 13.sp,
                    color = Stone500,
                )

                // Fila de botones
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Sentar
                    Button(
                        onClick = {
                            viewModel.markArrived(reservation.id)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Green800),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("Sentar", fontSize = 12.sp)
                    }

                    // Posponer
                    OutlinedButton(
                        onClick = { showPostponeDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("Posponer", fontSize = 12.sp)
                    }

                    // No show
                    OutlinedButton(
                        onClick = {
                            viewModel.markNoShow(reservation.id)
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = DelayRed),
                        border = androidx.compose.foundation.BorderStroke(1.dp, DelayRed),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("No show", fontSize = 12.sp)
                    }
                }
            }
        }
    }

    if (showPostponeDialog) {
        PostponeDialog(
            reservationId = reservation.id,
            onDismiss = { showPostponeDialog = false },
            onConfirm = { id, minutes ->
                viewModel.postpone(id, minutes)
                showPostponeDialog = false
            },
        )
    }
}

@Composable
private fun PostponeDialog(
    reservationId: String,
    onDismiss: () -> Unit,
    onConfirm: (String, Int) -> Unit,
) {
    val options = listOf(5, 10, 15, 20, 30)
    var selected by remember { mutableIntStateOf(10) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Posponer reserva") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Selecciona cuántos minutos posponer:", fontSize = 14.sp)
                Spacer(Modifier.height(4.dp))
                // Lista de opciones como RadioButton
                options.forEach { minutes ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        RadioButton(
                            selected = selected == minutes,
                            onClick = { selected = minutes },
                            colors = RadioButtonDefaults.colors(selectedColor = Green800),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "$minutes minutos",
                            fontSize = 14.sp,
                            color = Stone900,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(reservationId, selected) }) {
                Text("Confirmar", color = Green800)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
    )
}
