package com.mesamanager.native_app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.EventNote
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mesamanager.native_app.BuildConfig
import com.mesamanager.native_app.ai.AssistantModel
import com.mesamanager.native_app.ai.ModelProvisioner
import com.mesamanager.native_app.ai.ModelState
import com.mesamanager.native_app.data.model.RoomSetting
import com.mesamanager.native_app.data.model.ShiftSetting
import com.mesamanager.native_app.data.model.TableTypeSetting
import com.mesamanager.native_app.data.model.TenantSettings
import com.mesamanager.native_app.ui.theme.Green50
import com.mesamanager.native_app.ui.theme.Green800
import com.mesamanager.native_app.ui.theme.Stone200
import com.mesamanager.native_app.ui.theme.Stone50
import com.mesamanager.native_app.ui.theme.Stone500
import com.mesamanager.native_app.ui.theme.Stone900

/** Space reserved at the bottom for the global assistant FAB (56dp + 2×16dp margins). */
private val FAB_CLEARANCE = 88.dp

private val SettingsSection.icon: ImageVector
    get() = when (this) {
        SettingsSection.SERVICIO -> Icons.Default.TableRestaurant
        SettingsSection.AGENDA -> Icons.Default.CalendarMonth
        SettingsSection.RESERVAS -> Icons.AutoMirrored.Filled.EventNote
        SettingsSection.PLANO -> Icons.Default.GridView
        SettingsSection.EQUIPO -> Icons.Default.Group
        SettingsSection.ASISTENTE -> Icons.Default.Mic
        SettingsSection.GENERAL -> Icons.Default.Settings
    }

/**
 * Ajustes tab (AND-006): master-detail on tablets (≥600dp), list → detail on phones.
 * [initialSection] opens a section directly (e.g. "asistente" from the voice assistant).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    initialSection: String? = null,
    onOpenEquipo: () -> Unit = {},
    vm: SettingsViewModel = viewModel(),
) {
    val isTablet = LocalConfiguration.current.screenWidthDp >= 600
    var selectedKey by rememberSaveable(initialSection) {
        mutableStateOf(initialSection ?: if (isTablet) SettingsSection.SERVICIO.key else null)
    }
    val selected = SettingsSection.fromKey(selectedKey)
        ?: if (isTablet) SettingsSection.AJUSTES.first() else null

    val settings by vm.settings.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    val error by vm.errorMessage.collectAsState()
    val info by vm.infoMessage.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(info) { info?.let { snackbar.showSnackbar(it); vm.infoMessage.value = null } }

    BackHandler(enabled = !isTablet && selected != null) { selectedKey = null }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (!isTablet && selected != null) selected.title else "Ajustes",
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                },
                navigationIcon = {
                    if (!isTablet && selected != null) {
                        IconButton(onClick = { selectedKey = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver a Ajustes", tint = Color.White)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
        // Lifted above the global assistant FAB (bottom-start, 56dp + 16dp margins).
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = FAB_CLEARANCE)) },
        containerColor = Stone50,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (isLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Green800)
            error?.let { ErrorBanner(it, onRetry = vm::load) }
            if (isTablet) {
                Row(Modifier.fillMaxSize()) {
                    SectionList(
                        selected = selected,
                        onSelect = { selectedKey = it.key },
                        modifier = Modifier.width(300.dp).fillMaxHeight().background(Color.White),
                    )
                    VerticalDivider(color = Stone200)
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        selected?.let { SectionDetail(it, settings, vm, onOpenEquipo) }
                    }
                }
            } else if (selected == null) {
                SectionList(selected = null, onSelect = { selectedKey = it.key }, modifier = Modifier.fillMaxSize())
            } else {
                SectionDetail(selected, settings, vm, onOpenEquipo)
            }
        }
    }
}

/**
 * Reservas and Plano bottom-bar tabs (AND-006): same content and permissions as the
 * web settings for those areas, shown as a full screen instead of inside Ajustes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTabScreen(section: SettingsSection, vm: SettingsViewModel = viewModel()) {
    val settings by vm.settings.collectAsState()
    val isLoading by vm.isLoading.collectAsState()
    val error by vm.errorMessage.collectAsState()
    val info by vm.infoMessage.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(info) { info?.let { snackbar.showSnackbar(it); vm.infoMessage.value = null } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(section.title, fontWeight = FontWeight.Bold, color = Color.White) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Green800),
            )
        },
        snackbarHost = { SnackbarHost(snackbar, Modifier.padding(bottom = FAB_CLEARANCE)) },
        containerColor = Stone50,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (isLoading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Green800)
            error?.let { ErrorBanner(it, onRetry = vm::load) }
            SectionDetail(section, settings, vm, onOpenEquipo = {})
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onRetry: () -> Unit) {
    Surface(color = Color(0xFFFEE2E2), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = Color(0xFF991B1B), fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reintentar") }
        }
    }
}

@Composable
private fun SectionList(selected: SettingsSection?, onSelect: (SettingsSection) -> Unit, modifier: Modifier) {
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = FAB_CLEARANCE)) {
        items(SettingsSection.AJUSTES) { section ->
            val isSelected = section == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .background(if (isSelected) Green50 else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(section) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(if (isSelected) Green800 else Stone50),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(section.icon, contentDescription = null, tint = if (isSelected) Color.White else Green800)
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(section.title, fontWeight = FontWeight.SemiBold, color = Stone900)
                    Text(section.subtitle, fontSize = 12.sp, color = Stone500)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Stone500)
            }
            HorizontalDivider(color = Stone200)
        }
    }
}

@Composable
private fun SectionDetail(
    section: SettingsSection,
    settings: TenantSettings?,
    vm: SettingsViewModel,
    onOpenEquipo: () -> Unit,
) {
    val canEdit = settings?.can_edit == true
    Column(
        // Bottom padding keeps the last row clear of the global assistant FAB.
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = FAB_CLEARANCE),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (settings != null && !canEdit && section in EDITABLE) {
            Text(
                "Solo el propietario o un encargado pueden modificar estos ajustes.",
                color = Stone500,
                fontSize = 13.sp,
            )
        }
        when (section) {
            SettingsSection.SERVICIO -> ServicioSection(settings, canEdit, vm)
            SettingsSection.AGENDA -> AgendaSection(canEdit, vm)
            SettingsSection.RESERVAS -> ReservasSection(settings, canEdit, vm)
            SettingsSection.PLANO -> PlanoSection(canEdit, vm)
            SettingsSection.EQUIPO -> EquipoSection(settings, vm.userEmail, onOpenEquipo)
            SettingsSection.ASISTENTE -> AsistenteSection(settings, canEdit, vm)
            SettingsSection.GENERAL -> GeneralSection(settings, vm)
        }
    }
}

private val EDITABLE = setOf(
    SettingsSection.SERVICIO, SettingsSection.AGENDA, SettingsSection.RESERVAS,
    SettingsSection.PLANO, SettingsSection.ASISTENTE,
)

// ── Building blocks ───────────────────────────────────────────────────────────

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Stone900)
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Stone500, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = Stone900, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StatusRow(label: String, configured: Boolean, detail: String? = null) {
    InfoRow(label, if (configured) detail ?: "Configurado" else "No configurado")
}

@Composable
private fun SaveButton(enabled: Boolean, saving: Boolean, label: String = "Guardar", onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled && !saving,
        colors = ButtonDefaults.buttonColors(containerColor = Green800),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        if (saving) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
        else Text(label)
    }
}

@Composable
private fun NumberField(label: String, value: String, enabled: Boolean, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.filter(Char::isDigit).take(4)) },
        label = { Text(label) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

// ── Servicio ──────────────────────────────────────────────────────────────────

@Composable
private fun ServicioSection(settings: TenantSettings?, canEdit: Boolean, vm: SettingsViewModel) {
    val saving by vm.isSaving.collectAsState()
    var grace by remember(settings) { mutableStateOf(settings?.grace_period_minutes?.toString().orEmpty()) }
    SettingsCard("Tiempo de cortesía para reservas") {
        NumberField("Minutos", grace, canEdit, Modifier.fillMaxWidth()) { grace = it }
        Text(
            "Tiempo de espera máximo antes de que una mesa reservada se libere automáticamente.",
            fontSize = 12.sp, color = Stone500,
        )
        val parsed = SettingsValidation.gracePeriod(grace)
        if (grace.isNotEmpty() && parsed == null) Text("Entre 0 y 240 minutos", color = Color(0xFFB91C1C), fontSize = 12.sp)
        SaveButton(canEdit && parsed != null, saving) { vm.saveTenant(gracePeriodMinutes = parsed) }
    }
}

// ── Agenda (turnos) ───────────────────────────────────────────────────────────

@Composable
private fun AgendaSection(canEdit: Boolean, vm: SettingsViewModel) {
    val shifts by vm.shifts.collectAsState()
    var editing by remember { mutableStateOf<ShiftSetting?>(null) }
    var creating by remember { mutableStateOf(false) }
    SettingsCard("Turnos de servicio") {
        if (shifts.isEmpty()) Text("No hay turnos configurados.", color = Stone500, fontSize = 13.sp)
        shifts.forEach { shift ->
            ListRow(
                title = shift.name + if (shift.is_active) "" else " (inactivo)",
                subtitle = "${SettingsValidation.shortTime(shift.start_time)}–${SettingsValidation.shortTime(shift.end_time)} · " +
                    SettingsValidation.daysLabel(shift.days_of_week),
                enabled = canEdit,
                editLabel = "Editar turno ${shift.name}",
                onEdit = { editing = shift },
            )
        }
        if (canEdit) AddButton("Añadir turno") { creating = true }
    }
    if (creating || editing != null) {
        ShiftDialog(editing, vm) { creating = false; editing = null }
    }
}

@Composable
private fun ShiftDialog(shift: ShiftSetting?, vm: SettingsViewModel, onDismiss: () -> Unit) {
    val saving by vm.isSaving.collectAsState()
    var name by remember { mutableStateOf(shift?.name.orEmpty()) }
    var start by remember { mutableStateOf(shift?.start_time?.let(SettingsValidation::shortTime) ?: "13:00") }
    var end by remember { mutableStateOf(shift?.end_time?.let(SettingsValidation::shortTime) ?: "16:30") }
    var days by remember { mutableStateOf(shift?.days_of_week?.toSet() ?: (1..7).toSet()) }
    var active by remember { mutableStateOf(shift?.is_active ?: true) }
    val error = SettingsValidation.shiftError(name, start, end, days)
    FormDialog(
        title = if (shift == null) "Nuevo turno" else "Editar turno",
        error = error,
        saving = saving,
        onDismiss = onDismiss,
        onSave = { vm.saveShift(shift?.id, name, start, end, days, active, onDismiss) },
    ) {
        OutlinedTextField(name, { name = it.take(40) }, label = { Text("Nombre del turno") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(start, { start = it.take(5) }, label = { Text("Inicio (HH:MM)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(end, { end = it.take(5) }, label = { Text("Fin (HH:MM)") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Text("Días de la semana", fontSize = 13.sp, color = Stone500)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsValidation.DAYS.forEach { (day, label) ->
                FilterChip(
                    selected = day in days,
                    onClick = { days = if (day in days) days - day else days + day },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Turno activo", modifier = Modifier.weight(1f))
            Switch(checked = active, onCheckedChange = { active = it })
        }
    }
}

// ── Reservas (anticipos, pagos, correo) ──────────────────────────────────────

@Composable
private fun ReservasSection(settings: TenantSettings?, canEdit: Boolean, vm: SettingsViewModel) {
    val saving by vm.isSaving.collectAsState()
    var phone by remember(settings) { mutableStateOf(settings?.bizum_phone.orEmpty()) }
    var holder by remember(settings) { mutableStateOf(settings?.bizum_name.orEmpty()) }
    SettingsCard("Bizum para anticipos") {
        OutlinedTextField(phone, { phone = it.take(20) }, label = { Text("Teléfono Bizum") }, enabled = canEdit, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(holder, { holder = it.take(80) }, label = { Text("Beneficiario") }, enabled = canEdit, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        SaveButton(canEdit, saving) { vm.saveTenant(bizumPhone = phone, bizumName = holder) }
    }
    SettingsCard("Pasarela de pagos y correo") {
        StatusRow("Stripe (prepago con tarjeta)", settings?.stripe_configured == true)
        StatusRow("Correo de confirmación (SMTP)", settings?.smtp_configured == true, settings?.google_email)
        Text(
            "Las claves de Stripe y la contraseña del correo se configuran desde la web por seguridad; " +
                "la app solo muestra si están activas.",
            fontSize = 12.sp, color = Stone500,
        )
    }
}

// ── Plano (salas y tipos de mesa) ────────────────────────────────────────────

@Composable
private fun PlanoSection(canEdit: Boolean, vm: SettingsViewModel) {
    val rooms by vm.rooms.collectAsState()
    val types by vm.tableTypes.collectAsState()
    var editingRoom by remember { mutableStateOf<RoomSetting?>(null) }
    var creatingRoom by remember { mutableStateOf(false) }
    var editingType by remember { mutableStateOf<TableTypeSetting?>(null) }
    var creatingType by remember { mutableStateOf(false) }
    var deletingType by remember { mutableStateOf<TableTypeSetting?>(null) }

    SettingsCard("Salas y espacios") {
        if (rooms.isEmpty()) Text("No hay salas.", color = Stone500, fontSize = 13.sp)
        rooms.forEach { room ->
            ListRow(
                title = room.name,
                subtitle = listOfNotNull(room.description, "${room.canvas_width}×${room.canvas_height} px").joinToString(" · "),
                enabled = canEdit,
                editLabel = "Editar sala ${room.name}",
                onEdit = { editingRoom = room },
            )
        }
        if (canEdit) AddButton("Añadir sala") { creatingRoom = true }
        Text("La imagen de fondo y el borrado de salas se gestionan desde la web.", fontSize = 12.sp, color = Stone500)
    }
    SettingsCard("Tipos de mesa") {
        if (types.isEmpty()) Text("No hay tipos de mesa.", color = Stone500, fontSize = 13.sp)
        types.forEach { type ->
            val shape = SettingsValidation.SHAPES.firstOrNull { it.first == type.shape }?.second ?: type.shape
            ListRow(
                title = type.name,
                subtitle = "$shape · ${type.capacity} pax · ${type.width}×${type.height} px",
                enabled = canEdit,
                editLabel = "Editar tipo ${type.name}",
                onEdit = { editingType = type },
                onDelete = { deletingType = type },
                deleteLabel = "Eliminar tipo ${type.name}",
            )
        }
        if (canEdit) AddButton("Añadir tipo de mesa") { creatingType = true }
    }

    if (creatingRoom || editingRoom != null) RoomDialog(editingRoom, vm) { creatingRoom = false; editingRoom = null }
    if (creatingType || editingType != null) TableTypeDialog(editingType, vm) { creatingType = false; editingType = null }
    deletingType?.let { type ->
        AlertDialog(
            onDismissRequest = { deletingType = null },
            title = { Text("Eliminar tipo de mesa") },
            text = { Text("Las mesas de tipo «${type.name}» se quedarán sin tipo asignado.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteTableType(type.id); deletingType = null }) { Text("Eliminar", color = Color(0xFFB91C1C)) }
            },
            dismissButton = { TextButton(onClick = { deletingType = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun RoomDialog(room: RoomSetting?, vm: SettingsViewModel, onDismiss: () -> Unit) {
    val saving by vm.isSaving.collectAsState()
    var name by remember { mutableStateOf(room?.name.orEmpty()) }
    var description by remember { mutableStateOf(room?.description.orEmpty()) }
    var width by remember { mutableStateOf((room?.canvas_width ?: 1000).toString()) }
    var height by remember { mutableStateOf((room?.canvas_height ?: 800).toString()) }
    var color by remember { mutableStateOf(room?.background_color ?: "#0f172a") }
    val error = SettingsValidation.roomError(name, width, height, color)
    FormDialog(
        title = if (room == null) "Nueva sala" else "Editar sala",
        error = error, saving = saving, onDismiss = onDismiss,
        onSave = { vm.saveRoom(room?.id, name, description, width.toInt(), height.toInt(), color, onDismiss) },
    ) {
        OutlinedTextField(name, { name = it.take(60) }, label = { Text("Nombre de la sala") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(description, { description = it.take(120) }, label = { Text("Descripción (opcional)") }, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Ancho plano (px)", width, true, Modifier.weight(1f)) { width = it }
            NumberField("Alto plano (px)", height, true, Modifier.weight(1f)) { height = it }
        }
        OutlinedTextField(color, { color = it.take(7) }, label = { Text("Color de fondo (#RRGGBB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun TableTypeDialog(type: TableTypeSetting?, vm: SettingsViewModel, onDismiss: () -> Unit) {
    val saving by vm.isSaving.collectAsState()
    var name by remember { mutableStateOf(type?.name.orEmpty()) }
    var shape by remember { mutableStateOf(type?.shape ?: "square") }
    var capacity by remember { mutableStateOf((type?.capacity ?: 4).toString()) }
    var width by remember { mutableStateOf((type?.width ?: 80).toString()) }
    var height by remember { mutableStateOf((type?.height ?: 80).toString()) }
    var color by remember { mutableStateOf(type?.color ?: "#3b82f6") }
    val error = SettingsValidation.tableTypeError(name, capacity, width, height, color)
    FormDialog(
        title = if (type == null) "Nuevo tipo de mesa" else "Editar tipo de mesa",
        error = error, saving = saving, onDismiss = onDismiss,
        onSave = { vm.saveTableType(type?.id, name, shape, capacity.toInt(), width.toInt(), height.toInt(), color, onDismiss) },
    ) {
        OutlinedTextField(name, { name = it.take(40) }, label = { Text("Nombre de la plantilla") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Forma", fontSize = 13.sp, color = Stone500)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsValidation.SHAPES.forEach { (key, label) ->
                FilterChip(selected = shape == key, onClick = { shape = key }, label = { Text(label, fontSize = 12.sp) },
                    modifier = Modifier.heightIn(min = 48.dp))
            }
        }
        NumberField("Capacidad (comensales)", capacity, true, Modifier.fillMaxWidth()) { capacity = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Ancho (px)", width, true, Modifier.weight(1f)) { width = it }
            NumberField("Alto (px)", height, true, Modifier.weight(1f)) { height = it }
        }
        OutlinedTextField(color, { color = it.take(7) }, label = { Text("Color (#RRGGBB)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}

// ── Equipo ────────────────────────────────────────────────────────────────────

@Composable
private fun EquipoSection(settings: TenantSettings?, email: String?, onOpenEquipo: () -> Unit) {
    SettingsCard("Tu cuenta") {
        InfoRow("Usuario", email ?: "—")
        InfoRow("Rol", when (settings?.role) {
            "owner" -> "Propietario"
            "manager" -> "Encargado"
            "waiter" -> "Camarero"
            else -> "—"
        })
    }
    SettingsCard("Camareros") {
        Text("Alta, edición y colores de los camareros.", fontSize = 13.sp, color = Stone500)
        OutlinedButton(onClick = onOpenEquipo, modifier = Modifier.heightIn(min = 48.dp)) { Text("Gestionar camareros") }
    }
}

// ── Asistente de voz ──────────────────────────────────────────────────────────

@Composable
private fun AsistenteSection(settings: TenantSettings?, canEdit: Boolean, vm: SettingsViewModel) {
    val saving by vm.isSaving.collectAsState()
    val modelState by ModelProvisioner.state.collectAsState()
    val loading by vm.isLoading.collectAsState()
    val error by vm.errorMessage.collectAsState()
    var name by remember(settings) { mutableStateOf(settings?.assistant_name.orEmpty()) }
    // Always visible (issue 24): on errors it keeps this session's last name or says why it is empty.
    SettingsCard("Nombre del asistente") {
        OutlinedTextField(name, { name = it.take(24) }, label = { Text("Nombre") }, enabled = canEdit, singleLine = true,
            placeholder = { Text(if (settings == null) "—" else "Ej. Mara") }, modifier = Modifier.fillMaxWidth())
        assistantNameNotice(settings != null, loading, error)?.let { notice ->
            Text(notice, fontSize = 12.sp, color = Color(0xFF92400E))
            if (settings == null && !loading) {
                OutlinedButton(onClick = vm::load, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reintentar") }
            }
        }
        if (settings != null) {
            Text("La frase de activación será «Ey ${name.ifBlank { "nombre" }}».", fontSize = 12.sp, color = Stone500)
            val parsed = SettingsValidation.assistantName(name)
            SaveButton(canEdit && parsed != null, saving) { vm.saveTenant(assistantName = parsed) }
        }
    }
    SettingsCard("Modelo en el dispositivo") {
        InfoRow("Modelo", AssistantModel.DISPLAY_NAME)
        InfoRow("Cuantización", AssistantModel.QUANTIZATION)
        InfoRow("Versión GGUF", (modelState as? ModelState.Ready)?.ggufVersion?.let { "v$it" } ?: "—")
        InfoRow("Tamaño", AssistantModel.formatSize())
        InfoRow("Estado", when (val s = modelState) {
            is ModelState.Ready -> "Archivo disponible · el modelo local intenta arrancar al pulsar el micrófono en Hablar"
            is ModelState.Preparing -> "Preparando… ${s.percent}%"
            is ModelState.NeedsConfirmation -> "Pendiente de confirmar descarga"
            is ModelState.Unavailable -> "No disponible"
            ModelState.Checking -> "Comprobando…"
        })
        (modelState as? ModelState.Ready)?.let { InfoRow("Origen", it.source.label) }
        (modelState as? ModelState.Unavailable)?.let { s ->
            Text(s.reason, fontSize = 12.sp, color = Color(0xFF92400E))
            if (s.canRetry) OutlinedButton(onClick = ModelProvisioner::retry, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reintentar") }
        }
    }
}

// ── Ajustes generales ─────────────────────────────────────────────────────────

@Composable
private fun GeneralSection(settings: TenantSettings?, vm: SettingsViewModel) {
    var confirmSignOut by remember { mutableStateOf(false) }
    SettingsCard("Restaurante") {
        InfoRow("Nombre", settings?.tenant_name ?: "—")
        StatusRow("IA online (Gemini)", settings?.gemini_configured == true)
    }
    SettingsCard("Aplicación") {
        InfoRow("Versión", BuildConfig.VERSION_NAME)
        OutlinedButton(
            onClick = { confirmSignOut = true },
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFB91C1C)),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Cerrar sesión")
        }
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Cerrar sesión") },
            text = { Text("¿Seguro que quieres salir de MesaManager en este dispositivo?") },
            confirmButton = { TextButton(onClick = { confirmSignOut = false; vm.signOut() }) { Text("Salir") } },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancelar") } },
        )
    }
}

// ── Shared list / dialog pieces ──────────────────────────────────────────────

@Composable
private fun ListRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    editLabel: String,
    onEdit: () -> Unit,
    onDelete: (() -> Unit)? = null,
    deleteLabel: String? = null,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = Stone900)
            Text(subtitle, fontSize = 12.sp, color = Stone500)
        }
        if (enabled) {
            IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, contentDescription = editLabel, tint = Green800) }
            if (onDelete != null) {
                IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, contentDescription = deleteLabel, tint = Color(0xFFB91C1C)) }
            }
        }
    }
    HorizontalDivider(color = Stone200)
}

@Composable
private fun AddButton(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label }) {
        Icon(Icons.Default.Add, contentDescription = null, tint = Green800)
        Spacer(Modifier.width(6.dp))
        Text(label, color = Green800)
    }
}

@Composable
private fun FormDialog(
    title: String,
    error: String?,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                content()
                error?.let { Text(it, color = Color(0xFFB91C1C), fontSize = 12.sp) }
            }
        },
        confirmButton = { SaveButton(error == null, saving, onClick = onSave) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
