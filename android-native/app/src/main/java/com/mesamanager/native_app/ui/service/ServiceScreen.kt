package com.mesamanager.native_app.ui.service

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.mesamanager.native_app.ui.reservation.NewReservationSheet
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServiceScreen(viewModel: ServiceViewModel = viewModel()) {
    val rooms by viewModel.rooms.collectAsState()
    val tables by viewModel.tables.collectAsState()
    val shifts by viewModel.shifts.collectAsState()
    val selectedRoomId by viewModel.selectedRoomId.collectAsState()
    val selectedDate by viewModel.selectedDate.collectAsState()
    val selectedTableIds by viewModel.selectedTableIds.collectAsState()
    val showNewReservation by viewModel.showNewReservation.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val upcomingReservations by viewModel.upcomingReservations.collectAsState()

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
            ExtendedFloatingActionButton(
                onClick = { viewModel.openNewReservation() },
                containerColor = Green800,
                contentColor = Color.White,
                icon = { Icon(Icons.Default.Add, "Nueva reserva") },
                text = { Text("Nueva reserva") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Stone50),
        ) {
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

                    // Próximas llegadas section
                    ProximasLlegadasSection(reservations = upcomingReservations)

                    Spacer(modifier = Modifier.height(80.dp))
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
    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFEEF2ED))
            .border(1.dp, Stone200, RoundedCornerShape(12.dp)),
    ) {
        val containerWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val containerHeightPx = with(LocalDensity.current) { maxHeight.toPx() }
        val density = LocalDensity.current

        val scaleX = containerWidthPx / canvasWidth
        val scaleY = containerHeightPx / canvasHeight
        val scale = minOf(scaleX, scaleY) * 0.92f

        val offsetX = (containerWidthPx - canvasWidth * scale) / 2f
        val offsetY = (containerHeightPx - canvasHeight * scale) / 2f

        // Dashed selection outline when 2+ tables are picked
        if (selectedTableIds.size >= 2) {
            val sel = tables.filter { it.id in selectedTableIds }
            val tableSz = 60f
            val minX = sel.minOf { it.position_x } * scale + offsetX - 6f
            val minY = sel.minOf { it.position_y } * scale + offsetY - 6f
            val maxX = sel.maxOf { it.position_x + tableSz } * scale + offsetX + 6f
            val maxY = sel.maxOf { it.position_y + tableSz } * scale + offsetY + 6f
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(
                    color = Color(0xFF166534),
                    topLeft = Offset(minX, minY),
                    size = Size(maxX - minX, maxY - minY),
                    style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 6f))),
                )
            }
        }

        // Draw each table
        tables.forEach { table ->
            val tableSizePx = 60f * scale
            val xPx = table.position_x * scale + offsetX
            val yPx = table.position_y * scale + offsetY
            val isSelected = table.id in selectedTableIds

            // Status → fill color and border color (vivid, matches mockup)
            val (bg, border, labelColor) = when {
                isSelected -> Triple(Color(0xFF166534), Color(0xFF0F4522), Color.White)
                table.status == "occupied" -> Triple(Color(0xFFDC2626), Color(0xFF991B1B), Color.White)
                table.status == "reserved" -> Triple(Color(0xFFF97316), Color(0xFFC2410C), Color.White)
                table.status == "cleaning" -> Triple(Color(0xFFFACC15), Color(0xFFB45309), Color(0xFF1C1917))
                else -> Triple(Color.White, Color(0xFF9CA3AF), Color(0xFF1C1917))
            }

            // Shape: "square"/"rectangle" → rounded rect, everything else → circle
            val isCircle = table.shape != "square" && table.shape != "rectangle"
            val clipShape = if (isCircle) androidx.compose.foundation.shape.CircleShape
                           else RoundedCornerShape(6.dp)

            with(density) {
                Box(
                    modifier = Modifier
                        .offset(x = xPx.toDp(), y = yPx.toDp())
                        .size(tableSizePx.toDp())
                        .clip(clipShape)
                        .background(bg)
                        .border(BorderStroke(if (isSelected) 3.dp else 1.5.dp, border), clipShape)
                        .clickable { onTableClick(table.id) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = table.label,
                            fontSize = (11f * scale).coerceIn(9f, 16f).sp,
                            fontWeight = FontWeight.Bold,
                            color = labelColor,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        table.capacity?.let { cap ->
                            Text(
                                text = "${cap}p",
                                fontSize = (8f * scale).coerceIn(6f, 11f).sp,
                                color = labelColor.copy(alpha = 0.75f),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ProximasLlegadasSection(reservations: List<Reservation>) {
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
                ProximasLlegadasRow(reservation)
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
fun ProximasLlegadasRow(reservation: Reservation) {
    val statusColor = when (reservation.status) {
        "confirmed" -> Color(0xFF166534)
        "pending" -> Color(0xFFD97706)
        else -> Stone500
    }
    val statusLabel = when (reservation.status) {
        "confirmed" -> "Confirmada"
        "pending" -> "Pendiente"
        else -> reservation.status
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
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
