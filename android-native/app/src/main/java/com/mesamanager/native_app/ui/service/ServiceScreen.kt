package com.mesamanager.native_app.ui.service

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.data.model.DEFAULT_TABLE_CAPACITY
import com.mesamanager.native_app.ui.Handoff
import com.mesamanager.native_app.ui.ScreenFilters
import com.mesamanager.native_app.ui.activeAt
import com.mesamanager.native_app.ui.floor.buildChairs
import com.mesamanager.native_app.ui.floor.drawTableFull
import com.mesamanager.native_app.ui.floor.tableDim
import com.mesamanager.native_app.ui.floor.tableColors
import com.mesamanager.native_app.ui.equipo.labelFor
import com.mesamanager.native_app.ui.isDateClosed
import com.mesamanager.native_app.ui.reservation.NewReservationSheet
import com.mesamanager.native_app.ui.shiftSlots
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.*
import kotlin.math.*

/** Bottom space so no FAB covers the end of the scrollable content (QA AND-006). */
private val FAB_CLEARANCE = 88.dp

@Composable
private fun ServiceViewport(
    modifier: Modifier,
    arrivals: @Composable () -> Unit,
    content: @Composable ColumnScope.(Dp) -> Unit,
) {
    BoxWithConstraints(
        modifier.fillMaxSize().background(Stone50).padding(bottom = FAB_CLEARANCE),
    ) {
        val split = maxWidth >= 600.dp || (maxWidth >= 480.dp && maxWidth > maxHeight)
        val planHeight = (maxHeight - if (split) 156.dp else 304.dp)
            .coerceIn(120.dp, if (split) 540.dp else 340.dp)
        if (split) {
            val arrivalsWidth = (maxWidth * 0.44f).coerceIn(288.dp, 420.dp)
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    content(planHeight)
                }
                Column(Modifier.width(arrivalsWidth)
                    .verticalScroll(rememberScrollState())) {
                    arrivals()
                }
            }
        } else {
            val arrivalsFirst = maxHeight < 424.dp
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                // On short phones even a minimum-size plan pushes the first arrival off screen.
                if (arrivalsFirst) arrivals()
                content(planHeight)
                if (!arrivalsFirst) arrivals()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceScreen(
    onNavigateToAgenda: () -> Unit = {},
    viewModel: ServiceViewModel = viewModel(),
) {
    val rooms by viewModel.rooms.collectAsState()
    val tables by viewModel.tables.collectAsState()
    val shifts by viewModel.shifts.collectAsState()
    val selectedRoomId by viewModel.selectedRoomId.collectAsState()
    val selectedDate by viewModel.selectedDate.collectAsState()
    val selectedTableIds by viewModel.selectedTableIds.collectAsState()
    val showNewReservation by viewModel.showNewReservation.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val selectedShift by viewModel.selectedShift.collectAsState()
    val selectedSlot by viewModel.selectedSlot.collectAsState()
    val reservations by viewModel.reservations.collectAsState()
    val groupMembers by viewModel.groupMembers.collectAsState()
    val waiters by viewModel.waiters.collectAsState()
    LaunchedEffect(viewModel) { viewModel.load() }

    var showDatePicker by remember { mutableStateOf(false) }

    // Closed day according to shifts.days_of_week (issue #27, P2).
    val isClosed = shifts.isDateClosed(selectedDate)

    // "Tiempo real" when no slot is picked (web parity): freeze the wall clock
    // for this composition so table states don't flip while the screen is open.
    val nowSlot = remember {
        val now = java.time.LocalTime.now()
        now.hour.toString().padStart(2, '0') + ":" + now.minute.toString().padStart(2, '0')
    }
    // On another day the wall clock means nothing for that service: without an
    // explicit slot the plan shows the start of the selected shift instead.
    val isToday = selectedDate == LocalDate.now().toString()
    val activeSlot = selectedSlot
        ?: if (isToday) nowSlot else selectedShift?.let { shiftSlots(it).firstOrNull() } ?: nowSlot

    val upcomingReservations = selectedShift?.let {
        reservations.arrivals(it, selectedRoomId, tables)
    }.orEmpty()
    // Table states are computed for the selected slot (date + time + duration),
    // not for the whole shift (issue #27, P2: web parity).
    val slotReservations = reservations.activeAt(selectedDate, activeSlot)
    val roomTables = tables.filter { it.room_id == selectedRoomId }
        .forShift(slotReservations, groupMembers)
    val currentRoom = rooms.find { it.id == selectedRoomId }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            "MesaManager",
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            buildString {
                                append(formatDateShort(selectedDate))
                                selectedShift?.let { append(" · ${it.name}") }
                                append(" · $activeSlot")
                            },
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.8f),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
                actions = {
                    // Inverse link of Agenda's "Ver plano": same date and filters (issue #27, P1).
                    IconButton(onClick = {
                        Handoff.toAgenda = ScreenFilters(
                            date = selectedDate,
                            roomId = selectedRoomId.takeIf { it.isNotBlank() },
                            shiftId = selectedShift?.id,
                        )
                        onNavigateToAgenda()
                    }) {
                        Icon(
                            Icons.Default.CalendarMonth,
                            contentDescription = "Ver agenda",
                            tint = Color.White,
                        )
                    }
                    TextButton(
                        onClick = { showDatePicker = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = Color.White),
                    ) {
                        Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(formatDateShort(selectedDate), fontSize = 13.sp)
                    }
                },
            )
        },
        // The voice assistant is opened from the global mic FAB (AppNavigation, AND-006).
        floatingActionButton = {
            // Closed days cannot take reservations (issue #27, P2): the FAB
            // stays visible but is inert (this material3 overload has no `enabled`).
            ExtendedFloatingActionButton(
                onClick = { if (!isClosed) viewModel.openNewReservation() },
                containerColor = if (isClosed) Stone500 else Green800,
                contentColor = Color.White,
                icon = { Icon(Icons.Default.Add, "Nueva reserva") },
                text = { Text("Nueva reserva") },
            )
        },
    ) { innerPadding ->
        ServiceViewport(
            modifier = Modifier.padding(innerPadding),
            arrivals = {
                if (!isLoading) {
                    ProximasLlegadasSection(
                        reservations = upcomingReservations,
                        onMarkArrived = { viewModel.markArrived(it) },
                        waiterLabel = { id -> waiters.labelFor(id) },
                    )
                }
            },
        ) { planHeight ->
            // Turnos activos del local
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(shifts) { shift ->
                    FilterChip(
                        selected = shift == selectedShift,
                        onClick = { viewModel.selectShift(shift) },
                        label = {
                            Text(
                                shift.name,
                                fontSize = 13.sp,
                                color = if (shift == selectedShift) Color.White else Stone900,
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Stone100,
                            selectedContainerColor = Green800,
                            labelColor = Stone900,
                            selectedLabelColor = Color.White,
                        ),
                        border = null,
                    )
                }
            }

            // Franja horaria (30 min) del turno: los estados del plano se
            // calculan para esta franja, igual que la web (issue #27, P2).
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item {
                    Text(
                        "Franja",
                        fontSize = 11.sp,
                        color = Stone500,
                        fontWeight = FontWeight.Medium,
                    )
                }
                item {
                    SlotChip(
                        label = if (isToday) "Tiempo real" else "Inicio turno",
                        selected = selectedSlot == null,
                        onClick = { viewModel.selectSlot(null) },
                    )
                }
                selectedShift?.let { shift ->
                    items(shiftSlots(shift)) { slot ->
                        SlotChip(
                            label = slot,
                            selected = selectedSlot == slot,
                            onClick = { viewModel.selectSlot(slot) },
                        )
                    }
                }
            }

            // Closed day according to shifts.days_of_week (issue #27, P2).
            if (isClosed) {
                ServiceClosedDayBanner()
            }

            if (rooms.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(rooms) { room ->
                        RoomChip(
                            room = room,
                            isSelected = room.id == selectedRoomId,
                            onClick = { viewModel.selectRoom(room.id) },
                        )
                    }
                }
            }

            errorMessage?.let { msg ->
                ServiceErrorBanner(
                    message = msg,
                    onRetry = { viewModel.load() },
                )
            }

            if (isLoading) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = Green800)
                }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    // Floor plan — main content area
                    if (roomTables.isNotEmpty()) {
                        FloorCanvas(
                            tables = roomTables,
                            selectedTableIds = selectedTableIds,
                            canvasWidth = currentRoom?.canvas_width ?: 1200f,
                            canvasHeight = currentRoom?.canvas_height ?: 800f,
                            onTableClick = { viewModel.toggleTableSelection(it) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(planHeight)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                        // Color legend
                        TableColorLegend(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(minOf(planHeight, 200.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Sin mesas en este salón", color = Stone500)
                        }
                    }

                    // Single-table quick-action bar
                    if (selectedTableIds.size == 1) {
                        val tableId = selectedTableIds.first()
                        val table = roomTables.find { it.id == tableId }
                        TableQuickActionBar(
                            tableLabel = table?.label ?: tableId,
                            onOcupar = { viewModel.updateTableStatus(tableId, "occupied") },
                            onLimpiar = { viewModel.updateTableStatus(tableId, "cleaning") },
                            onLiberar = { viewModel.updateTableStatus(tableId, "available") },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }

                    // Combined tables banner
                    if (selectedTableIds.size >= 2) {
                        val selectedTables = roomTables.filter { it.id in selectedTableIds }
                        val totalCapacity = selectedTables.sumOf { it.capacity ?: 0 }
                        val labels = selectedTables.joinToString(" + ") { it.label }
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            colors = CardDefaults.cardColors(containerColor = Green50),
                            border = BorderStroke(1.dp, Green800),
                        ) {
                            Text(
                                "$labels · $totalCapacity plazas combinadas",
                                modifier = Modifier.padding(12.dp),
                                color = Green800,
                                fontWeight = FontWeight.Medium,
                                fontSize = 14.sp,
                            )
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
            initialTableIds = selectedTableIds,
            onDismiss = { viewModel.closeNewReservation() },
            onReservationCreated = {
                viewModel.closeNewReservation()
                viewModel.load()
            },
        )
    }
}

@Composable
fun ServiceErrorBanner(message: String, onRetry: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = Color(0xFFFEE2E2),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFEF4444)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                message.ifBlank { "Error al cargar el servicio" },
                color = Color(0xFFB91C1C),
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFB91C1C),
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("Reintentar", fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun RoomChip(room: Room, isSelected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = isSelected,
        onClick = onClick,
        label = { Text(room.name) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = Green800,
            selectedLabelColor = Color.White,
        ),
    )
}

/** One 30-minute slot of the "Franja" row (issue #27, P2). */
@Composable
private fun SlotChip(label: String, selected: Boolean, onClick: () -> Unit) {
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

/** Banner shown when the selected date is a closed day (issue #27, P2). */
@Composable
private fun ServiceClosedDayBanner() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        color = Color(0xFFFEE2E2),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFEF4444)),
    ) {
        Text(
            "🔴 Día cerrado: este día el restaurante no abre (según los turnos). " +
                "No se pueden gestionar reservas.",
            modifier = Modifier.padding(12.dp),
            color = Color(0xFFB91C1C),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
fun FloorCanvas(
    tables: List<Table>,
    selectedTableIds: List<String>,
    canvasWidth: Float,
    canvasHeight: Float,
    onTableClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val textPaint = remember {
        android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
            isAntiAlias = true
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
    }
    val subPaint = remember {
        android.graphics.Paint().apply {
            color = android.graphics.Color.argb(217, 255, 255, 255)
            textAlign = android.graphics.Paint.Align.CENTER
            isFakeBoldText = true
            isAntiAlias = true
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFEEF2ED))
            .border(1.dp, Stone200, RoundedCornerShape(12.dp)),
    ) {
        val containerW = with(LocalDensity.current) { maxWidth.toPx() }
        val containerH = with(LocalDensity.current) { maxHeight.toPx() }
        val scale = minOf(containerW / canvasWidth, containerH / canvasHeight) * 0.88f
        val offsetX = (containerW - canvasWidth * scale) / 2f
        val offsetY = (containerH - canvasHeight * scale) / 2f

        // Centre of each table in canvas coords
        fun tableCentre(table: Table): Pair<Float, Float> {
            val (tw, th) = tableDim(table.capacity ?: DEFAULT_TABLE_CAPACITY)
            return Pair(table.position_x * scale + offsetX + tw * scale / 2f,
                        table.position_y * scale + offsetY + th * scale / 2f)
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(tables, selectedTableIds) {
                    detectTapGestures { tap ->
                        tables.forEach { table ->
                            val (cx, cy) = tableCentre(table)
                            val (tw, th) = tableDim(table.capacity ?: DEFAULT_TABLE_CAPACITY)
                            val hitR = maxOf(tw, th) * scale / 2f * 1.5f
                            if (sqrt((tap.x - cx).pow(2) + (tap.y - cy).pow(2)) <= hitR) {
                                onTableClick(table.id)
                                return@forEach
                            }
                        }
                    }
                },
        ) {
            tables.forEach { table ->
                val cap = table.capacity ?: DEFAULT_TABLE_CAPACITY
                val (twRaw, thRaw) = tableDim(cap)
                val tw = twRaw * scale; val th = thRaw * scale
                val isCircle = table.shape != "square" && table.shape != "rectangle"
                val isSelected = table.id in selectedTableIds
                val cx = table.position_x * scale + offsetX + tw / 2f
                val cy = table.position_y * scale + offsetY + th / 2f

                val colors = tableColors(table.status ?: "available", isSelected)
                drawTableFull(table, cx, cy, tw, th, isCircle, isSelected, colors[0], colors[1], colors[2], colors[3], textPaint, subPaint)
            }
        }
    }
}

@Composable
fun ProximasLlegadasSection(
    reservations: List<Reservation>,
    onMarkArrived: (String) -> Unit = {},
    waiterLabel: (String?) -> String? = { null },
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Próximas llegadas",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = Stone900,
            )
            Text(
                "${reservations.size}",
                fontSize = 13.sp,
                color = Stone500,
            )
        }

        if (reservations.isEmpty()) {
            Text(
                "Sin reservas pendientes",
                color = Stone500,
                fontSize = 13.sp,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            reservations.forEach { reservation ->
                ProximasLlegadasRow(
                    reservation = reservation,
                    onMarkArrived = onMarkArrived,
                    waiterLabel = waiterLabel(reservation.waiter_id),
                )
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
fun ProximasLlegadasRow(
    reservation: Reservation,
    onMarkArrived: (String) -> Unit = {},
    waiterLabel: String? = null,
) {
    val statusColor = when (reservation.status) {
        "confirmed" -> Color(0xFF166534)
        "pending"   -> Color(0xFFD97706)
        else        -> Stone500
    }
    val statusLabel = when (reservation.status) {
        "confirmed" -> "Confirmada"
        "pending"   -> "Pendiente"
        else        -> reservation.status
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "${reservation.time.take(5)} · ${reservation.guest_name}",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    color = Stone900,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${reservation.party_size}p · $statusLabel",
                    fontSize = 13.sp,
                    color = statusColor,
                )
                // Assigned waiter; an inactive one is marked (issue #27, P3).
                waiterLabel?.let {
                    Text(
                        "Camarero: $it",
                        fontSize = 11.sp,
                        color = Stone500,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // Ha llegado action
            OutlinedButton(
                onClick = { onMarkArrived(reservation.id) },
                border = BorderStroke(1.dp, Green800),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Text("Ha llegado", fontSize = 11.sp, color = Green800)
            }
        }
    }
}

@Composable
fun TableColorLegend(modifier: Modifier = Modifier) {
    val items = listOf(
        Color(0xFF22C55E) to "Libre",
        Color(0xFFF59E0B) to "Reservada",
        Color(0xFFEF4444) to "Ocupada",
        Color(0xFF8B5CF6) to "Limpieza",
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { (color, label) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(color, RoundedCornerShape(50)),
                )
                Text(label, fontSize = 11.sp, color = Stone500)
            }
        }
    }
}

@Composable
fun TableQuickActionBar(
    tableLabel: String,
    onOcupar: () -> Unit,
    onLimpiar: () -> Unit,
    onLiberar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Mesa $tableLabel",
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = Stone900,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onOcupar,
                    colors = ButtonDefaults.buttonColors(containerColor = Green800),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                ) { Text("Ocupar", fontSize = 13.sp) }
                OutlinedButton(
                    onClick = onLimpiar,
                    border = BorderStroke(1.dp, Stone500),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                ) { Text("Limpiar", fontSize = 13.sp, color = Stone500) }
                OutlinedButton(
                    onClick = onLiberar,
                    border = BorderStroke(1.dp, Green800),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                ) { Text("Liberar", fontSize = 13.sp, color = Green800) }
            }
        }
    }
}

private fun formatDateShort(date: String): String {
    return try {
        val d = LocalDate.parse(date)
        val formatter = DateTimeFormatter.ofPattern("d MMM", Locale("es"))
        d.format(formatter)
    } catch (e: Exception) {
        date
    }
}
