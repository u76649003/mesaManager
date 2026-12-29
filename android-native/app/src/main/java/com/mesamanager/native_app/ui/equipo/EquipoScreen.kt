package com.mesamanager.native_app.ui.equipo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Group
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.data.model.Waiter
import com.mesamanager.native_app.ui.theme.*

private val presetColors = listOf(
    "#EF4444",
    "#F59E0B",
    "#22C55E",
    "#3B82F6",
    "#8B5CF6",
    "#EC4899",
    "#14B8A6",
    "#6B7280",
)

private fun parseColor(hex: String): Color = try {
    val cleaned = hex.trimStart('#')
    val long = cleaned.toLong(16)
    val (r, g, b) = Triple(
        ((long shr 16) and 0xFF).toInt(),
        ((long shr 8) and 0xFF).toInt(),
        (long and 0xFF).toInt(),
    )
    Color(r, g, b)
} catch (e: Exception) {
    Color(0xFF6B7280)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EquipoScreen(viewModel: EquipoViewModel = viewModel()) {
    val allWaiters by viewModel.waiters.collectAsState()
    val filter by viewModel.filter.collectAsState()
    // Active/inactive filter on is_active (issue #27, P3).
    val waiters = remember(allWaiters, filter) { allWaiters.filterBy(filter) }
    val isLoading by viewModel.isLoading.collectAsState()
    val errorMessage by viewModel.errorMessage.collectAsState()
    val showForm by viewModel.showForm.collectAsState()
    val editingWaiter by viewModel.editingWaiter.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("Equipo", fontWeight = FontWeight.Bold, color = Color.White)
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { viewModel.showCreate() },
                containerColor = Green800,
                contentColor = Color.White,
            ) {
                Icon(Icons.Default.Add, contentDescription = "Añadir persona")
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(Stone50),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                WaiterFilterRow(
                    selected = filter,
                    counts = WaiterFilter.entries.associateWith { allWaiters.countBy(it) },
                    onSelect = { viewModel.selectFilter(it) },
                )
                Box(modifier = Modifier.fillMaxSize()) {
                    when {
                        isLoading -> {
                            CircularProgressIndicator(
                                modifier = Modifier.align(Alignment.Center),
                                color = Green800,
                            )
                        }
                        waiters.isEmpty() -> {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    Icons.Default.Group,
                                    contentDescription = null,
                                    modifier = Modifier.size(56.dp),
                                    tint = Stone200,
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    when {
                                        allWaiters.isEmpty() -> "Sin personal. Pulsa + para añadir"
                                        filter == WaiterFilter.INACTIVE -> "No hay personal inactivo"
                                        else -> "No hay personal activo"
                                    },
                                    color = Stone500,
                                    fontSize = 15.sp,
                                )
                            }
                        }
                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 160.dp),
                                contentPadding = PaddingValues(12.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(waiters, key = { it.id }) { waiter ->
                                    WaiterCard(
                                        waiter = waiter,
                                        onEdit = { viewModel.showEdit(waiter) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            errorMessage?.let { msg ->
                Snackbar(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp),
                ) {
                    Text(msg)
                }
            }
        }
    }

    if (showForm) {
        WaiterFormSheet(
            waiter = editingWaiter,
            onDismiss = { viewModel.dismissForm() },
            onSave = { name, phone, email, color ->
                viewModel.save(name, phone, email, color)
            },
            onDelete = editingWaiter?.takeIf { it.is_active }?.let { w -> { viewModel.delete(w.id) } },
            onReactivate = editingWaiter?.takeIf { !it.is_active }?.let { w -> { viewModel.reactivate(w.id) } },
            errorMessage = errorMessage,
        )
    }
}

@Composable
private fun WaiterFilterRow(
    selected: WaiterFilter,
    counts: Map<WaiterFilter, Int>,
    onSelect: (WaiterFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WaiterFilter.entries.forEach { option ->
            FilterChip(
                selected = option == selected,
                onClick = { onSelect(option) },
                label = { Text("${option.label} (${counts[option] ?: 0})") },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Green800,
                    selectedLabelColor = Color.White,
                ),
            )
        }
    }
}

@Composable
private fun WaiterCard(waiter: Waiter, onEdit: () -> Unit) {
    // Inactive waiters are greyed out and labelled (issue #27, P3).
    val dotColor = if (waiter.is_active) parseColor(waiter.color) else Stone500
    val initial = waiter.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (waiter.is_active) Color.White else Stone100,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                // Avatar circle with initial
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(dotColor.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = initial,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = dotColor,
                    )
                }

                if (!waiter.is_active) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Stone200,
                    ) {
                        Text(
                            "Inactivo",
                            fontSize = 11.sp,
                            color = Stone900,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }

                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = "Editar",
                        tint = Stone500,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = waiter.name,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = if (waiter.is_active) Stone900 else Stone500,
            )

            waiter.phone?.let {
                Text(text = it, fontSize = 12.sp, color = Stone500)
            }
            waiter.email?.let {
                Text(
                    text = it,
                    fontSize = 12.sp,
                    color = Stone500,
                    maxLines = 1,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WaiterFormSheet(
    waiter: Waiter?,
    onDismiss: () -> Unit,
    onSave: (name: String, phone: String?, email: String?, color: String) -> Unit,
    onDelete: (() -> Unit)?,
    onReactivate: (() -> Unit)? = null,
    errorMessage: String? = null,
) {
    var name by remember { mutableStateOf(waiter?.name ?: "") }
    var phone by remember { mutableStateOf(waiter?.phone ?: "") }
    var email by remember { mutableStateOf(waiter?.email ?: "") }
    var selectedColor by remember { mutableStateOf(waiter?.color ?: presetColors.first()) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val nameError = name.isBlank()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = if (waiter == null) "Nueva persona" else "Editar persona",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = Stone900,
            )

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Nombre *") },
                isError = nameError && name.isNotEmpty().not(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Green800,
                    focusedLabelColor = Green800,
                    cursorColor = Green800,
                ),
            )

            OutlinedTextField(
                value = phone,
                onValueChange = { phone = it },
                label = { Text("Teléfono (opcional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Green800,
                    focusedLabelColor = Green800,
                    cursorColor = Green800,
                ),
            )

            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("Email (opcional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Green800,
                    focusedLabelColor = Green800,
                    cursorColor = Green800,
                ),
            )

            // Color picker
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Color", fontSize = 13.sp, color = Stone500, fontWeight = FontWeight.Medium)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    presetColors.forEach { hex ->
                        val color = parseColor(hex)
                        val isSelected = hex == selectedColor
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(color)
                                .then(
                                    if (isSelected) Modifier.border(3.dp, Stone900, CircleShape)
                                    else Modifier.border(1.dp, Stone200, CircleShape)
                                )
                                .clickable { selectedColor = hex },
                        )
                    }
                }
            }

            // The screen snackbar sits behind the sheet, so show failures here too.
            errorMessage?.let { msg ->
                Text(msg, color = Color(0xFFB91C1C), fontSize = 13.sp)
            }

            // Save / Cancel row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Stone500),
                ) {
                    Text("Cancelar")
                }
                Button(
                    onClick = {
                        if (!nameError) {
                            onSave(
                                name.trim(),
                                phone.trim().takeIf { it.isNotBlank() },
                                email.trim().takeIf { it.isNotBlank() },
                                selectedColor,
                            )
                        }
                    },
                    enabled = !nameError,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Green800),
                ) {
                    Text("Guardar")
                }
            }

            // Inactive waiter: offer reactivation instead of "dar de baja".
            if (onReactivate != null) {
                Text(
                    "Esta persona está inactiva: no aparece al asignar mesas.",
                    color = Stone500,
                    fontSize = 13.sp,
                )
                OutlinedButton(
                    onClick = onReactivate,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Green800),
                ) {
                    Text("Reactivar")
                }
            }

            // Soft delete (is_active = false), only for active waiters.
            if (onDelete != null) {
                if (showDeleteConfirm) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "¿Dar de baja? Quedará inactiva.",
                            color = Stone500,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { showDeleteConfirm = false }) {
                            Text("No", color = Stone500)
                        }
                        TextButton(onClick = onDelete) {
                            Text("Sí, dar de baja", color = Color(0xFFEF4444))
                        }
                    }
                } else {
                    TextButton(
                        onClick = { showDeleteConfirm = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Dar de baja", color = Color(0xFFEF4444))
                    }
                }
            }
        }
    }
}
