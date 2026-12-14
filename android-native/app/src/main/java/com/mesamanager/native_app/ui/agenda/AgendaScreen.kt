package com.mesamanager.native_app.ui.agenda

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.ui.reservation.NewReservationSheet
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgendaScreen(
    onNavigateToService: () -> Unit,
    viewModel: AgendaViewModel = viewModel(),
) {
    val selectedDate by viewModel.selectedDate.collectAsState()
    val reservations by viewModel.reservations.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showNewReservation by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }

    // Group reservations by hour (HH from time string)
    val grouped: Map<String, List<Reservation>> = remember(reservations) {
        reservations
            .sortedBy { it.time }
            .groupBy { it.time.take(2) + ":00" }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Agenda", fontWeight = FontWeight.Bold, color = Color.White)
                        Text(
                            formatDateLong(selectedDate),
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.8f),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
                actions = {
                    IconButton(onClick = { showDatePicker = true }) {
                        Icon(
                            Icons.Default.CalendarToday,
                            contentDescription = "Cambiar fecha",
                            tint = Color.White,
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showNewReservation = true },
                containerColor = Green800,
                contentColor = Color.White,
            ) {
                Icon(Icons.Default.Add, "Nueva reserva")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Stone50),
        ) {
            // Día / Semana tab strip
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = Color.White,
                contentColor = Green800,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Día") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Semana") },
                )
            }

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Green800)
                    }
                }
                selectedTab == 1 -> {
                    // Week view placeholder
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Vista semanal próximamente", color = Stone500)
                    }
                }
                reservations.isEmpty() -> {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("Sin reservas para este día", color = Stone500, fontSize = 16.sp)
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = { showNewReservation = true }) {
                            Text("Crear reserva", color = Green800)
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(0.dp),
                    ) {
                        item {
                            Text(
                                "${reservations.size} reservas",
                                color = Stone500,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            )
                        }

                        grouped.forEach { (hourLabel, hourReservations) ->
                            item {
                                // Hour header
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        hourLabel,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = Green800,
                                    )
                                    HorizontalDivider(
                                        modifier = Modifier.weight(1f),
                                        color = Stone200,
                                    )
                                    Text(
                                        "${hourReservations.size}",
                                        fontSize = 12.sp,
                                        color = Stone500,
                                    )
                                }
                            }
                            items(hourReservations) { reservation ->
                                ReservationCard(
                                    reservation = reservation,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                                )
                            }
                        }

                        item { Spacer(Modifier.height(72.dp)) }
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = try {
                LocalDate.parse(selectedDate).toEpochDay() * 86400000L
            } catch (e: Exception) {
                System.currentTimeMillis()
            },
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val date = java.time.Instant.ofEpochMilli(millis)
                            .atZone(java.time.ZoneOffset.UTC)
                            .toLocalDate()
                            .toString()
                        viewModel.setDate(date)
                    }
                    showDatePicker = false
                }) { Text("Aceptar") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancelar") }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showNewReservation) {
        NewReservationSheet(
            initialDate = selectedDate,
            onDismiss = { showNewReservation = false },
            onReservationCreated = {
                showNewReservation = false
                viewModel.refreshAfterCreate()
            },
        )
    }
}

@Composable
fun ReservationCard(reservation: Reservation, modifier: Modifier = Modifier) {
    val statusColor = when (reservation.status) {
        "confirmed" -> Color(0xFF166534)
        "seated" -> Color(0xFF1D4ED8)
        "completed" -> Stone500
        "pending" -> Color(0xFFD97706)
        else -> Stone500
    }
    val statusLabel = when (reservation.status) {
        "confirmed" -> "Confirmada"
        "seated" -> "En mesa"
        "completed" -> "Completada"
        "pending" -> "Pendiente"
        "cancelled" -> "Cancelada"
        "no_show" -> "No presentado"
        else -> reservation.status
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Time column
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(56.dp),
            ) {
                Text(
                    text = reservation.time.take(5),
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    color = Stone900,
                )
                Text(
                    text = "${reservation.party_size}p",
                    fontSize = 12.sp,
                    color = Stone500,
                )
            }

            HorizontalDivider(
                modifier = Modifier
                    .height(48.dp)
                    .width(1.dp)
                    .padding(horizontal = 4.dp),
                color = Stone200,
            )

            // Info column
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = reservation.guest_name,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                reservation.guest_phone?.let {
                    Text(text = it, fontSize = 12.sp, color = Stone500)
                }
            }

            // Status badge
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = statusColor.copy(alpha = 0.1f),
            ) {
                Text(
                    text = statusLabel,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    color = statusColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

private fun formatDateLong(date: String): String {
    return try {
        val d = LocalDate.parse(date)
        val formatter = DateTimeFormatter.ofPattern("EEE d 'de' MMM", Locale("es"))
        d.format(formatter).replaceFirstChar { it.uppercase() }
    } catch (e: Exception) {
        date
    }
}
