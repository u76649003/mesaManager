package com.mesamanager.native_app.ui.reservation

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mesamanager.native_app.data.model.Reservation
import com.mesamanager.native_app.ui.theme.*

// ---------------------------------------------------------------------------
// PrepaymentSection
//
// Uso desde ReservationDetailSheet — reemplaza // EXTENSION_POINT: PrepaymentSection con:
//
//   PrepaymentSection(
//       reservation = reservation,
//       onRequestPrepayment = { amount -> viewModel.requestPrepayment(id, amount) },
//       onRegisterManualPayment = { amount, method -> viewModel.registerPayment(id, amount, method) },
//   )
// ---------------------------------------------------------------------------

@Composable
fun PrepaymentSection(
    reservation: Reservation,
    onRequestPrepayment: (amount: Int) -> Unit,
    onRegisterManualPayment: (amount: Int, method: String) -> Unit,
    webBaseUrl: String = "",
) {
    val context = LocalContext.current
    var showRequestSheet by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }

    val isPaid = reservation.payment_status == "prepayment_paid"
    val isPending = reservation.payment_status == "prepayment_pending"
    val hasAnticipo = reservation.is_prepayment && reservation.prepayment_amount > 0

    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Anticipo",
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )

        when {
            // ----------------------------------------------------------------
            // Estado 3: Anticipo cobrado
            // ----------------------------------------------------------------
            isPaid -> {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFDCFCE7)),
                    shape = RoundedCornerShape(10.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = Green800,
                            modifier = Modifier.size(24.dp),
                        )
                        Column {
                            Text(
                                "Anticipo cobrado",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = Green800,
                            )
                            Text(
                                "${reservation.prepayment_amount} €",
                                fontSize = 13.sp,
                                color = Green800,
                            )
                        }
                    }
                }
            }

            // ----------------------------------------------------------------
            // Estado 2: Anticipo pendiente de pago
            // ----------------------------------------------------------------
            isPending || (hasAnticipo && !isPaid) -> {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBEB)),
                    shape = RoundedCornerShape(10.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Schedule,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(24.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Pendiente de pago",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = Color(0xFF92400E),
                                )
                                Text(
                                    "${reservation.prepayment_amount} €",
                                    fontSize = 13.sp,
                                    color = Color(0xFF92400E),
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (webBaseUrl.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        val url = "$webBaseUrl/payment/${reservation.id}"
                                        val cm = context.getSystemService(ClipboardManager::class.java)
                                        cm?.setPrimaryClip(ClipData.newPlainText("payment_link", url))
                                        Toast.makeText(context, "Enlace copiado — compártelo con el cliente", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF92400E)),
                                    border = ButtonDefaults.outlinedButtonBorder,
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Enviar enlace", fontSize = 12.sp)
                                }
                            }
                            OutlinedButton(
                                onClick = { showManualDialog = true },
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF92400E)),
                                border = ButtonDefaults.outlinedButtonBorder,
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text("Registrar cobro", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // ----------------------------------------------------------------
            // Estado 1: Sin anticipo
            // ----------------------------------------------------------------
            else -> {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Stone100),
                    shape = RoundedCornerShape(10.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "Sin anticipo",
                            fontSize = 14.sp,
                            color = Stone500,
                        )
                        TextButton(
                            onClick = { showRequestSheet = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = Green800),
                        ) {
                            Text("Solicitar anticipo", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------------
    // PrepaymentRequestSheet — hoja para introducir importe y solicitar anticipo
    // ------------------------------------------------------------------------
    if (showRequestSheet) {
        PrepaymentRequestSheet(
            onDismiss = { showRequestSheet = false },
            onConfirm = { amount ->
                onRequestPrepayment(amount)
                showRequestSheet = false
            },
        )
    }

    // ------------------------------------------------------------------------
    // PrepaymentManualDialog — diálogo para registrar cobro manual
    // ------------------------------------------------------------------------
    if (showManualDialog) {
        PrepaymentManualDialog(
            defaultAmount = reservation.prepayment_amount,
            onDismiss = { showManualDialog = false },
            onConfirm = { amount, method ->
                onRegisterManualPayment(amount, method)
                showManualDialog = false
            },
        )
    }
}

// ---------------------------------------------------------------------------
// PrepaymentRequestSheet
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrepaymentRequestSheet(
    onDismiss: () -> Unit,
    onConfirm: (amount: Int) -> Unit,
) {
    var amountText by remember { mutableStateOf("") }
    val amountInt = amountText.toIntOrNull() ?: 0

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Stone50,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                "Solicitar anticipo",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
            )

            OutlinedTextField(
                value = amountText,
                onValueChange = { amountText = it.filter { c -> c.isDigit() } },
                label = { Text("Importe (€)") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                suffix = { Text("€") },
            )

            Button(
                onClick = { if (amountInt > 0) onConfirm(amountInt) },
                enabled = amountInt > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Green800),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("Confirmar solicitud", fontSize = 15.sp)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// PrepaymentManualDialog
// ---------------------------------------------------------------------------

@Composable
private fun PrepaymentManualDialog(
    defaultAmount: Int,
    onDismiss: () -> Unit,
    onConfirm: (amount: Int, method: String) -> Unit,
) {
    val paymentMethods = listOf("Efectivo", "Tarjeta", "Bizum")
    var amountText by remember { mutableStateOf(if (defaultAmount > 0) defaultAmount.toString() else "") }
    var selectedMethod by remember { mutableStateOf(paymentMethods[0]) }
    val amountInt = amountText.toIntOrNull() ?: 0

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Registrar cobro manual", fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it.filter { c -> c.isDigit() } },
                    label = { Text("Importe cobrado (€)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    suffix = { Text("€") },
                )

                Text(
                    "Medio de pago",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Stone500,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    paymentMethods.forEach { method ->
                        val isSelected = method == selectedMethod
                        FilterChip(
                            selected = isSelected,
                            onClick = { selectedMethod = method },
                            label = { Text(method, fontSize = 13.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Green800,
                                selectedLabelColor = Color.White,
                            ),
                            shape = RoundedCornerShape(8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { if (amountInt > 0) onConfirm(amountInt, selectedMethod) },
                enabled = amountInt > 0,
                colors = ButtonDefaults.buttonColors(containerColor = Green800),
            ) {
                Text("Registrar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
        containerColor = Stone50,
    )
}
