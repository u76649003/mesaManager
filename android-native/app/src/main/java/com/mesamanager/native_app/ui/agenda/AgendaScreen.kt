package com.mesamanager.native_app.ui.agenda

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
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
import com.mesamanager.native_app.ui.reservation.EditReservationSheet
import com.mesamanager.native_app.ui.reservation.NewReservationSheet
import com.mesamanager.native_app.ui.reservation.ReservationDetailSheet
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
    val reservations by viewModel.filteredReservations.collectAsState()
    val weekReservations by viewModel.filteredWeekReservations.collectAsState()
    val selectedReservation by viewModel.selectedReservation.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val rooms by viewModel.rooms.collectAsState()
    val shifts by viewModel.shifts.collectAsState()
    val selectedRoomId by viewModel.selectedRoomId.collectAsState()
    val selectedShiftId by viewModel.selectedShiftId.collectAsState()
    val monthReservations by viewModel.monthReservations.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showNewReservation by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var reservationToEdit by remember { mutableStateOf<Reservation?>(null) }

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

            // Día / Semana / Mes tab strip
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
                        viewModel.loadWeek()
                    },
                    text = { Text("Semana") },
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = {
                        selectedTab = 2
                        viewModel.loadMonth()
                    },
                    text = { Text("Mes") },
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
                selectedTab == 2 -> {
                    MonthView(
                        selectedDate = selectedDate,
                        monthReservations = monthReservations,
                        onDaySelected = { date ->
                            viewModel.setDate(date)
                            selectedTab = 0
                        },
                        onMonthChanged = { firstOfMonth ->
                            viewModel.setDate(firstOfMonth)
                            viewModel.loadMonth()
                        },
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
                viewModel.refreshAfterCreate()
            },
        )
    }

    selectedReservation?.let { reservation ->
        ReservationDetailSheet(
            reservation = reservation,
            onDismiss = { viewModel.dismissDetail() },
            onStatusChanged = {
                viewModel.loadReservations()
                viewModel.loadWeek(forceRefresh = true)
            },
            onEditRequest = { res ->
                reservationToEdit = res
                viewModel.dismissDetail()
            },
            updateStatus = { id, status ->
                viewModel.updateStatus(id, status)
            },
            onRequestPrepayment = { amount ->
                viewModel.requestPrepayment(reservation.id, amount)
            },
            onRegisterManualPayment = { amount, method ->
                viewModel.registerPayment(reservation.id, amount, method)
            },
        )
    }

    reservationToEdit?.let { reservation ->
        EditReservationSheet(
            reservation = reservation,
            onDismiss = { reservationToEdit = null },
            onSaved = {
                reservationToEdit = null
                viewModel.loadReservations()
                viewModel.loadWeek(forceRefresh = true)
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
                "No se pudieron cargar las reservas",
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

// ---------------------------------------------------------------------------
// Month view
// ---------------------------------------------------------------------------

@Composable
fun MonthView(
    selectedDate: String,
    monthReservations: List<Reservation>,
    onDaySelected: (String) -> Unit,
    onMonthChanged: (firstOfMonth: String) -> Unit,
) {
    val today = LocalDate.now()
    var displayMonth by remember(selectedDate) {
        mutableStateOf(try {
            LocalDate.parse(selectedDate).withDayOfMonth(1)
        } catch (_: Exception) { today.withDayOfMonth(1) })
    }

    val countByDate: Map<String, Int> = remember(monthReservations) {
        monthReservations.groupBy { it.date }.mapValues { it.value.size }
    }

    // Build the grid: days of the displayed month padded to Mon-start
    val firstDayOfMonth = displayMonth
    // dayOfWeek: Mon=1 .. Sun=7
    val startPad = (firstDayOfMonth.dayOfWeek.value - 1) // 0 = starts on Monday
    val daysInMonth = firstDayOfMonth.lengthOfMonth()
    val totalCells = startPad + daysInMonth
    val totalRows = (totalCells + 6) / 7

    val monthLabel = displayMonth.format(
        DateTimeFormatter.ofPattern("MMMM yyyy", Locale("es"))
    ).replaceFirstChar { it.uppercase() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Stone50)
            .padding(horizontal = 12.dp),
    ) {
        // Month header with prev/next
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = {
                displayMonth = displayMonth.minusMonths(1)
                onMonthChanged(displayMonth.toString())
            }) {
                Text("‹", fontSize = 24.sp, color = Green800, fontWeight = FontWeight.Bold)
            }
            Text(monthLabel, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Stone900)
            IconButton(onClick = {
                displayMonth = displayMonth.plusMonths(1)
                onMonthChanged(displayMonth.toString())
            }) {
                Text("›", fontSize = 24.sp, color = Green800, fontWeight = FontWeight.Bold)
            }
        }

        // Day-of-week header (Mon…Dom)
        Row(modifier = Modifier.fillMaxWidth()) {
            listOf("Lu", "Ma", "Mi", "Ju", "Vi", "Sá", "Do").forEach { d ->
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(d, fontSize = 12.sp, color = Stone500, fontWeight = FontWeight.Medium)
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        // Calendar grid
        for (row in 0 until totalRows) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (col in 0 until 7) {
                    val cellIndex = row * 7 + col
                    val dayNumber = cellIndex - startPad + 1
                    if (dayNumber < 1 || dayNumber > daysInMonth) {
                        Box(modifier = Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        val cellDate = firstDayOfMonth.withDayOfMonth(dayNumber)
                        val cellDateStr = cellDate.toString()
                        val count = countByDate[cellDateStr] ?: 0
                        val isToday = cellDate == today
                        val isSelected = cellDateStr == selectedDate

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .padding(2.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        isSelected -> Green800
                                        isToday -> Green800.copy(alpha = 0.12f)
                                        else -> Color.Transparent
                                    }
                                )
                                .clickable { onDaySelected(cellDateStr) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    dayNumber.toString(),
                                    fontSize = 14.sp,
                                    fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                    color = when {
                                        isSelected -> Color.White
                                        isToday -> Green800
                                        else -> Stone900
                                    },
                                )
                                if (count > 0) {
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = if (isSelected) Color.White.copy(alpha = 0.4f) else Green800,
                                        modifier = Modifier.size(16.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                count.toString(),
                                                fontSize = 9.sp,
                                                color = if (isSelected) Color.White else Color.White,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
