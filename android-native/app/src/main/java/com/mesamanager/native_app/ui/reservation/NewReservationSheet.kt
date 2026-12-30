package com.mesamanager.native_app.ui.reservation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
    val context = androidx.compose.ui.platform.LocalContext.current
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
    val durationMinutes by viewModel.durationMinutes.collectAsState()
    val notes by viewModel.notes.collectAsState()
    val catalogError by viewModel.catalogError.collectAsState()
    val saveError by viewModel.saveError.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showRoomDropdown by remember { mutableStateOf(false) }
    // The draft lives in the ViewModel (issue 24): reopening the sheet after an
    // error shows the phone and notes that were already typed.
    var showPhoneField by remember { mutableStateOf(guestPhone.isNotBlank()) }
    var showNotesField by remember { mutableStateOf(notes.isNotBlank()) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.prefill(
            date = initialDate.ifEmpty { selectedDate },
            tableIds = initialTableIds,
        )
        if (catalogError != null) viewModel.load()
    }

    LaunchedEffect(uiState) {
        when (uiState) {
            is ReservationUiState.Success -> {
                val text = if ((uiState as ReservationUiState.Success).reconciled)
                    "La reserva ya se había guardado; no se ha duplicado" else "Reserva creada"
                viewModel.resetState()
                android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show()
                onReservationCreated()
            }
            // Errors stay in the footer next to Guardar (issue 24) instead of a
            // snackbar that the keyboard hides; the draft is kept.
            is ReservationUiState.Error -> viewModel.resetState()
            else -> Unit
        }
    }

    val roomTables = tables.filter { it.room_id == selectedRoomId }
    val selectedRoom = rooms.find { it.id == selectedRoomId }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Stone50,
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            val fields: @Composable ColumnScope.() -> Unit = {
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

                catalogError?.let { message ->
                    Surface(
                        color = Color(0xFFFEF3C7),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) {
                        Row(
                            Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(message, fontSize = 13.sp, color = Color(0xFF92400E), modifier = Modifier.weight(1f))
                            TextButton(onClick = { viewModel.load() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Reintentar")
                            }
                        }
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

                    OutlinedButton(
                        onClick = { showTimePicker = true },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Text(selectedTime.take(5).ifEmpty { "Elegir hora" })
                    }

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
                                        viewModel.selectRoom(room.id)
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
                    "Mesas · estado actual. La disponibilidad se comprueba al guardar.",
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

                // Duración (15–720 min, igual que la web)
                Text("Duración", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(60, 90, 120, 180).forEach { minutes ->
                        FilterChip(
                            selected = durationMinutes == minutes,
                            onClick = { viewModel.durationMinutes.value = minutes },
                            label = { Text(if (minutes % 60 == 0) "${minutes / 60} h" else "${minutes / 60} h ${minutes % 60}") },
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                // 4. Guest name
                OutlinedTextField(
                    value = guestName,
                    onValueChange = { viewModel.guestName.value = it },
                    label = { Text("Nombre del cliente *") },
                    modifier = Modifier.fillMaxWidth().keepVisibleWhenFocused(),
                    singleLine = true,
                )

                Spacer(Modifier.height(8.dp))

                // 5. Phone + Notes (collapsible extras)
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    TextButton(onClick = { showPhoneField = !showPhoneField }) {
                        Text(
                            if (showPhoneField) "− Tel." else "+ Tel.",
                            color = Green800,
                            fontSize = 13.sp,
                        )
                    }
                    TextButton(onClick = { showNotesField = !showNotesField }) {
                        Text(
                            if (showNotesField) "− Notas" else "+ Notas",
                            color = Green800,
                            fontSize = 13.sp,
                        )
                    }
                }
                if (showPhoneField) {
                    OutlinedTextField(
                        value = guestPhone,
                        onValueChange = { viewModel.guestPhone.value = it },
                        label = { Text("Teléfono (opcional)") },
                        modifier = Modifier.fillMaxWidth().keepVisibleWhenFocused(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (showNotesField) {
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { viewModel.notes.value = it },
                        label = { Text("Notas (opcional)") },
                        modifier = Modifier.fillMaxWidth().keepVisibleWhenFocused(),
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    )
                    Spacer(Modifier.height(8.dp))
                }

                Spacer(Modifier.height(8.dp))
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(innerPadding)
                    .imePadding()
                    .padding(horizontal = 16.dp),
            ) {
                // QA F1/O1 (#64): with the keyboard open and large text the footer must not take
                // the whole height. Guardar is always laid out; the fields keep room for the
                // field being typed; summary and message get the rest and scroll if needed.
                val layout = footerLayout(maxHeight)
                // Read inside the sheet: ModalBottomSheet has its own window and focus owner.
                val focusManager = LocalFocusManager.current
                val keyboard = LocalSoftwareKeyboardController.current
                Column(Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        content = fields,
                    )
                    // 6. Summary, reason and Guardar stay above the keyboard (issue 24).
                    val selectedTables = roomTables.filter { it.id in selectedTableIds }
                    val tableLabel = when {
                        selectedTables.isEmpty() -> "Sin mesa asignada"
                        selectedTables.size == 1 -> "Mesa ${selectedTables[0].label}"
                        else -> selectedTables.joinToString(" + ") { it.label } +
                            " · ${selectedTables.sumOf { it.places }} plazas"
                    }
                    val saving = uiState is ReservationUiState.Saving
                    val blocked = saveBlockedReason(guestName, selectedTime, saving)
                    HorizontalDivider(color = Stone200)
                    val summary: @Composable () -> Unit = {
                        Text(
                            reservationSummary(
                                formatDateDisplay(selectedDate), selectedTime, partySize, durationMinutes,
                                tableLabel, guestName,
                            ),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = layout.summaryLines,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                                .semantics { contentDescription = "Resumen de la reserva" },
                        )
                    }
                    val message: @Composable () -> Unit = {
                        (saveError ?: blocked)?.let { reason ->
                            Text(
                                reason,
                                fontSize = 12.sp,
                                color = if (saveError != null) Color(0xFFB91C1C) else Stone500,
                                // Never cut: a save error says whether the alta may have gone through.
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(max = layout.textMax)
                            .verticalScroll(rememberScrollState())
                            .padding(top = 4.dp),
                    ) {
                        // Short of room the message goes first, so the error is what stays in view.
                        if (layout.messageFirst) { message(); summary() } else { summary(); message() }
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            // QA F1 (#64): close the keyboard so the result (error, summary and
                            // Guardar) is shown in full, also on small phones with large text.
                            focusManager.clearFocus()
                            keyboard?.hide()
                            viewModel.save()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        enabled = !saving && blocked == null,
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

                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    (uiState as? ReservationUiState.KeyReused)?.let { pending ->
        AlertDialog(
            onDismissRequest = { viewModel.resetState() },
            title = { Text("Alta ya registrada") },
            text = {
                Text(
                    "Ya existe una reserva creada con los datos anteriores de este alta. " +
                        "Revísala en la agenda. ¿Descartar este reintento para empezar un alta nueva? No se enviará nada ahora."
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.discardPendingIntent(pending.slot, pending.intentId) }) {
                    Text("Descartar reintento")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.resetState() }) { Text("Mantener") }
            },
        )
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
                            if (table.status == "occupied" && table.id !in selectedTableIds) return@forEach
                            val (twRaw, thRaw) = tableDim(table.places)
                            val tw = twRaw * scale; val th = thRaw * scale
                            val cx = table.position_x * scale + offsetX + tw / 2f
                            val cy = table.position_y * scale + offsetY + th / 2f
                            val hitR = maxOf(tw, th) / 2f * 1.5f
                            val dx = tap.x - cx; val dy = tap.y - cy
                            if (kotlin.math.sqrt(dx * dx + dy * dy) <= hitR) {
                                onTableClick(table.id)
                                return@detectTapGestures
                            }
                        }
                    }
                },
        ) {
            tables.forEach { table ->
                val cap = table.places
                val (twRaw, thRaw) = tableDim(cap)
                val tw = twRaw * scale; val th = thRaw * scale
                val isCircle = table.shape != "square" && table.shape != "rectangle"
                val isSelected = table.id in selectedTableIds
                val cx = table.position_x * scale + offsetX + tw / 2f
                val cy = table.position_y * scale + offsetY + th / 2f
                val colors = tableColors(table.status ?: "available", isSelected)
                drawTableFull(table.copy(capacity = cap), cx, cy, tw, th, isCircle, isSelected, colors[0], colors[1], colors[2], colors[3], textPaint, subPaint)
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

/**
 * QA O1 (#64): scrolls the focused field back into view once the keyboard has
 * resized the sheet, so the text being typed stays visible on small phones.
 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.keepVisibleWhenFocused(): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused, imeBottom) {
        if (focused) {
            delay(150)
            requester.bringIntoView()
        }
    }
    bringIntoViewRequester(requester).onFocusEvent { state ->
        focused = state.isFocused
        if (state.isFocused) scope.launch { requester.bringIntoView() }
    }
}
