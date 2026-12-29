package com.mesamanager.native_app.ui.agenda

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mesamanager.native_app.ui.parseIsoDate
import com.mesamanager.native_app.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val weekLabels = listOf("Lun", "Mar", "Mié", "Jue", "Vie", "Sáb", "Dom")
private val ClosedBg = Color(0xFFFEE2E2)
private val ClosedFg = Color(0xFFB91C1C)

/**
 * Month grid for the Agenda (issue #27, P3). [summaries] already carry the
 * salón/turno filters; tapping an open day opens it in the Día tab.
 * On wide screens (tablet) each cell also lists the first reservations.
 */
@Composable
fun MonthView(
    selectedDate: String,
    summaries: List<MonthDaySummary>,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onDaySelected: (MonthDaySummary) -> Unit,
) {
    val selected = parseIsoDate(selectedDate)
    val today = LocalDate.now()
    val monthTitle = selected?.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale("es")))
        ?.replaceFirstChar { it.uppercase() }
        .orEmpty()
    val inMonth = summaries.filter { it.inMonth }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onPrevMonth) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Mes anterior")
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(monthTitle, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Stone900)
                    Text(
                        "${inMonth.sumOf { it.count }} reservas · ${inMonth.sumOf { it.guests }} comensales",
                        fontSize = 12.sp,
                        color = Stone500,
                    )
                }
                IconButton(onClick = onNextMonth) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Mes siguiente")
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Stone100)
                    .padding(vertical = 6.dp),
            ) {
                weekLabels.forEach { label ->
                    Text(
                        label,
                        modifier = Modifier.weight(1f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Stone500,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }

            summaries.chunked(7).forEach { week ->
                Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    week.forEach { summary ->
                        MonthDayCell(
                            summary = summary,
                            isSelected = summary.date == selected,
                            isToday = summary.date == today,
                            wide = wide,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            onClick = { onDaySelected(summary) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(80.dp))
        }
    }
}

@Composable
private fun MonthDayCell(
    summary: MonthDaySummary,
    isSelected: Boolean,
    isToday: Boolean,
    wide: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val background = when {
        summary.closed -> ClosedBg.copy(alpha = if (summary.inMonth) 0.6f else 0.3f)
        !summary.inMonth -> Stone50
        else -> Color.White
    }
    val contentAlpha = if (summary.inMonth) 1f else 0.45f
    Column(
        modifier = modifier
            .heightIn(min = if (wide) 104.dp else 64.dp)
            .background(background)
            .border(0.5.dp, Stone200)
            .then(if (isSelected) Modifier.border(2.dp, Green800) else Modifier)
            .clickable(onClick = onClick)
            .padding(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .background(
                    when {
                        isToday && !summary.closed -> Green800
                        else -> Color.Transparent
                    },
                    RoundedCornerShape(50),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                summary.date.dayOfMonth.toString(),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = when {
                    isToday && !summary.closed -> Color.White
                    summary.closed -> ClosedFg
                    else -> Stone900
                }.copy(alpha = contentAlpha),
            )
        }
        Spacer(Modifier.height(2.dp))
        when {
            summary.closed -> Text(
                "Cerrado",
                fontSize = 9.sp,
                color = ClosedFg.copy(alpha = contentAlpha),
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            summary.count > 0 -> {
                Text(
                    "${summary.count} res",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Green800.copy(alpha = contentAlpha),
                    maxLines = 1,
                )
                Text(
                    "${summary.guests} pax",
                    fontSize = 9.sp,
                    color = Stone500.copy(alpha = contentAlpha),
                    maxLines = 1,
                )
                if (wide) {
                    summary.reservations.take(3).forEach { reservation ->
                        Text(
                            "${reservation.time.take(5)} ${reservation.guest_name}",
                            fontSize = 10.sp,
                            color = Stone900.copy(alpha = contentAlpha),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (summary.count > 3) {
                        Text("+${summary.count - 3} más", fontSize = 9.sp, color = Stone500)
                    }
                }
            }
        }
    }
}
