package com.mesamanager.native_app.ui.floor

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import com.mesamanager.native_app.data.model.Table
import kotlin.math.*

/** Table body dimensions (px, unscaled) */
fun tableDim(cap: Int): Pair<Float, Float> = when {
    cap <= 2 -> Pair(80f, 80f)
    cap <= 4 -> Pair(100f, 100f)
    cap <= 6 -> Pair(140f, 85f)
    cap <= 8 -> Pair(165f, 90f)
    else     -> Pair(185f, 96f)
}

data class ChairPos(val x: Float, val y: Float, val angle: Float)

fun buildChairs(
    capacity: Int, isCircle: Boolean,
    tw: Float, th: Float,
    ox: Float, oy: Float,
    gapEdge: Float, cw: Float, ch: Float,
): List<ChairPos> {
    val chairs = mutableListOf<ChairPos>()
    val cap = minOf(capacity, 10)
    if (isCircle) {
        val r = minOf(tw, th) / 2f + gapEdge + ch / 2f
        for (i in 0 until cap) {
            val deg = 360f / cap * i - 90f
            val rad = Math.toRadians(deg.toDouble())
            chairs += ChairPos(ox + r * cos(rad).toFloat(), oy + r * sin(rad).toFloat(), deg + 90f)
        }
    } else {
        val topCount    = if (cap <= 2) 1 else if (cap <= 6) ceil(cap / 2f).toInt() else ceil((cap - 2) / 2f).toInt()
        val bottomCount = if (cap <= 2) 1 else if (cap <= 6) cap - topCount else cap - topCount - 2
        val topY    = oy - th / 2f - gapEdge - ch / 2f
        val bottomY = oy + th / 2f + gapEdge + ch / 2f
        for (i in 0 until topCount)
            chairs += ChairPos(ox - tw / 2f + tw / (topCount + 1) * (i + 1), topY, 0f)
        for (i in 0 until bottomCount)
            chairs += ChairPos(ox - tw / 2f + tw / (bottomCount + 1) * (i + 1), bottomY, 180f)
        if (cap > 6) {
            chairs += ChairPos(ox - tw / 2f - gapEdge - ch / 2f, oy, -90f)
            chairs += ChairPos(ox + tw / 2f + gapEdge + ch / 2f, oy,  90f)
        }
    }
    return chairs
}

/**
 * Status → (tableFill, chairSeat, chairBack, chairStroke)
 * Selection does NOT change fill color — the dashed ring in drawTableFull signals selection.
 */
fun tableColors(status: String, isSelected: Boolean): Array<Color> = when {
    status == "occupied" -> arrayOf(Color(0xFFEF4444), Color(0xFFFCA5A5), Color(0xFFEF4444), Color(0xFFB91C1C))
    status == "reserved" -> arrayOf(Color(0xFFF59E0B), Color(0xFFFCD34D), Color(0xFFF59E0B), Color(0xFFB45309))
    status == "cleaning" -> arrayOf(Color(0xFF8B5CF6), Color(0xFFC4B5FD), Color(0xFF8B5CF6), Color(0xFF6D28D9))
    else                 -> arrayOf(Color(0xFF22C55E), Color(0xFFBBF7D0), Color(0xFF4ADE80), Color(0xFF16A34A))
}

/**
 * Draws a realistic overhead-view restaurant table:
 * shadow → chairs (seat + backrest) → table surface with border → label
 */
fun DrawScope.drawTableFull(
    table: Table,
    cx: Float, cy: Float,
    tw: Float, th: Float,
    isCircle: Boolean, isSelected: Boolean,
    bgColor: Color, chairSeat: Color, chairBack: Color, chairStroke: Color,
    textPaint: android.graphics.Paint,
    subPaint: android.graphics.Paint,
) {
    val cap = minOf(table.capacity ?: 2, 10)
    val radius = minOf(tw, th) / 2f

    // Chair proportions
    val cw      = if (isCircle) radius * 0.72f else tw * 0.26f
    val ch      = cw * 0.52f
    val seatH   = ch * 0.68f
    val backH   = ch * 0.28f
    val chairRx = ch * 0.35f
    val gapEdge = ch * 0.6f
    val strokeW = (tw * 0.028f).coerceIn(1.5f, 3.5f)

    // 0. Drop shadow (table)
    val shadowOff = strokeW * 1.2f
    val shadowColor = Color(0x28000000)
    if (isCircle) {
        drawCircle(color = shadowColor, radius = radius + 1f, center = Offset(cx + shadowOff, cy + shadowOff))
    } else {
        drawRoundRect(
            color = shadowColor,
            topLeft = Offset(cx - tw / 2f + shadowOff, cy - th / 2f + shadowOff),
            size = Size(tw, th),
            cornerRadius = CornerRadius(th * 0.18f),
        )
    }

    // 1. Chairs (seat + backrest, behind table)
    buildChairs(cap, isCircle, tw, th, cx, cy, gapEdge, cw, ch).forEach { c ->
        rotate(c.angle, Offset(c.x, c.y)) {
            // Seat (wider, inner part)
            val seatTop = Offset(c.x - cw / 2f, c.y - seatH / 2f + backH / 2f)
            drawRoundRect(color = chairSeat, topLeft = seatTop, size = Size(cw, seatH), cornerRadius = CornerRadius(chairRx))
            drawRoundRect(color = chairStroke, topLeft = seatTop, size = Size(cw, seatH), cornerRadius = CornerRadius(chairRx), style = Stroke(width = strokeW * 0.8f))

            // Backrest (narrower, outer part)
            val backW  = cw * 0.8f
            val backTop = Offset(c.x - backW / 2f, c.y - seatH / 2f + backH / 2f - seatH / 2f - backH * 0.3f)
            drawRoundRect(color = chairBack, topLeft = backTop, size = Size(backW, backH), cornerRadius = CornerRadius(chairRx * 0.6f))
            drawRoundRect(color = chairStroke, topLeft = backTop, size = Size(backW, backH), cornerRadius = CornerRadius(chairRx * 0.6f), style = Stroke(width = strokeW * 0.7f))
        }
    }

    // 2. Selection ring — dashed blue outline, translucent fill, preserves status color
    if (isSelected) {
        val rw = tw + 16f; val rh = th + 16f
        // Translucent fill
        drawRoundRect(
            color = Color(0x332563EB),
            topLeft = Offset(cx - rw / 2f, cy - rh / 2f),
            size = Size(rw, rh),
            cornerRadius = CornerRadius(if (isCircle) radius + 8f else 24f),
        )
        // Dashed border
        drawRoundRect(
            color = Color(0xFF2563EB),
            topLeft = Offset(cx - rw / 2f, cy - rh / 2f),
            size = Size(rw, rh),
            cornerRadius = CornerRadius(if (isCircle) radius + 8f else 24f),
            style = Stroke(width = 3.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 5f))),
        )
    }

    // 3. Table surface
    val tableBorder = bgColor.darken(0.25f)
    if (isCircle) {
        drawCircle(color = bgColor, radius = radius, center = Offset(cx, cy))
        drawCircle(color = tableBorder, radius = radius, center = Offset(cx, cy), style = Stroke(width = strokeW))
    } else {
        val rx = CornerRadius(th * 0.18f)
        drawRoundRect(color = bgColor, topLeft = Offset(cx - tw / 2f, cy - th / 2f), size = Size(tw, th), cornerRadius = rx)
        drawRoundRect(color = tableBorder, topLeft = Offset(cx - tw / 2f, cy - th / 2f), size = Size(tw, th), cornerRadius = rx, style = Stroke(width = strokeW))
    }

    // 4. Text
    textPaint.textSize = (th * 0.30f).coerceIn(10f, 22f)
    subPaint.textSize  = (th * 0.19f).coerceIn(8f, 14f)
    val nc = drawContext.canvas.nativeCanvas
    nc.drawText(table.label, cx, cy + textPaint.textSize / 3f, textPaint)
    if ((table.capacity ?: 0) > 0) {
        nc.drawText("${table.capacity}p", cx, cy + textPaint.textSize / 3f + subPaint.textSize * 1.0f, subPaint)
    }
}

private fun Color.darken(fraction: Float): Color = Color(
    red   = (red   * (1f - fraction)).coerceIn(0f, 1f),
    green = (green * (1f - fraction)).coerceIn(0f, 1f),
    blue  = (blue  * (1f - fraction)).coerceIn(0f, 1f),
    alpha = alpha,
)
