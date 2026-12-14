package com.mesamanager.native_app.ui.reservation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewReservationSheet(
    initialDate: String = "",
    initialTableIds: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onReservationCreated: () -> Unit,
    viewModel: ReservationViewModel = viewModel(),
) {
    val rooms by viewModel.rooms.collectAsState()
    val tables by viewModel.tables.collectAsState()
    val guestName by viewModel.guestName.collectAsState()
    val guestPhone by viewModel.guestPhone.collectAsState()
    val partySize by viewModel.partySize.collectAsState()
    val selectedDate by viewModel.selectedDate.collectAsState()
    val selectedTime by viewModel.selectedTime.collectAsState()
    val selectedRoomId by viewModel.selectedRoomId.collectAsState()
    val selectedTableIds by viewModel.selectedTableIds.collectAsState()
    val uiState by viewModel.uiState.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showRoomDropdown by remember { mutableStateOf(false) }
    var showPhoneField by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.prefill(
            date = initialDate.ifEmpty { selectedDate },
            tableIds = initialTableIds,
        )
    }

    LaunchedEffect(uiState) {
        when (uiState) {
            is ReservationUiState.Success -> onReservationCreated()
            is ReservationUiState.Error -> {
                snackbarHostState.showSnackbar((uiState as ReservationUiState.Error).message)
                viewModel.resetState()
            }
            else -> Unit
        }
    }

    val roomTables = tables.filter { it.room_id == selectedRoomId }
    val selectedRoom = rooms.find { it.id == selectedRoomId }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Nueva reserva",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Cerrar")
                    }
                }

                Spacer(Modifier.height(16.dp))

                // 1. Date field
                OutlinedTextField(
                    value = formatDateDisplay(selectedDate),
                    onValueChange = {},
                    label = { Text("Fecha") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDatePicker = true },
                    readOnly = true,
                    enabled = false,
                    colors = OutlinedTextFieldDefaults.colors(
                        disabledTextColor = MaterialTheme.colorScheme.onSurface,
                        disabledBorderColor = MaterialTheme.colorScheme.outline,
                        disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )

                Spacer(Modifier.height(12.dp))

                // 2. Row: party size + time + room
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Party size stepper
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Personas", fontSize = 12.sp, color = Stone500)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            IconButton(
                                onClick = { if (partySize > 1) viewModel.partySize.value = partySize - 1 },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                            Text(
                                "$partySize",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(32.dp),
                                textAlign = TextAlign.Center,
                            )
                            IconButton(
                                onClick = { viewModel.partySize.value = partySize + 1 },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    // Time picker
                    OutlinedTextField(
                        value = selectedTime.take(5),
                        onValueChange = {},
                        label = { Text("Hora") },
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showTimePicker = true },
                        readOnly = true,
                        enabled = false,
                        colors = OutlinedTextFieldDefaults.colors(
                            disabledTextColor = MaterialTheme.colorScheme.onSurface,
                            disabledBorderColor = MaterialTheme.colorScheme.outline,
                            disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )

                    // Room dropdown
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedTextField(
                            value = selectedRoom?.name ?: "Zona",
                            onValueChange = {},
                            label = { Text("Zona") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showRoomDropdown = true },
                            readOnly = true,
                            enabled = false,
                            colors = OutlinedTextFieldDefaults.colors(
                                disabledTextColor = MaterialTheme.colorScheme.onSurface,
                                disabledBorderColor = MaterialTheme.colorScheme.outline,
                                disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                        DropdownMenu(
                            expanded = showRoomDropdown,
                            onDismissRequest = { showRoomDropdown = false },
                        ) {
                            rooms.forEach { room ->
                                DropdownMenuItem(
                                    text = { Text(room.name) },
                                    onClick = {
                                        viewModel.selectedRoomId.value = room.id
                                        showRoomDropdown = false
                                    },
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))

                // 3. Compact floor canvas
                Text(
                    "Mesas disponibles",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )

                if (roomTables.isNotEmpty()) {
                    CompactFloorCanvas(
                        tables = roomTables,
                        selectedTableIds = selectedTableIds,
                        canvasWidth = selectedRoom?.canvas_width ?: 1200f,
                        canvasHeight = selectedRoom?.canvas_height ?: 800f,
                        onTableClick = { viewModel.toggleTable(it) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(250.dp),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(100.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Sin mesas en este salón", color = Stone500)
                    }
                }

                Spacer(Modifier.height(16.dp))

                // 4. Guest name
                OutlinedTextField(
                    value = guestName,
                    onValueChange = { viewModel.guestName.value = it },
                    label = { Text("Nombre del cliente *") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                Spacer(Modifier.height(8.dp))

                // 5. Phone (collapsible)
                TextButton(onClick = { showPhoneField = !showPhoneField }) {
                    Text(
                        if (showPhoneField) "− Ocultar teléfono" else "+ Añadir teléfono",
                        color = Green800,
                        fontSize = 13.sp,
                    )
                }
                if (showPhoneField) {
                    OutlinedTextField(
                        value = guestPhone,
                        onValueChange = { viewModel.guestPhone.value = it },
                        label = { Text("Teléfono (opcional)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    )
                }

                Spacer(Modifier.height(16.dp))

                // 6. Summary
                if (guestName.isNotBlank() || selectedTableIds.isNotEmpty()) {
                    val selectedTables = roomTables.filter { it.id in selectedTableIds }
                    val totalCap = selectedTables.sumOf { it.capacity ?: 0 }
                    val tableLabel = when {
                        selectedTables.isEmpty() -> "Sin mesa asignada"
                        selectedTables.size == 1 -> "Mesa ${selectedTables[0].label}"
                        else -> selectedTables.joinToString(" + ") { it.label } + " · $totalCap plazas"
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Stone100),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Resumen", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("${formatDateDisplay(selectedDate)} · ${selectedTime.take(5)}", fontSize = 13.sp)
                            Text("$partySize personas", fontSize = 13.sp)
                            Text(tableLabel, fontSize = 13.sp)
                            if (guestName.isNotBlank()) Text(guestName, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }

                // 7. Save button
                Button(
                    onClick = { viewModel.save() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    enabled = uiState !is ReservationUiState.Saving,
                    colors = ButtonDefaults.buttonColors(containerColor = Green800),
                ) {
                    if (uiState is ReservationUiState.Saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("Guardar reserva", fontSize = 16.sp)
                    }
                }

                Spacer(Modifier.height(32.dp))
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
                        viewModel.selectedDate.value = date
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

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = try { selectedTime.split(":")[0].toInt() } catch (e: Exception) { 20 },
            initialMinute = try { selectedTime.split(":")[1].toInt() } catch (e: Exception) { 0 },
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    val h = timePickerState.hour.toString().padStart(2, '0')
                    val m = timePickerState.minute.toString().padStart(2, '0')
                    viewModel.selectedTime.value = "$h:$m"
                    showTimePicker = false
                }) { Text("Aceptar") }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) { Text("Cancelar") }
            },
            text = {
                TimePicker(state = timePickerState)
            },
        )
    }
}

@Composable
fun CompactFloorCanvas(
    tables: List<Table>,
    selectedTableIds: List<String>,
    canvasWidth: Float,
    canvasHeight: Float,
    onTableClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Stone100)
            .border(1.dp, Stone200, RoundedCornerShape(8.dp)),
    ) {
        val containerWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val containerHeightPx = with(LocalDensity.current) { maxHeight.toPx() }
        val density = LocalDensity.current

        val scaleX = containerWidthPx / canvasWidth
        val scaleY = containerHeightPx / canvasHeight
        val scale = minOf(scaleX, scaleY) * 0.95f

        val offsetX = (containerWidthPx - canvasWidth * scale) / 2f
        val offsetY = (containerHeightPx - canvasHeight * scale) / 2f

        // Selection outline overlay
        if (selectedTableIds.size >= 2) {
            val selectedTables = tables.filter { it.id in selectedTableIds }
            val minX = selectedTables.minOf { it.position_x } * scale + offsetX - 4f
            val minY = selectedTables.minOf { it.position_y } * scale + offsetY - 4f
            val maxX = selectedTables.maxOf { it.position_x + 60f } * scale + offsetX + 4f
            val maxY = selectedTables.maxOf { it.position_y + 60f } * scale + offsetY + 4f

            val totalCap = selectedTables.sumOf { it.capacity ?: 0 }
            val labels = selectedTables.joinToString("+") { it.label }

            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(
                    color = Color(0xFF166534),
                    topLeft = Offset(minX, minY),
                    size = Size(maxX - minX, maxY - minY),
                    style = Stroke(
                        width = 3f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 5f)),
                    ),
                )
            }
        }

        tables.forEach { table ->
            val xPx = table.position_x * scale + offsetX
            val yPx = table.position_y * scale + offsetY
            val tableSizePx = 56f * scale

            val isSelected = table.id in selectedTableIds
            val (bg, border, labelColor) = when {
                isSelected -> Triple(Color(0xFF166534), Color(0xFF0F4522), Color.White)
                table.status == "occupied" -> Triple(Color(0xFFDC2626), Color(0xFF991B1B), Color.White)
                table.status == "reserved" -> Triple(Color(0xFFF97316), Color(0xFFC2410C), Color.White)
                else -> Triple(Color.White, Color(0xFF9CA3AF), Color(0xFF1C1917))
            }
            val isCircle = table.shape != "square" && table.shape != "rectangle"
            val clipShape = if (isCircle) androidx.compose.foundation.shape.CircleShape
                           else RoundedCornerShape(4.dp)

            with(density) {
                Box(
                    modifier = Modifier
                        .offset(x = xPx.toDp(), y = yPx.toDp())
                        .size(tableSizePx.toDp())
                        .clip(clipShape)
                        .background(bg)
                        .border(
                            BorderStroke(if (isSelected) 2.dp else 1.dp, border),
                            clipShape,
                        )
                        .clickable {
                            if (table.status != "occupied") onTableClick(table.id)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = table.label,
                        fontSize = (9f * scale).coerceIn(7f, 14f).sp,
                        fontWeight = FontWeight.Bold,
                        color = labelColor,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun formatDateDisplay(date: String): String {
    return try {
        val d = LocalDate.parse(date)
        val formatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale("es"))
        d.format(formatter).replaceFirstChar { it.uppercase() }
    } catch (e: Exception) {
        date
    }
}
