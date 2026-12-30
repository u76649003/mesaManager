package com.mesamanager.native_app.ui.reservation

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.data.model.Table
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Texto de las mesas elegidas; las que no están en el catálogo se nombran igualmente. */
internal fun editTablesLabel(ids: List<String>?, catalog: List<Table>?): String = when {
    ids == null -> "Mesas actuales (no se han podido cargar; se conservan)"
    ids.isEmpty() -> "Sin mesa asignada"
    else -> {
        val labels = ids.map { id -> catalog?.find { it.id == id }?.label ?: "(mesa no disponible)" }
        val seats = ids.mapNotNull { id -> catalog?.find { it.id == id }?.places }
        val prefix = if (ids.size == 1) "Mesa " else "Mesas "
        prefix + labels.joinToString(" + ") + if (seats.size == ids.size) " · ${seats.sum()} plazas" else ""
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditReservationSheet(
    reservation: Reservation,
    groupMembers: Map<String, List<String>>?,
    onDismiss: () -> Unit,
    onSaved: (Reservation) -> Unit,
    viewModel: EditReservationViewModel = viewModel(key = "edit-reservation-${reservation.id}"),
) {
    LaunchedEffect(reservation.id) { viewModel.start(reservation, groupMembers) }
    val close = {
        viewModel.close()
        onDismiss()
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val form by viewModel.form.collectAsState()
    val rooms by viewModel.rooms.collectAsState()
    val tables by viewModel.tables.collectAsState()
    val catalogError by viewModel.catalogError.collectAsState()
    val selectedRoomId by viewModel.selectedRoomId.collectAsState()
    val uiState by viewModel.uiState.collectAsState()
    val saveError by viewModel.saveError.collectAsState()

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var showRoomDropdown by remember { mutableStateOf(false) }

    LaunchedEffect(uiState) {
        (uiState as? EditUiState.Saved)?.let {
            android.widget.Toast.makeText(context, "Reserva actualizada", android.widget.Toast.LENGTH_SHORT).show()
            viewModel.close()
            onSaved(it.reservation)
        }
    }

    val f = form ?: return
    val saving = uiState is EditUiState.Saving
    // Se lee `tables` aquí para recalcularlo cuando llega el catálogo (si no, se queda en false).
    val canEditTables = tables != null && viewModel.canEditTables()
    val blocked = editBlockedReason(f)

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Stone50,
    ) {
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp),
        ) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Editar reserva", fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    IconButton(onClick = close) { Icon(Icons.Default.Close, contentDescription = "Cerrar") }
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
                            TextButton(onClick = { viewModel.loadCatalog() }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("Reintentar")
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = f.guestName,
                    onValueChange = { v -> viewModel.edit { it.copy(guestName = v) } },
                    label = { Text("Nombre del cliente *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("edit_guest_name"),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = formatEditDate(f.date),
                    onValueChange = {},
                    label = { Text("Fecha") },
                    readOnly = true,
                    enabled = false,
                    modifier = Modifier.fillMaxWidth().clickable { showDatePicker = true },
                    colors = OutlinedTextFieldDefaults.colors(
                        disabledTextColor = MaterialTheme.colorScheme.onSurface,
                        disabledBorderColor = MaterialTheme.colorScheme.outline,
                        disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                )
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Personas", fontSize = 12.sp, color = Stone500)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { viewModel.edit { it.copy(partySize = (it.partySize - 1).coerceAtLeast(1)) } },
                                modifier = Modifier.size(40.dp),
                            ) { Text("−", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                            Text(
                                "${f.partySize}",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(32.dp),
                                textAlign = TextAlign.Center,
                            )
                            IconButton(
                                onClick = { viewModel.edit { it.copy(partySize = it.partySize + 1) } },
                                modifier = Modifier.size(40.dp),
                            ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                    OutlinedButton(
                        onClick = { showTimePicker = true },
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                    ) { Text(f.time.take(5).ifEmpty { "Elegir hora" }) }
                }

                Spacer(Modifier.height(8.dp))
                Text("Duración", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (listOf(60, 90, 120, 180) + f.durationMinutes).distinct().sorted().forEach { minutes ->
                        FilterChip(
                            selected = f.durationMinutes == minutes,
                            onClick = { viewModel.edit { it.copy(durationMinutes = minutes) } },
                            label = { Text(if (minutes % 60 == 0) "${minutes / 60} h" else "${minutes / 60} h ${minutes % 60}") },
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("Mesas", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                Text(
                    editTablesLabel(f.tableIds, tables),
                    fontSize = 13.sp,
                    color = Stone500,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                when {
                    reservation.status !in TABLE_EDITABLE_STATUSES -> Text(
                        "La reserva ya está sentada: sus mesas no se cambian desde aquí.",
                        fontSize = 12.sp, color = Stone500,
                    )
                    viewModel.originalTables is OriginalTables.Unknown -> Text(
                        "No se han podido leer las mesas de esta reserva. Se conservan al guardar; recarga la agenda para cambiarlas.",
                        fontSize = 12.sp, color = Stone500,
                    )
                    canEditTables -> {
                        val catalog = tables.orEmpty()
                        val roomTables = catalog.filter { it.room_id == selectedRoomId }
                        val room = rooms.find { it.id == selectedRoomId }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box {
                                TextButton(onClick = { showRoomDropdown = true }) { Text(room?.name ?: "Elegir zona") }
                                DropdownMenu(expanded = showRoomDropdown, onDismissRequest = { showRoomDropdown = false }) {
                                    rooms.forEach { r ->
                                        DropdownMenuItem(text = { Text(r.name) }, onClick = {
                                            viewModel.selectRoom(r.id)
                                            showRoomDropdown = false
                                        })
                                    }
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (!f.tableIds.isNullOrEmpty()) {
                                TextButton(onClick = { viewModel.clearTables() }) { Text("Quitar mesas", color = Color(0xFFB91C1C)) }
                            }
                        }
                        if (roomTables.isNotEmpty()) {
                            CompactFloorCanvas(
                                tables = roomTables,
                                selectedTableIds = f.tableIds.orEmpty(),
                                canvasWidth = room?.canvas_width ?: 1200f,
                                canvasHeight = room?.canvas_height ?: 800f,
                                onTableClick = { viewModel.toggleTable(it) },
                                modifier = Modifier.fillMaxWidth().height(230.dp),
                            )
                        } else {
                            Text("Sin mesas en este salón", color = Stone500, fontSize = 13.sp)
                        }
                        Text(
                            "La disponibilidad se comprueba al guardar.",
                            fontSize = 12.sp, color = Stone500,
                        )
                    }
                    else -> Text(
                        "Las mesas actuales se conservan. Para cambiarlas, reintenta cargar las mesas.",
                        fontSize = 12.sp, color = Stone500,
                    )
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = f.guestPhone,
                    onValueChange = { v -> viewModel.edit { it.copy(guestPhone = v) } },
                    label = { Text("Teléfono") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = f.guestEmail,
                    onValueChange = { v -> viewModel.edit { it.copy(guestEmail = v) } },
                    label = { Text("Correo") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = f.notes,
                    onValueChange = { v -> viewModel.edit { it.copy(notes = v) } },
                    label = { Text("Notas") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
            }

            HorizontalDivider(color = Stone200)
            (saveError ?: blocked)?.let { reason ->
                Text(
                    reason,
                    fontSize = 12.sp,
                    color = if (saveError != null) Color(0xFFB91C1C) else Stone500,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("edit_message"),
                )
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    focusManager.clearFocus()
                    keyboard?.hide()
                    viewModel.save()
                },
                enabled = !saving && blocked == null,
                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("edit_save"),
            ) {
                if (saving) {
                    CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                } else {
                    Text("Guardar cambios", fontSize = 16.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    (uiState as? EditUiState.Conflict)?.let { conflict ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissConflict() },
            title = { Text("La reserva ha cambiado") },
            text = {
                Text(
                    conflict.message + " Puedes cargar los datos actuales (se pierde lo que has escrito) " +
                        "o guardar tus cambios encima de los suyos."
                )
            },
            confirmButton = { TextButton(onClick = { viewModel.useLatest() }) { Text("Cargar datos actuales") } },
            dismissButton = { TextButton(onClick = { viewModel.save(force = true) }) { Text("Guardar los míos") } },
        )
    }

    if (showDatePicker) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = runCatching { LocalDate.parse(f.date).toEpochDay() * 86400000L }
                .getOrDefault(System.currentTimeMillis()),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { millis ->
                        val date = java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()
                        viewModel.edit { it.copy(date = date) }
                    }
                    showDatePicker = false
                }) { Text("Aceptar") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Cancelar") } },
        ) { DatePicker(state = state) }
    }

    if (showTimePicker) {
        val state = rememberTimePickerState(
            initialHour = f.time.split(":").getOrNull(0)?.toIntOrNull() ?: 20,
            initialMinute = f.time.split(":").getOrNull(1)?.toIntOrNull() ?: 0,
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    val time = "${state.hour.toString().padStart(2, '0')}:${state.minute.toString().padStart(2, '0')}"
                    viewModel.edit { it.copy(time = time) }
                    showTimePicker = false
                }) { Text("Aceptar") }
            },
            dismissButton = { TextButton(onClick = { showTimePicker = false }) { Text("Cancelar") } },
            text = { TimePicker(state = state) },
        )
    }
}

private fun formatEditDate(date: String): String = try {
    LocalDate.parse(date).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale("es")))
        .replaceFirstChar { it.uppercase() }
} catch (e: Exception) {
    date
}
