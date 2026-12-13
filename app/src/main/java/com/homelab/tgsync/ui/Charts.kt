package com.homelab.tgsync.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.core.Chart
import com.homelab.tgsync.core.Point
import com.homelab.tgsync.core.Series
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class HistoryRange(val label: String, val millis: Long, val timePattern: String) {
    HOUR("1 h", 3_600_000, "HH:mm"),
    SIX_HOURS("6 h", 6 * 3_600_000L, "HH:mm"),
    DAY("24 h", 24 * 3_600_000L, "HH:mm"),
    WEEK("7 d", 7 * 24 * 3_600_000L, "d MMM")
}

private const val SLOTS = 120
/** Readings further apart than this are not joined: something was not measured in between. */
private const val JOIN_MILLIS = 17 * 60_000L

class Line(val name: String, val points: List<Point>, val color: Color)

/**
 * A smoothed line graph over [range] ending at [now]. [top] fixes the upper bound of the scale;
 * without it the scale follows the data.
 */
@Composable
fun LineChart(
    title: String,
    lines: List<Line>,
    range: HistoryRange,
    now: Long,
    format: (Double) -> String,
    top: Double? = null
) {
    val charts = remember(lines.map { it.points }, range, now) {
        lines.map { Series.chart(it.points, now - range.millis, now, SLOTS) }
    }
    val highest = charts.mapNotNull { it.summary.max }.maxOrNull()
    val ceiling = top ?: ((highest ?: 1.0) * 1.15).coerceAtLeast(1.0)
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant

    Section(title) {
        if (highest == null) {
            Text("No readings in this period.", style = MaterialTheme.typography.bodySmall)
        } else {
            val timeFormat = SimpleDateFormat(range.timePattern, Locale.getDefault())
            Canvas(
                Modifier.fillMaxWidth().height(160.dp).semantics { contentDescription = "$title graph" }
            ) {
                val yLabels = listOf(ceiling, ceiling / 2, 0.0).map { measurer.measure(format(it), labelStyle) }
                val left = yLabels.maxOf { it.size.width } + 8.dp.toPx()
                val bottom = size.height - yLabels[0].size.height - 4.dp.toPx()
                val topPad = yLabels[0].size.height / 2f
                val width = size.width - left
                val height = bottom - topPad
                yLabels.forEachIndexed { i, text ->
                    val y = topPad + height * i / 2
                    drawLine(grid, Offset(left, y), Offset(size.width, y), 1.dp.toPx())
                    drawText(text, topLeft = Offset(0f, y - text.size.height / 2f))
                }
                listOf(0f, 0.5f, 1f).forEach { at ->
                    val label = measurer.measure(
                        timeFormat.format(Date(now - range.millis + (range.millis * at).toLong())), labelStyle
                    )
                    val x = (left + width * at - label.size.width * at)
                    drawText(label, topLeft = Offset(x, bottom + 4.dp.toPx()))
                }
                val joinSlots = maxOf(2, (JOIN_MILLIS * SLOTS / range.millis).toInt())
                charts.forEachIndexed { line, chart ->
                    drawSeries(chart, lines[line].color, ceiling, joinSlots) { slot, value ->
                        Offset(
                            left + width * (slot + 0.5f) / SLOTS,
                            (bottom - height * (value / ceiling).coerceIn(0.0, 1.0)).toFloat()
                        )
                    }
                }
            }
        }
        charts.forEachIndexed { index, chart ->
            val s = chart.summary
            fun show(value: Double?) = value?.let(format) ?: "—"
            Text(
                (if (lines.size > 1) "● ${lines[index].name}: " else "") +
                    "Now ${show(s.current)} · Min ${show(s.min)} · Max ${show(s.max)} · Avg ${show(s.average)}",
                color = if (lines.size > 1) lines[index].color else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSeries(
    chart: Chart,
    color: Color,
    ceiling: Double,
    joinSlots: Int,
    place: (Int, Double) -> Offset
) {
    val present = chart.slots.mapIndexedNotNull { slot, value -> value?.let { slot to place(slot, it) } }
    if (present.isEmpty() || ceiling <= 0) return
    val path = Path()
    present.forEachIndexed { i, (slot, point) ->
        val before = present.getOrNull(i - 1)
        if (before != null && slot - before.first <= joinSlots) {
            // Horizontal control points: smooth, and never overshooting a measured value.
            val middle = (before.second.x + point.x) / 2
            path.cubicTo(middle, before.second.y, middle, point.y, point.x, point.y)
        } else {
            path.moveTo(point.x, point.y)
        }
        val alone = (before == null || slot - before.first > 1) &&
            present.getOrNull(i + 1).let { it == null || it.first - slot > 1 }
        if (alone) drawCircle(color, 2.dp.toPx(), point)
    }
    drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
}
