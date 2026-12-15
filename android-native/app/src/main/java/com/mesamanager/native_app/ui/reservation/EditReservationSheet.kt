package com.mesamanager.native_app.ui.reservation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.*

// ---------------------------------------------------------------------------
// EditReservationSheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditReservationSheet(
    reservation: Reservation,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    viewModel: EditReservationViewModel = viewModel(),
) {
    val guestName    by viewModel.guestName.collectAsState()
    val guestPhone   by viewModel.guestPhone.collectAsState()
    val guestEmail   by viewModel.guestEmail.collectAsState()
    val partySize    by viewModel.partySize.collectAsState()
    val selectedDate by viewModel.selectedDate.collectAsState()
    val selectedTime by viewModel.selectedTime.collectAsState()
    val selectedRoomId  by viewModel.selectedRoomId.collectAsState()
    val selectedTableId by viewModel.selectedTableId.collectAsState()
    val notes        by viewModel.notes.collectAsState()
    val rooms        by viewModel.rooms.collectAsState()
    val tables       by viewModel.tables.collectAsState()
    val uiState      by viewModel.uiState.collectAsState()

    // Local UI state
    var showDatePicker     by remember { mutableStateOf(false) }
    var showTimePicker     by remember { mutableStateOf(false) }
    var showRoomDropdown   by remember { mutableStateOf(false) }
    var showTableDropdown  by remember { mutableStateOf(false) }
    var showDiscardDialog  by remember { mutableStateOf(false) }
    val snackbarHostState  = remember { SnackbarHostState() }

    // Prefill once
    LaunchedEffect(Unit) { viewModel.prefill(reservation) }

    // React to uiState
    LaunchedEffect(uiState) {
        when (uiState) {
            is EditReservationUiState.Success -> onSaved()
            is EditReservationUiState.Error -> {
                snackbarHostState.showSnackbar(
                    (uiState as EditReservationUiState.Error).message
                )
                viewModel.resetState()
            }
            else -> Unit
        }
    }

    val tablesForRoom = remember(selectedRoomId, tables) {
        viewModel.tablesForRoom()
    }
    val selectedRoom = rooms.find { it.id == selectedRoomId }
    val selectedTable = tablesForRoom.find { it.id == selectedTableId }
    val hasChanges = viewModel.hasChanges()

    // Intercept back / dismiss with unsaved changes
    fun tryDismiss() {
        if (viewModel.hasChanges()) showDiscardDialog = true else onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = { tryDismiss() },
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
                // ---- Header ----
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Editar reserva",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                    )
                    IconButton(onClick = { tryDismiss() }) {
                        Icon(Icons.Default.Close, contentDescription = "Cerrar")
                    }
                }

                Spacer(Modifier.height(16.dp))

                // ---- Fecha ----
                OutlinedTextField(
                    value = formatEditDateDisplay(selectedDate),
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

                // ---- Fila: comensales + hora + zona ----
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Stepper comensales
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
                            ) { Text("-", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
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
                            ) { Text("+", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                        }
                    }

                    // Hora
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

                    // Zona / salón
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
                                        viewModel.selectedTableId.value = null
                                        showRoomDropdown = false
                                    },
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                // ---- Selector de mesa ----
                if (tablesForRoom.isNotEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = selectedTable?.label ?: "Sin mesa asignada",
                            onValueChange = {},
                            label = { Text("Mesa") },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showTableDropdown = true },
                            readOnly = true,
                            enabled = false,
                            colors = OutlinedTextFieldDefaults.colors(
                                disabledTextColor = MaterialTheme.colorScheme.onSurface,
                                disabledBorderColor = MaterialTheme.colorScheme.outline,
                                disabledLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                        DropdownMenu(
                            expanded = showTableDropdown,
                            onDismissRequest = { showTableDropdown = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Sin mesa asignada") },
                                onClick = {
                                    viewModel.selectedTableId.value = null
                                    showTableDropdown = false
                                },
                            )
                            tablesForRoom.filter { it.status != "occupied" || it.id == reservation.table_id }
                                .forEach { table ->
                                    DropdownMenuItem(
                                        text = { Text("Mesa ${table.label} (${table.capacity} plazas)") },
                                        onClick = {
                                            viewModel.selectedTableId.value = table.id
                                            showTableDropdown = false
                                        },
                                    )
                                }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                // ---- Nombre ----
                OutlinedTextField(
                    value = guestName,
                    onValueChange = { viewModel.guestName.value = it },
                    label = { Text("Nombre del cliente *") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )

                Spacer(Modifier.height(8.dp))

                // ---- Teléfono ----
                OutlinedTextField(
                    value = guestPhone,
                    onValueChange = { viewModel.guestPhone.value = it },
                    label = { Text("Teléfono") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )

                Spacer(Modifier.height(8.dp))

                // ---- Email ----
                OutlinedTextField(
                    value = guestEmail,
                    onValueChange = { viewModel.guestEmail.value = it },
                    label = { Text("Email") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )

                Spacer(Modifier.height(8.dp))

                // ---- Notas ----
                OutlinedTextField(
                    value = notes,
                    onValueChange = { viewModel.notes.value = it },
                    label = { Text("Notas") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                )

                Spacer(Modifier.height(16.dp))

                // ---- Pie fijo: botón guardar ----
                Button(
                    onClick = { viewModel.save() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    enabled = hasChanges && uiState !is EditReservationUiState.Saving,
                    colors = ButtonDefaults.buttonColors(containerColor = Green800),
                ) {
                    if (uiState is EditReservationUiState.Saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("Guardar cambios", fontSize = 16.sp)
                    }
                }

                Spacer(Modifier.height(32.dp))
            }
        }
    }

    // ---- Date picker ----
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = try {
                LocalDate.parse(selectedDate).toEpochDay() * 86400000L
            } catch (_: Exception) { System.currentTimeMillis() },
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val date = java.time.Instant.ofEpochMilli(millis)
                            .atZone(java.time.ZoneOffset.UTC)
                            .toLocalDate().toString()
                        viewModel.selectedDate.value = date
                    }
                    showDatePicker = false
                }) { Text("Aceptar") }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) { Text("Cancelar") }
            },
        ) { DatePicker(state = datePickerState) }
    }

    // ---- Time picker ----
    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour   = try { selectedTime.split(":")[0].toInt() } catch (_: Exception) { 20 },
            initialMinute = try { selectedTime.split(":")[1].toInt() } catch (_: Exception) { 0 },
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
            text = { TimePicker(state = timePickerState) },
        )
    }

    // ---- Discard dialog ----
    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("¿Descartar cambios?") },
            text  = { Text("Tienes cambios sin guardar. ¿Deseas descartarlos y cerrar?") },
            confirmButton = {
                Button(
                    onClick = { showDiscardDialog = false; onDismiss() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444)),
                ) { Text("Descartar") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) { Text("Seguir editando") }
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Private helper
// ---------------------------------------------------------------------------

private fun formatEditDateDisplay(date: String): String = try {
    val d = LocalDate.parse(date)
    val formatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale("es"))
    d.format(formatter).replaceFirstChar { it.uppercase() }
} catch (_: Exception) { date }
