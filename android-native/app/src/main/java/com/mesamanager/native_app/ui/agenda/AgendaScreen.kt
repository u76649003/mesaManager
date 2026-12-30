package com.mesamanager.native_app.ui.agenda

import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Shift
import com.mesamanager.native_app.ui.Handoff
import com.mesamanager.native_app.ui.ScreenFilters
import com.mesamanager.native_app.ui.equipo.labelFor
import com.mesamanager.native_app.ui.isDateClosed
import com.mesamanager.native_app.ui.reservation.EditReservationSheet
import com.mesamanager.native_app.ui.reservation.NewReservationSheet
import com.mesamanager.native_app.ui.reservation.isEditable
import com.mesamanager.native_app.ui.theme.*
import kotlinx.coroutines.launch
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
    val tables by viewModel.tables.collectAsState()
    val groupMembers by viewModel.groupMembers.collectAsState()
    val allWeekReservations by viewModel.allWeekReservations.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    // Saveable (issue 24): a font-size change or rotation reopens the form with its draft.
    var showNewReservation by rememberSaveable { mutableStateOf(false) }
    var showAvailability by remember { mutableStateOf(false) }
    val selectedTab by viewModel.selectedTab.collectAsState()
    val waiters by viewModel.waiters.collectAsState()
    val waiterLabel: (String?) -> String? = { id -> waiters.labelFor(id) }

    // Closed day according to shifts.days_of_week (issue #27, P2).
    val isClosed = shifts.isDateClosed(selectedDate)
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    // Availability per room and hour for the selected day (issue #27, P2).
    // QA F2: computed from the unfiltered week; the salón/turno filters only
    // affect the reservation list, never which tables are free.
    val availabilityByRoom: Map<String, List<AvailabilitySlot>> = remember(
        selectedDate, rooms, tables, groupMembers, allWeekReservations, shifts,
    ) {
        availabilityByRoom(
            date = selectedDate,
            roomIds = rooms.map { it.id },
            tables = tables,
            groupMembers = groupMembers,
            allReservations = allWeekReservations,
            shifts = shifts,
        )
    }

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
                    // Opens the plan with this date and the salón/turno filters (issue #27, P1).
                    TextButton(
                        onClick = {
                            Handoff.toService = ScreenFilters(
                                date = selectedDate,
                                roomId = selectedRoomId,
                                shiftId = selectedShiftId,
                            )
                            onNavigateToService()
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                    ) {
                        Icon(
                            Icons.Default.Map,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Ver plano", fontSize = 13.sp)
                    }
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
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    // A closed day cannot take reservations (issue #27, P2).
                    if (isClosed) {
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar(
                                "Este día el restaurante está cerrado (día libre)."
                            )
                        }
                    } else {
                        showNewReservation = true
                    }
                },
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
                    onClick = { viewModel.selectTab(0) },
                    text = { Text("Día") },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = {
                        viewModel.selectTab(1)
                        if (errorMessage != null) viewModel.retry()
                    },
                    text = { Text("Semana") },
                )
                // Month view with the same date and salón/turno filters (issue #27, P3).
                Tab(
                    selected = selectedTab == 2,
                    onClick = {
                        viewModel.selectTab(2)
                        if (errorMessage != null) viewModel.retry()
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
                            .verticalScroll(rememberScrollState())
                            // QA O2 (#64): room below the card so the FABs never cover its text.
                            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AgendaErrorCard(
                            message = errorMessage.orEmpty(),
                            onRetry = { viewModel.retry() },
                            // Issue 24: the alta stays reachable while the agenda fails;
                            // the draft lives in ReservationViewModel and survives closing.
                            newReservationBlockedReason = if (isClosed)
                                "Este día el restaurante está cerrado (día libre)." else null,
                            onNewReservation = { showNewReservation = true },
                        )
                    }
                }
                selectedTab == 2 -> {
                    MonthView(
                        selectedDate = selectedDate,
                        summaries = monthSummaries(selectedDate, weekReservations, shifts),
                        onPrevMonth = { viewModel.moveMonth(-1) },
                        onNextMonth = { viewModel.moveMonth(1) },
                        onDaySelected = { summary ->
                            if (summary.closed) {
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(
                                        "Este día el restaurante está cerrado (día libre)."
                                    )
                                }
                            } else {
                                viewModel.openDay(summary.date.toString())
                            }
                        },
                    )
                }
                selectedTab == 1 -> {
                    WeekView(
                        weekDays = weekDays,
                        selectedDate = selectedDate,
                        weekReservations = weekReservations,
                        isDateClosed = { day -> shifts.isDateClosed(day) },
                        onDaySelected = { day ->
                            // A closed day cannot be opened (issue #27, P2).
                            if (shifts.isDateClosed(day)) {
                                coroutineScope.launch {
                                    snackbarHostState.showSnackbar(
                                        "Este día el restaurante está cerrado (día libre)."
                                    )
                                }
                            } else {
                                viewModel.setDate(day.toString())
                            }
                        },
                        onReservationClick = { viewModel.selectReservation(it) },
                        waiterLabel = waiterLabel,
                    )
                }
                isClosed -> {
                    // A closed day explains why it is empty (issue #27, P2).
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        ClosedDayCard()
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
                    Column(modifier = Modifier.fillMaxSize()) {
                        // Free tables per room and hour (issue #27, P2).
                        AgendaAvailabilitySection(
                            expanded = showAvailability,
                            onToggle = { showAvailability = !showAvailability },
                            availabilityByRoom = availabilityByRoom,
                            roomNames = rooms.associate { it.id to it.name },
                        )
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxSize(),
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
                                    waiterLabel = waiterLabel(reservation.waiter_id),
                                )
                            }
                        }

                        item { Spacer(Modifier.height(72.dp)) }
                        }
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
            // Closed days (shifts.days_of_week) cannot be picked (issue #27, P2).
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    val date = java.time.Instant.ofEpochMilli(utcTimeMillis)
                        .atZone(java.time.ZoneOffset.UTC)
                        .toLocalDate()
                    return !shifts.isDateClosed(date)
                }

                override fun isSelectableYear(year: Int): Boolean = true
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

    var editingReservation by remember { mutableStateOf<Reservation?>(null) }
    editingReservation?.let { reservation ->
        EditReservationSheet(
            reservation = reservation,
            groupMembers = groupMembers,
            onDismiss = { editingReservation = null },
            onSaved = {
                editingReservation = null
                viewModel.retry()
            },
        )
    }

    selectedReservation?.let { reservation ->
        ReservationDetailSheet(
            reservation = reservation,
            waiterLabel = waiterLabel(reservation.waiter_id),
            onDismiss = { viewModel.dismissDetail() },
            onEdit = {
                editingReservation = reservation
                viewModel.dismissDetail()
            },
            onUpdateStatus = { id, status ->
                viewModel.updateStatus(id, status)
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
    newReservationBlockedReason: String? = null,
    onNewReservation: () -> Unit = {},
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
            OutlinedButton(
                onClick = onNewReservation,
                enabled = newReservationBlockedReason == null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Nueva reserva")
            }
            Text(
                newReservationBlockedReason
                    ?: "Puedes crear la reserva aunque la agenda no se haya cargado. Lo que escribas se conserva si cierras el formulario.",
                fontSize = 12.sp,
                color = Color(0xFF7F1D1D),
                textAlign = TextAlign.Center,
            )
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
    isDateClosed: (LocalDate) -> Boolean = { false },
    onDaySelected: (LocalDate) -> Unit,
    onReservationClick: (Reservation) -> Unit,
    waiterLabel: (String?) -> String? = { null },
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
    val selectedIsClosed = selectedLocal?.let { isDateClosed(it) } == true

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
                val closed = isDateClosed(day)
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
                        color = when {
                            closed -> Color(0xFFEF4444)
                            isSelected -> Green800
                            else -> Stone500
                        },
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    )
                    Spacer(Modifier.height(2.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = when {
                            closed -> Color(0xFFFEE2E2)
                            isSelected -> Green800
                            else -> Stone100
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                day.dayOfMonth.toString(),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                color = when {
                                    closed && !isSelected -> Color(0xFFB91C1C)
                                    isSelected -> Color.White
                                    else -> Stone900
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    if (closed) {
                        // Closed day marker (issue #27, P2).
                        Text(
                            "Cerrado",
                            fontSize = 9.sp,
                            color = Color(0xFFB91C1C),
                            fontWeight = FontWeight.Medium,
                        )
                    } else if (count > 0) {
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
                if (selectedIsClosed) {
                    Text(
                        "🔴 Día cerrado: este día el restaurante no abre.",
                        color = Color(0xFFB91C1C),
                        fontSize = 15.sp,
                    )
                } else {
                    Text("Sin reservas para este día", color = Stone500, fontSize = 15.sp)
                }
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
                        waiterLabel = waiterLabel(reservation.waiter_id),
                    )
                }
                item { Spacer(Modifier.height(72.dp)) }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Closed day + availability (issue #27, P2)
// ---------------------------------------------------------------------------

/** Explains why a closed day has no reservations. */
@Composable
private fun ClosedDayCard() {
    Surface(
        color = Color(0xFFFEE2E2),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFEF4444)),
        modifier = Modifier.padding(24.dp),
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("🔴", fontSize = 28.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                "Día cerrado",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = Color(0xFFB91C1C),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Este día el restaurante no abre (según los turnos).",
                fontSize = 13.sp,
                color = Color(0xFFB91C1C),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

/**
 * Collapsible panel with the free tables per room and hour of the selected
 * day, mirroring the web Agenda availability section (issue #27, P2).
 */
@Composable
private fun AgendaAvailabilitySection(
    expanded: Boolean,
    onToggle: () -> Unit,
    availabilityByRoom: Map<String, List<AvailabilitySlot>>,
    roomNames: Map<String, String>,
) {
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggle() }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "📊 Disponibilidad por sala",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = Stone900,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (expanded) "Ocultar" else "Ver",
                    fontSize = 12.sp,
                    color = Green800,
                )
            }

            if (expanded) {
                availabilityByRoom.forEach { (roomId, slots) ->
                    Column(modifier = Modifier.padding(bottom = 8.dp)) {
                        Text(
                            roomNames[roomId] ?: "Sala",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Stone500,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        Spacer(Modifier.height(4.dp))
                        if (slots.isEmpty()) {
                            Text(
                                "🚫 Completo",
                                fontSize = 12.sp,
                                color = Color(0xFFB91C1C),
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        } else {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(slots) { slot ->
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = Color(0xFFDCFCE7),
                                        border = BorderStroke(1.dp, Color(0xFF86EFAC)),
                                    ) {
                                        Text(
                                            "${slot.time} · ${slot.freeTables} libres",
                                            fontSize = 11.sp,
                                            color = Color(0xFF166534),
                                            modifier = Modifier.padding(
                                                horizontal = 8.dp,
                                                vertical = 4.dp,
                                            ),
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

// ---------------------------------------------------------------------------
// Detail bottom sheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReservationDetailSheet(
    reservation: Reservation,
    onDismiss: () -> Unit,
    onUpdateStatus: (String, String) -> Unit,
    onCancel: (String) -> Unit,
    waiterLabel: String? = null,
    onEdit: (() -> Unit)? = null,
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

            // Assigned waiter; an inactive one is marked (issue #27, P3).
            waiterLabel?.let { label ->
                Text("Camarero: $label", fontSize = 14.sp, color = Stone500)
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

            // Editar: datos y mesas por ui_update_reservation, como la web.
            if (onEdit != null && reservation.isEditable()) {
                OutlinedButton(
                    onClick = onEdit,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text("Editar reserva") }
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
    waiterLabel: String? = null,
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
                waiterLabel?.let {
                    Text(text = "Camarero: $it", fontSize = 12.sp, color = Stone500)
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
