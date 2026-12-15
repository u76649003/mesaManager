package com.mesamanager.native_app.ui.reservation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.ui.floor.drawTableFull
import com.mesamanager.native_app.ui.floor.tableDim
import com.mesamanager.native_app.ui.floor.tableColors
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
    val guestEmail by viewModel.guestEmail.collectAsState()
    val partySize by viewModel.partySize.collectAsState()
    val durationMinutes by viewModel.durationMinutes.collectAsState()
    val sendEmail by viewModel.sendEmail.collectAsState()
    val selectedDate by viewModel.selectedDate.collectAsState()
    val selectedTime by viewModel.selectedTime.collectAsState()
    val selectedRoomId by viewModel.selectedRoomId.collectAsState()
    val selectedTableIds by viewModel.selectedTableIds.collectAsState()
    val uiState by viewModel.uiState.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showRoomDropdown by remember { mutableStateOf(false) }
    var showDurationDropdown by remember { mutableStateOf(false) }
    var showPhoneField by remember { mutableStateOf(false) }
    var showNotesField by remember { mutableStateOf(false) }
    var notesText by remember { mutableStateOf("") }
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
    val selectedTables = roomTables.filter { it.id in selectedTableIds }
    val totalCapacity = selectedTables.sumOf { it.capacity ?: 0 }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Stone50,
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(innerPadding)
                    .imePadding()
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

                // 2. Row: party size + time + duration
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Party size stepper
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(14.dp), tint = Stone500)
                            Spacer(Modifier.width(3.dp))
                            Text("Comensales", fontSize = 11.sp, color = Stone500)
                        }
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

                    // Duration dropdown
                    Box(modifier = Modifier.weight(1f)) {
                        val durationLabel = "${durationMinutes}min"
                        OutlinedTextField(
                            value = durationLabel,
                            onValueChange = {},
                            label = { Text("Duración") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showDurationDropdown = true },
                            readOnly = true,
                            enabled = false,
                            colors = OutlinedTextFieldDefaults.colors(
                                disabledTextColor = MaterialTheme.colorScheme.onSurface,
                                disabledBorderColor = MaterialTheme.colorScheme.outline,
                                disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                        DropdownMenu(
                            expanded = showDurationDropdown,
                            onDismissRequest = { showDurationDropdown = false },
                        ) {
                            listOf(60, 90, 120, 150, 180).forEach { mins ->
                                DropdownMenuItem(
                                    text = { Text("${mins}min") },
                                    onClick = {
                                        viewModel.durationMinutes.value = mins
                                        showDurationDropdown = false
                                    },
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                // Capacity warning
                if (totalCapacity > 0 && partySize > totalCapacity) {
                    val overflow = partySize - totalCapacity
                    val bgColor = if (overflow <= 2) Color(0xFFFEF3C7) else Color(0xFFFFEDD5)
                    val borderCol = if (overflow <= 2) Color(0xFFF59E0B) else Color(0xFFF97316)
                    val warningMsg = if (overflow <= 2)
                        "La mesa tiene capacidad para $totalCapacity personas. Se necesitarán sillas adicionales."
                    else
                        "Para $partySize comensales es mejor unir mesas. Puedes seleccionar mesas adicionales en el plano."
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bgColor, RoundedCornerShape(8.dp))
                            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("⚠️", fontSize = 15.sp)
                        Text(warningMsg, fontSize = 12.sp, color = Color(0xFF92400E))
                    }
                    Spacer(Modifier.height(8.dp))
                }

                // 2b. Row: room
                Box(modifier = Modifier.fillMaxWidth()) {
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

                // Email (always visible)
                OutlinedTextField(
                    value = guestEmail,
                    onValueChange = { viewModel.guestEmail.value = it },
                    label = { Text("Email (opcional)") },
                    leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, tint = Stone500) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Enviar confirmación por email", fontSize = 13.sp, color = Stone500)
                    Switch(
                        checked = sendEmail,
                        onCheckedChange = { if (guestEmail.isNotBlank()) viewModel.sendEmail.value = it },
                        enabled = guestEmail.isNotBlank(),
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Green800),
                    )
                }

                Spacer(Modifier.height(4.dp))

                // 5. Phone / Notes (collapsible extras)
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    TextButton(onClick = { showPhoneField = !showPhoneField }) {
                        Text(if (showPhoneField) "− Tel." else "+ Tel.", color = Green800, fontSize = 13.sp)
                    }
                    TextButton(onClick = { showNotesField = !showNotesField }) {
                        Text(if (showNotesField) "− Notas" else "+ Notas", color = Green800, fontSize = 13.sp)
                    }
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
                    Spacer(Modifier.height(8.dp))
                }

                if (showNotesField) {
                    OutlinedTextField(
                        value = notesText,
                        onValueChange = { notesText = it; viewModel.notes.value = it },
                        label = { Text("Notas") },
                        placeholder = { Text("Alergias, celebración, preferencias de mesa…", color = Stone500) },
                        leadingIcon = { Icon(Icons.Default.Notes, contentDescription = null, tint = Stone500) },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 5,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    )
                    Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(8.dp))

                // 6. Summary
                if (guestName.isNotBlank() || selectedTableIds.isNotEmpty()) {
                    val tableLabel = when {
                        selectedTables.isEmpty() -> "Sin mesa asignada"
                        selectedTables.size == 1 -> "Mesa ${selectedTables[0].label}"
                        else -> selectedTables.joinToString(" + ") { it.label } + " · $totalCapacity plazas"
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Stone100),
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Resumen", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("${formatDateDisplay(selectedDate)} · ${selectedTime.take(5)} · ${durationMinutes}min", fontSize = 13.sp)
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

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(tables, selectedTableIds) {
                    detectTapGestures { tap ->
                        tables.forEach { table ->
                            if (table.status == "occupied") return@forEach
                            val (twRaw, thRaw) = tableDim(table.capacity ?: 2)
                            val tw = twRaw * scale; val th = thRaw * scale
                            val cx = table.position_x * scale + offsetX + tw / 2f
                            val cy = table.position_y * scale + offsetY + th / 2f
                            val hitR = maxOf(tw, th) / 2f * 1.5f
                            val dx = tap.x - cx; val dy = tap.y - cy
                            if (kotlin.math.sqrt(dx * dx + dy * dy) <= hitR) {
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

private fun formatDateDisplay(date: String): String {
    return try {
        val d = LocalDate.parse(date)
        val formatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale("es"))
        d.format(formatter).replaceFirstChar { it.uppercase() }
    } catch (e: Exception) {
        date
    }
}
