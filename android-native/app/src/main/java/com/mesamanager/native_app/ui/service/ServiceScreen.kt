package com.mesamanager.native_app.ui.service

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Room
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.ui.floor.buildChairs
import com.mesamanager.native_app.ui.floor.drawTableFull
import com.mesamanager.native_app.ui.floor.tableDim
import com.mesamanager.native_app.ui.floor.tableColors
import com.mesamanager.native_app.ui.hablar.HablarViewModel
import com.mesamanager.native_app.ui.hablar.VoiceFab
import com.mesamanager.native_app.ui.hablar.VoiceMode
import com.mesamanager.native_app.ui.reservation.NewReservationSheet
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.*
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceScreen(
    onNavigateToAlerts: () -> Unit = {},
    viewModel: ServiceViewModel = viewModel(),
    voiceVm: HablarViewModel = viewModel(),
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
    val upcomingReservations by viewModel.upcomingReservations.collectAsState()
    val overdueReservations by viewModel.overdueReservations.collectAsState()
    val currentTime by viewModel.currentTime.collectAsState()
    val voiceMode by voiceVm.mode.collectAsState()
    val voiceMessages by voiceVm.messages.collectAsState()
    val lastAssistantMessage = voiceMessages.lastOrNull { !it.isUser }

    var showDatePicker by remember { mutableStateOf(false) }

    val activeShift = shifts.firstOrNull { shift ->
        val now = java.time.LocalTime.now()
        try {
            val start = java.time.LocalTime.parse(shift.start_time)
            val end = java.time.LocalTime.parse(shift.end_time)
            now.isAfter(start) && now.isBefore(end)
        } catch (e: Exception) {
            false
        }
    }

    val roomTables = tables.filter { it.room_id == selectedRoomId }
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
                                activeShift?.let { append(" · ${it.name}") }
                            },
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.8f),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
                actions = {
                    if (overdueReservations.isNotEmpty()) {
                        BadgedBox(badge = { Badge { Text("${overdueReservations.size}") } }) {
                            IconButton(onClick = { onNavigateToAlerts() }) {
                                Icon(Icons.Default.NotificationsActive, contentDescription = "Alertas", tint = Color.White)
                            }
                        }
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
        floatingActionButton = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VoiceFab(vm = voiceVm, size = 52.dp)
                ExtendedFloatingActionButton(
                    onClick = { viewModel.openNewReservation() },
                    containerColor = Green800,
                    contentColor = Color.White,
                    icon = { Icon(Icons.Default.Add, "Nueva reserva") },
                    text = { Text("Nueva reserva") },
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Stone50),
            ) {
            // Turno selector (Desayuno / Comida / Cena / Noche)
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(ServiceShift.entries) { shift ->
                    FilterChip(
                        selected = shift == selectedShift,
                        onClick = { viewModel.selectShift(shift) },
                        label = {
                            Text(
                                shift.label,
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
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                ) {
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
                                .height(340.dp)
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                        // Color legend
                        TableColorLegend(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp))
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(200.dp),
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
                        val bannerText = if (totalCapacity > 0) {
                            "$labels · $totalCapacity plazas combinadas"
                        } else {
                            "$labels · ${selectedTables.size} mesas combinadas"
                        }
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            colors = CardDefaults.cardColors(containerColor = Green50),
                            border = BorderStroke(1.dp, Green800),
                        ) {
                            Text(
                                bannerText,
                                modifier = Modifier.padding(12.dp),
                                color = Green800,
                                fontWeight = FontWeight.Medium,
                                fontSize = 14.sp,
                            )
                        }
                    }

                    // Próximas llegadas section
                    ProximasLlegadasSection(
                        reservations = upcomingReservations,
                        onMarkArrived = { viewModel.markArrived(it) },
                    )

                    // Llegadas con retraso — solo se muestra cuando hay reservas tardías
                    if (overdueReservations.isNotEmpty()) {
                        OverdueArrivalsSection(
                            reservations = overdueReservations,
                            currentTime = currentTime,
                            tables = tables,
                            rooms = rooms,
                            onPostpone = { id, minutes -> viewModel.postpone(id, minutes) },
                            onMarkNoShow = { viewModel.markNoShow(it) },
                            onCancel = { viewModel.cancelReservation(it) },
                        )
                    }

                    Spacer(modifier = Modifier.height(80.dp))
                }
            }
        }

            // Voice response overlay — appears above the FAB when assistant speaks
            androidx.compose.animation.AnimatedVisibility(
                visible = voiceMode == VoiceMode.SPEAKING || voiceMode == VoiceMode.PROCESSING,
                enter = androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 76.dp),
            ) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1E293B)),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (voiceMode == VoiceMode.PROCESSING) {
                            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        }
                        Text(
                            text = if (voiceMode == VoiceMode.PROCESSING) "Procesando…"
                                   else lastAssistantMessage?.text ?: "…",
                            color = Color.White,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f),
                        )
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
            val (tw, th) = tableDim(table.capacity ?: 2)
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
                            val (tw, th) = tableDim(table.capacity ?: 2)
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
                val cap = table.capacity ?: 2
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
            reservations.take(5).forEach { reservation ->
                ProximasLlegadasRow(reservation = reservation, onMarkArrived = onMarkArrived)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
fun ProximasLlegadasRow(
    reservation: Reservation,
    onMarkArrived: (String) -> Unit = {},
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
            Text(
                reservation.time.take(5),
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = Stone900,
                modifier = Modifier.width(44.dp),
            )
            Text(
                reservation.guest_name,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${reservation.party_size}p",
                fontSize = 13.sp,
                color = Stone500,
            )
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = statusColor.copy(alpha = 0.1f),
            ) {
                Text(
                    statusLabel,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    color = statusColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            // Ha llegado action
            OutlinedButton(
                onClick = { onMarkArrived(reservation.id) },
                border = BorderStroke(1.dp, Green800),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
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

/** Calcula cuántos minutos han pasado desde la hora prevista (formato "HH:mm"). */
private fun minutesOverdue(reservationTime: String, currentTime: String): Int {
    fun toMinutes(t: String): Int? {
        val parts = t.trim().take(5).split(":")
        if (parts.size < 2) return null
        return (parts[0].toIntOrNull() ?: return null) * 60 + (parts[1].toIntOrNull() ?: return null)
    }
    val res = toMinutes(reservationTime) ?: return 0
    val now = toMinutes(currentTime) ?: return 0
    return maxOf(0, now - res)
}

@Composable
fun OverdueArrivalsSection(
    reservations: List<Reservation>,
    currentTime: String,
    tables: List<Table> = emptyList(),
    rooms: List<Room> = emptyList(),
    onPostpone: (String, Int) -> Unit,
    onMarkNoShow: (String) -> Unit,
    onCancel: (String) -> Unit,
) {
    val orange = Color(0xFFF97316)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Timer,
                contentDescription = null,
                tint = orange,
                modifier = Modifier.size(18.dp),
            )
            Text(
                "Llegadas con retraso",
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = orange,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${reservations.size}",
                fontSize = 13.sp,
                color = orange.copy(alpha = 0.7f),
            )
        }
        reservations.forEach { reservation ->
            OverdueReservationCard(
                reservation = reservation,
                minutesLate = minutesOverdue(reservation.time, currentTime),
                tables = tables,
                rooms = rooms,
                onPostpone = onPostpone,
                onMarkNoShow = onMarkNoShow,
                onCancel = onCancel,
            )
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
fun OverdueReservationCard(
    reservation: Reservation,
    minutesLate: Int,
    tables: List<Table> = emptyList(),
    rooms: List<Room> = emptyList(),
    onPostpone: (String, Int) -> Unit,
    onMarkNoShow: (String) -> Unit,
    onCancel: (String) -> Unit,
) {
    val orange = Color(0xFFF97316)
    val context = LocalContext.current

    var showNoShowDialog by remember { mutableStateOf(false) }
    var showCancelDialog by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Stone50),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        border = BorderStroke(1.dp, orange.copy(alpha = 0.4f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Nombre + retraso
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    reservation.guest_name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    color = Stone900,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = orange.copy(alpha = 0.12f),
                ) {
                    Text(
                        "${reservation.time.take(5)} · ${minutesLate}min de retraso",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        color = orange,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            // Comensales + sala/mesa (nombre legible cuando está en los datos cargados)
            val detail = buildString {
                append("${reservation.party_size} comensales")
                reservation.room_id?.let { roomId ->
                    val roomName = rooms.firstOrNull { it.id == roomId }?.name ?: roomId
                    append(" · $roomName")
                }
                reservation.table_id?.let { tableId ->
                    val tableLabel = tables.firstOrNull { it.id == tableId }?.label ?: tableId
                    append(" · Mesa $tableLabel")
                }
            }
            Text(
                detail,
                fontSize = 12.sp,
                color = Stone500,
            )

            // Acciones
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Posponer 10 min
                OutlinedButton(
                    onClick = { onPostpone(reservation.id, 10) },
                    border = BorderStroke(1.dp, orange),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Posponer 10 min", fontSize = 11.sp, color = orange)
                }

                // Llamar (solo si hay teléfono)
                if (!reservation.guest_phone.isNullOrBlank()) {
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${reservation.guest_phone}"))
                            context.startActivity(intent)
                        },
                        border = BorderStroke(1.dp, Stone500),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Text("Llamar", fontSize = 11.sp, color = Stone500)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // No presentado
                OutlinedButton(
                    onClick = { showNoShowDialog = true },
                    border = BorderStroke(1.dp, Color(0xFFEF4444)),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Marcar no-presentado", fontSize = 11.sp, color = Color(0xFFEF4444))
                }

                // Cancelar
                OutlinedButton(
                    onClick = { showCancelDialog = true },
                    border = BorderStroke(1.dp, Stone500),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Cancelar", fontSize = 11.sp, color = Stone500)
                }
            }
        }
    }

    // Diálogo confirmación No presentado
    if (showNoShowDialog) {
        AlertDialog(
            onDismissRequest = { showNoShowDialog = false },
            title = { Text("No presentado") },
            text = { Text("¿Marcar a ${reservation.guest_name} como no presentado?") },
            confirmButton = {
                TextButton(onClick = {
                    onMarkNoShow(reservation.id)
                    showNoShowDialog = false
                }) { Text("Confirmar", color = Color(0xFFEF4444)) }
            },
            dismissButton = {
                TextButton(onClick = { showNoShowDialog = false }) { Text("Cancelar") }
            },
        )
    }

    // Diálogo confirmación Cancelar
    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            title = { Text("Cancelar reserva") },
            text = { Text("¿Cancelar la reserva de ${reservation.guest_name}?") },
            confirmButton = {
                TextButton(onClick = {
                    onCancel(reservation.id)
                    showCancelDialog = false
                }) { Text("Cancelar reserva", color = Color(0xFFEF4444)) }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) { Text("Volver") }
            },
        )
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
