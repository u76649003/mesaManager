package com.mesamanager.native_app.ui.agenda

import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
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
    LaunchedEffect(viewModel) { viewModel.retry() }
    val weekReservations by viewModel.filteredWeekReservations.collectAsState()
    val reservations = weekReservations.filter { it.date == selectedDate }.sortedBy { it.time }
    val selectedReservation by viewModel.selectedReservation.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val rooms by viewModel.rooms.collectAsState()
    val shifts by viewModel.shifts.collectAsState()
    val selectedRoomId by viewModel.selectedRoomId.collectAsState()
    val selectedShiftId by viewModel.selectedShiftId.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showNewReservation by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }

    // Group reservations by hour (HH from time string)
    val grouped: Map<String, List<Reservation>> = remember(reservations) {
        reservations
            .sortedBy { it.time }
            .groupBy { it.time.take(2) + ":00" }
    }

    // Build the week strip: Monday..Sunday of the week containing selectedDate
    val weekDays: List<LocalDate> = remember(selectedDate) {
        try {
            val base = LocalDate.parse(selectedDate)
            val dayOfWeekValue = base.dayOfWeek.value // Mon=1 … Sun=7
            val monday = base.minusDays((dayOfWeekValue - 1).toLong())
            (0..6).map { monday.plusDays(it.toLong()) }
        } catch (_: Exception) {
            emptyList()
        }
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
            // Salón / turno filters
            AgendaFilterBar(
                rooms = rooms,
                shifts = shifts,
                selectedRoomId = selectedRoomId,
                selectedShiftId = selectedShiftId,
                onRoomSelected = { viewModel.selectRoomFilter(it) },
                onShiftSelected = { viewModel.selectShiftFilter(it) },
            )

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
                    onClick = {
                        selectedTab = 1
                        if (errorMessage != null) viewModel.retry()
                    },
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
                errorMessage != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AgendaErrorCard(
                            message = errorMessage.orEmpty(),
                            onRetry = { viewModel.retry() },
                        )
                    }
                }
                selectedTab == 1 -> {
                    WeekView(
                        weekDays = weekDays,
                        selectedDate = selectedDate,
                        weekReservations = weekReservations,
                        onDaySelected = { viewModel.setDate(it.toString()) },
                        onReservationClick = { viewModel.selectReservation(it) },
                    )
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
                                    onClick = { viewModel.selectReservation(reservation) },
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
                viewModel.retry()
            },
        )
    }

    selectedReservation?.let { reservation ->
        ReservationDetailSheet(
            reservation = reservation,
            onDismiss = { viewModel.dismissDetail() },
            onUpdateStatus = { id, status ->
                viewModel.updateStatus(id, status)
                viewModel.dismissDetail()
            },
            onParty = { people ->
                viewModel.updateParty(reservation, people)
                viewModel.dismissDetail()
            },
            onCancel = { id ->
                viewModel.cancelReservation(id)
                viewModel.dismissDetail()
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Filters (salón / turno) + error state
// ---------------------------------------------------------------------------

@Composable
private fun AgendaFilterBar(
    rooms: List<Room>,
    shifts: List<Shift>,
    selectedRoomId: String?,
    selectedShiftId: String?,
    onRoomSelected: (String?) -> Unit,
    onShiftSelected: (String?) -> Unit,
) {
    if (rooms.isEmpty() && shifts.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .padding(top = 4.dp, bottom = 2.dp),
    ) {
        if (rooms.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item {
                    Text(
                        "Salón",
                        fontSize = 11.sp,
                        color = Stone500,
                        fontWeight = FontWeight.Medium,
                    )
                }
                item {
                    AgendaFilterChip(
                        label = "Todos",
                        selected = selectedRoomId == null,
                        onClick = { onRoomSelected(null) },
                    )
                }
                items(rooms, key = { it.id }) { room ->
                    AgendaFilterChip(
                        label = room.name,
                        selected = room.id == selectedRoomId,
                        onClick = { onRoomSelected(room.id) },
                    )
                }
            }
        }
        if (shifts.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item {
                    Text(
                        "Turno",
                        fontSize = 11.sp,
                        color = Stone500,
                        fontWeight = FontWeight.Medium,
                    )
                }
                item {
                    AgendaFilterChip(
                        label = "Todos",
                        selected = selectedShiftId == null,
                        onClick = { onShiftSelected(null) },
                    )
                }
                items(shifts, key = { it.id }) { shift ->
                    AgendaFilterChip(
                        label = shift.name,
                        selected = shift.id == selectedShiftId,
                        onClick = { onShiftSelected(shift.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AgendaFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                label,
                fontSize = 12.sp,
                color = if (selected) Color.White else Stone900,
            )
        },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Stone100,
            selectedContainerColor = Green800,
            labelColor = Stone900,
            selectedLabelColor = Color.White,
        ),
        border = null,
        modifier = Modifier.height(32.dp),
    )
}

@Composable
private fun AgendaErrorCard(
    message: String,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color(0xFFFEE2E2),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFEF4444)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "No se pudo completar la operación",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = Color(0xFFB91C1C),
            )
            if (message.isNotBlank()) {
                Text(
                    message,
                    fontSize = 13.sp,
                    color = Color(0xFFB91C1C),
                )
            }
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFB91C1C),
                    contentColor = Color.White,
                ),
            ) {
                Text("Reintentar")
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Week view
// ---------------------------------------------------------------------------

@Composable
fun WeekView(
    weekDays: List<LocalDate>,
    selectedDate: String,
    weekReservations: List<Reservation>,
    onDaySelected: (LocalDate) -> Unit,
    onReservationClick: (Reservation) -> Unit,
) {
    val selectedLocal = try { LocalDate.parse(selectedDate) } catch (_: Exception) { null }

    // Count per day for the strip badges
    val countByDate: Map<String, Int> = remember(weekReservations) {
        weekReservations.groupBy { it.date }.mapValues { it.value.size }
    }

    // Reservations for the currently selected day within the week
    val dayReservations = remember(weekReservations, selectedDate) {
        weekReservations.filter { it.date == selectedDate }.sortedBy { it.time }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Horizontal day strip
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(weekDays) { day ->
                val isSelected = day == selectedLocal
                val count = countByDate[day.toString()] ?: 0
                val dayLabel = day.format(DateTimeFormatter.ofPattern("EEE", Locale("es")))
                    .replaceFirstChar { it.uppercase() }
                    .take(3)

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .width(44.dp)
                        .clickable { onDaySelected(day) },
                ) {
                    Text(
                        dayLabel,
                        fontSize = 11.sp,
                        color = if (isSelected) Green800 else Stone500,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    )
                    Spacer(Modifier.height(2.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isSelected) Green800 else Stone100,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                day.dayOfMonth.toString(),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = if (isSelected) Color.White else Stone900,
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    if (count > 0) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = if (isSelected) Green800 else Stone200,
                            modifier = Modifier
                                .height(16.dp)
                                .widthIn(min = 20.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                                Text(
                                    count.toString(),
                                    fontSize = 10.sp,
                                    color = if (isSelected) Color.White else Stone500,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    } else {
                        Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }

        HorizontalDivider(color = Stone200)

        if (dayReservations.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Sin reservas para este día", color = Stone500, fontSize = 15.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                item {
                    Text(
                        "${dayReservations.size} reservas",
                        color = Stone500,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                items(dayReservations) { reservation ->
                    ReservationCard(
                        reservation = reservation,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                        onClick = { onReservationClick(reservation) },
                    )
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Detail bottom sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReservationDetailSheet(
    reservation: Reservation,
    onDismiss: () -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onParty: (Int) -> Unit,
    onCancel: (String) -> Unit,
) {
    val statusColor = statusColor(reservation.status)
    val statusLabel = statusLabel(reservation.status)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Guest name
            Text(
                reservation.guest_name,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                color = Stone900,
            )

            // Time · party size · date
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(reservation.time.take(5), fontSize = 15.sp, color = Stone500)
                Text("·", color = Stone200)
                Text("${reservation.party_size} personas", fontSize = 15.sp, color = Stone500)
                Text("·", color = Stone200)
                Text(formatDateLong(reservation.date), fontSize = 15.sp, color = Stone500)
            }

            // Status badge
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = statusColor.copy(alpha = 0.12f),
            ) {
                Text(
                    statusLabel,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    color = statusColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }

            // Phone
            reservation.guest_phone?.takeIf { it.isNotBlank() }?.let { phone ->
                Text(phone, fontSize = 14.sp, color = Stone500)
            }

            // Notes
            reservation.notes?.takeIf { it.isNotBlank() }?.let { notes ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Stone50,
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

            HorizontalDivider(color = Stone200, modifier = Modifier.padding(vertical = 4.dp))

            if (reservation.status in listOf("confirmed", "pending")) {
                var people by remember(reservation.id) { mutableStateOf(reservation.party_size.toString()) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = people,
                        onValueChange = { if (it.all(Char::isDigit)) people = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("Personas") }, singleLine = true,
                    )
                    val number = people.toIntOrNull() ?: 0
                    TextButton(
                        enabled = number > 0 && number != reservation.party_size &&
                            number <= (reservation.assigned_capacity ?: Int.MAX_VALUE),
                        onClick = { onParty(number) },
                    ) { Text("Guardar") }
                }
            }
            val awaitingCheckout = reservation.is_prepayment == true &&
                (reservation.payment_method ?: "online") == "online" &&
                reservation.payment_status == "pending" && reservation.status == "pending"
            if (awaitingCheckout) {
                val browser = LocalUriHandler.current
                OutlinedButton(
                    onClick = {
                        browser.openUri("https://mesa-manager.vercel.app/payment/${reservation.id}")
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Abrir anticipo en Stripe") }
            }

            // Action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (reservation.status) {
                    "confirmed" -> {
                        Button(
                            enabled = reservation.canSeat(),
                            onClick = { onUpdateStatus(reservation.id, "seated") },
                            colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            modifier = Modifier.weight(1f),
                        ) { Text(if (reservation.canSeat()) "Sentar" else "Sin mesa") }
                        OutlinedButton(
                            onClick = { onCancel(reservation.id) },
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF4444)),
                            modifier = Modifier.weight(1f),
                        ) { Text("Cancelar", color = Color(0xFFEF4444)) }
                    }
                    "seated" -> {
                        Button(
                            onClick = { onUpdateStatus(reservation.id, "completed") },
                            colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Completar") }
                    }
                    "pending" -> {
                        Button(
                            onClick = { onUpdateStatus(reservation.id, "confirmed") },
                            enabled = !awaitingCheckout,
                            colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            modifier = Modifier.weight(1f),
                        ) { Text("Confirmar") }
                        OutlinedButton(
                            onClick = { onCancel(reservation.id) },
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFEF4444)),
                            modifier = Modifier.weight(1f),
                        ) { Text("Cancelar", color = Color(0xFFEF4444)) }
                    }
                    else -> {
                        // No actions for completed / cancelled / no_show
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Cerrar", color = Stone500) }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Reservation card (now clickable)
// ---------------------------------------------------------------------------

@Composable
fun ReservationCard(
    reservation: Reservation,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
) {
    val statusColor = statusColor(reservation.status)
    val statusLabel = statusLabel(reservation.status)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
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

            VerticalDivider(
                modifier = Modifier
                    .height(48.dp)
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

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

private fun statusColor(status: String): androidx.compose.ui.graphics.Color = when (status) {
    "confirmed" -> androidx.compose.ui.graphics.Color(0xFF166534)
    "seated"    -> androidx.compose.ui.graphics.Color(0xFF1D4ED8)
    "completed" -> Stone500
    "pending"   -> androidx.compose.ui.graphics.Color(0xFFD97706)
    else        -> Stone500
}

private fun statusLabel(status: String): String = when (status) {
    "confirmed"  -> "Confirmada"
    "seated"     -> "En mesa"
    "completed"  -> "Completada"
    "pending"    -> "Pendiente"
    "cancelled"  -> "Cancelada"
    "no_show"    -> "No presentado"
    else         -> status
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
