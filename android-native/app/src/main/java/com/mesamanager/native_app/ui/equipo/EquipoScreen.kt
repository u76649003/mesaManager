package com.mesamanager.native_app.ui.equipo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
    val isSaving by viewModel.isSaving.collectAsState()
    val infoMessage by viewModel.infoMessage.collectAsState()
    val role by viewModel.role.collectAsState()
    val roleError by viewModel.roleError.collectAsState()
    // Owner/manager manage waiters; other roles (or an unknown role) read only (issue #36).
    val canManage = canManageWaiters(role)
    val readOnlyNotice = waiterReadOnlyNotice(role, roleError)
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(infoMessage) {
        infoMessage?.let { snackbar.showSnackbar(it); viewModel.infoMessage.value = null }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text("Equipo", fontWeight = FontWeight.Bold, color = Color.White)
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (canManage) {
                FloatingActionButton(
                    onClick = { viewModel.showCreate() },
                    containerColor = Green800,
                    contentColor = Color.White,
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Añadir camarero")
                }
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
                if (!isLoading) readOnlyNotice?.let { WaiterReadOnlyBanner(it, onRetry = if (roleError) viewModel::load else null) }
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
                                        allWaiters.isEmpty() && canManage -> "Sin personal. Pulsa + para añadir"
                                        allWaiters.isEmpty() -> "Sin personal"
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
                                // Room below the last row so the FAB does not cover it.
                                contentPadding = PaddingValues(
                                    start = 12.dp,
                                    top = 12.dp,
                                    end = 12.dp,
                                    bottom = if (canManage) 88.dp else 12.dp,
                                ),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                items(waiters, key = { it.id }) { waiter ->
                                    WaiterCard(
                                        waiter = waiter,
                                        onEdit = if (canManage) {
                                            { viewModel.showEdit(waiter) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Errors of an open form are shown inside it; this covers loading.
            if (!showForm) errorMessage?.let { msg ->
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

    if (canManage && showForm) {
        WaiterFormSheet(
            waiter = editingWaiter,
            saving = isSaving,
            error = errorMessage,
            onDismiss = { viewModel.dismissForm() },
            onSave = { name, phone, email, color ->
                viewModel.save(name, phone, email, color)
            },
            onSetActive = editingWaiter?.let { w -> { active: Boolean -> viewModel.setActive(w, active) } },
            onDeletePermanently = editingWaiter?.takeIf { !it.is_active }?.let { w -> { viewModel.deletePermanently(w) } },
        )
    }
}

/** Read-only notice for roles that cannot manage waiters (issue #36). */
@Composable
private fun WaiterReadOnlyBanner(message: String, onRetry: (() -> Unit)?) {
    Surface(
        color = Color(0xFFFEF3C7),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.Info,
                contentDescription = null,
                tint = Color(0xFF92400E),
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                message,
                fontSize = 13.sp,
                color = Color(0xFF92400E),
                modifier = Modifier.weight(1f),
            )
            if (onRetry != null) {
                TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reintentar") }
            }
        }
    }
}

@Composable
private fun WaiterFilterRow(
    selected: WaiterFilter,
    counts: Map<WaiterFilter, Int>,
    onSelect: (WaiterFilter) -> Unit,
) {
    // Scrolls sideways instead of squeezing a chip into a tall column with large text (QA #65 F1).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        WaiterFilter.entries.forEach { option ->
            FilterChip(
                selected = option == selected,
                onClick = { onSelect(option) },
                label = { Text("${option.label} (${counts[option] ?: 0})", maxLines = 1, softWrap = false) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Green800,
                    selectedLabelColor = Color.White,
                ),
            )
        }
    }
}

@Composable
private fun WaiterCard(waiter: Waiter, onEdit: (() -> Unit)?) {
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

                if (onEdit != null) IconButton(
                    onClick = onEdit,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = "Editar ${waiter.name}",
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
    saving: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (name: String, phone: String?, email: String?, color: String) -> Unit,
    onSetActive: ((Boolean) -> Unit)?,
    onDeletePermanently: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(waiter?.name ?: "") }
    var phone by remember { mutableStateOf(waiter?.phone ?: "") }
    var email by remember { mutableStateOf(waiter?.email ?: "") }
    var selectedColor by remember { mutableStateOf(waiter?.color ?: presetColors.first()) }
    var confirm by remember { mutableStateOf<WaiterConfirm?>(null) }
    val scroll = rememberScrollState()
    // The confirmation buttons appear at the bottom of the sheet: scroll them into view.
    LaunchedEffect(confirm) {
        if (confirm != null) {
            withFrameNanos { }
            scroll.animateScrollTo(scroll.maxValue)
        }
    }

    val nameError = name.isBlank()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scroll)
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = when {
                    waiter == null -> "Nuevo camarero"
                    waiter.is_active -> "Editar camarero"
                    else -> "Editar camarero (inactivo)"
                },
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                color = Stone900,
            )

            // H8: errors (e.g. "No tienes permiso para gestionar el personal.") are shown
            // inside the sheet, at the top, never in a snackbar hidden behind it.
            error?.let {
                Surface(color = Color(0xFFFEE2E2), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        it,
                        color = Color(0xFF991B1B),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .padding(12.dp)
                            .semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
            }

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
                    enabled = !nameError && !saving,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Green800),
                ) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                    } else {
                        Text("Guardar")
                    }
                }
            }

            // Baja / reactivación / borrado definitivo (only when editing, issue #36).
            if (waiter != null && onSetActive != null) {
                when (val pending = confirm) {
                    null -> {
                        if (waiter.is_active) {
                            OutlinedButton(
                                onClick = { confirm = WaiterConfirm.DEACTIVATE },
                                enabled = !saving,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) { Text("Dar de baja", color = Color(0xFFB91C1C)) }
                        } else {
                            Button(
                                onClick = { onSetActive(true) },
                                enabled = !saving,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                            ) { Text("Reactivar") }
                            if (onDeletePermanently != null) {
                                TextButton(
                                    onClick = { confirm = WaiterConfirm.DELETE },
                                    enabled = !saving,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                ) { Text("Eliminar definitivamente", color = Color(0xFFB91C1C)) }
                            }
                        }
                    }
                    else -> {
                        Text(
                            if (pending == WaiterConfirm.DEACTIVATE)
                                "¿Dar de baja a ${waiter.name}? Sus reservas conservan el camarero, pero no se podrá asignar a mesas nuevas. Se puede reactivar."
                            else
                                "¿Eliminar a ${waiter.name} definitivamente? Las reservas que lo tienen asignado quedarán sin camarero. No se puede deshacer.",
                            color = Stone900,
                            fontSize = 13.sp,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        ) {
                            TextButton(onClick = { confirm = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("No", color = Stone500)
                            }
                            TextButton(
                                onClick = {
                                    confirm = null
                                    if (pending == WaiterConfirm.DEACTIVATE) onSetActive(false) else onDeletePermanently?.invoke()
                                },
                                enabled = !saving,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    if (pending == WaiterConfirm.DEACTIVATE) "Sí, dar de baja" else "Sí, eliminar",
                                    color = Color(0xFFB91C1C),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class WaiterConfirm { DEACTIVATE, DELETE }
