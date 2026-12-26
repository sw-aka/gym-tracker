package com.alldeploy.gymtracker.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alldeploy.gymtracker.core.ChartPoint
import com.alldeploy.gymtracker.core.Weights
import java.time.Duration
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A date along the bottom of a chart: where it sits (0 to 1) and what it says. */
private class Tick(val at: Float, val label: String)

/**
 * The dates to write under a chart from [from] to [to]: the first of each month when the span
 * is long enough to have some, otherwise the start, middle and end days. Never more than six.
 */
private fun ticks(from: OffsetDateTime, to: OffsetDateTime): List<Tick> {
    val span = Duration.between(from, to).seconds.toFloat()
    if (span <= 0f) return emptyList()
    fun pos(t: OffsetDateTime) = Duration.between(from, t).seconds / span
    val days = ChronoUnit.DAYS.between(from, to)
    if (days <= 45) {
        val day = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
        return listOf(0f, 0.5f, 1f).map { f -> Tick(f, from.plusSeconds((span * f).toLong()).format(day)) }
    }
    val months = generateSequence(from.withDayOfMonth(1).truncatedTo(ChronoUnit.DAYS).plusMonths(1)) { it.plusMonths(1) }
        .takeWhile { !it.isAfter(to) }
        .toList()
    val step = ((months.size + 5) / 6).coerceAtLeast(1)
    val format = DateTimeFormatter.ofPattern(if (days > 400) "MMM yy" else "MMM", Locale.UK)
    return months.filterIndexed { i, _ -> i % step == 0 }.map { Tick(pos(it), it.format(format)) }
}

/**
 * An exercise's weight over time: a gold line through one dot per visit, the best marked with a
 * bigger dot, dates underneath. With [showAxis] it also has grid lines and the highest and lowest
 * value written on the right.
 *
 * @param points what to draw, oldest first; a first point exactly at [start] is the value carried
 *   in from before the period and gets no dot.
 * @param start where the chart begins; null begins at the first point.
 */
@Composable
internal fun LineChart(
    points: List<ChartPoint>,
    start: OffsetDateTime?,
    now: OffsetDateTime,
    colors: ListColors,
    showAxis: Boolean,
    modifier: Modifier = Modifier,
) {
    if (points.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text("No logs in this period", style = TextStyle(fontFamily = Barlow, fontSize = 14.sp), color = colors.muted)
        }
        return
    }
    val measurer = rememberTextMeasurer()
    val scale = textScale()
    val labelStyle = TextStyle(fontFamily = Barlow, fontSize = 11.sp, color = colors.muted)
    Canvas(modifier.semantics { contentDescription = chartWords(points, start, now) }) {
        val from = start ?: points.first().at
        val to = if (now.isAfter(points.last().at)) now else points.last().at
        val span = Duration.between(from, to).seconds.toFloat()
        val labelsHeight = 18.dp.toPx() * scale
        val lowest = points.minOf { it.weight }
        val highest = points.maxOf { it.weight }
        val axis = if (showAxis) listOf(highest, lowest).distinct().map { it to measurer.measure(Weights.format(it), labelStyle) } else emptyList()
        // Wide enough for the longest value, which would otherwise run off the edge.
        val gutter = axis.maxOfOrNull { it.second.size.width + 10.dp.toPx() }?.coerceAtLeast(42.dp.toPx()) ?: 0f
        val pad = 6.dp.toPx()
        val w = size.width - gutter - pad * 2
        val h = size.height - labelsHeight - pad * 2
        val margin = ((highest - lowest) * 0.15).takeIf { it > 0.0 } ?: 1.0
        val lo = lowest - margin
        val hi = highest + margin
        fun x(t: OffsetDateTime) = pad + (if (span <= 0f) 0.5f else Duration.between(from, t).seconds / span) * w
        fun y(v: Double) = pad + (h - ((v - lo) / (hi - lo)).toFloat() * h)

        if (showAxis) {
            for (k in 0..2) {
                val gy = pad + h / 2 * k
                drawLine(colors.line, Offset(pad, gy), Offset(pad + w, gy), strokeWidth = 1.dp.toPx())
            }
            axis.forEach { (v, text) ->
                drawText(text, topLeft = Offset(pad + w + 8.dp.toPx(), y(v) - text.size.height / 2))
            }
        }

        val line = Path()
        points.forEachIndexed { i, p -> if (i == 0) line.moveTo(x(p.at), y(p.weight)) else line.lineTo(x(p.at), y(p.weight)) }
        // The last value holds until now.
        val endX = x(to)
        line.lineTo(endX, y(points.last().weight))
        val area = Path().apply {
            addPath(line)
            lineTo(endX, pad + h)
            lineTo(x(points.first().at), pad + h)
            close()
        }
        drawPath(area, colors.gold.copy(alpha = 0.08f))
        drawPath(line, colors.gold, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        points.forEachIndexed { i, p ->
            val carried = i == 0 && start != null && p.at == start
            if (!carried) drawCircle(colors.gold, radius = (if (p.isBest) 4.5.dp else 2.6.dp).toPx(), center = Offset(x(p.at), y(p.weight)))
        }

        var free = 0f
        ticks(from, to).forEach { tick ->
            val text = measurer.measure(tick.label, labelStyle)
            val tx = (pad + tick.at * w - text.size.width / 2).coerceIn(0f, (size.width - gutter - text.size.width).coerceAtLeast(0f))
            // With large text there may not be room for every date.
            if (tx < free) return@forEach
            free = tx + text.size.width + 4.dp.toPx()
            drawText(text, topLeft = Offset(tx, size.height - labelsHeight + 4.dp.toPx()))
        }
    }
}

/** A small trend line with no axes. One value draws flat; none draws nothing. */
@Composable
internal fun Sparkline(values: List<Double>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (values.isEmpty()) return@Canvas
        val pad = 2.dp.toPx()
        val lo = values.min()
        val hi = values.max()
        fun y(v: Double) = if (hi == lo) size.height / 2 else pad + (size.height - pad * 2) * (1f - ((v - lo) / (hi - lo)).toFloat())
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (values.size == 1) {
            drawLine(color, Offset(pad, y(values[0])), Offset(size.width - pad, y(values[0])), strokeWidth = stroke.width, cap = StrokeCap.Round)
            return@Canvas
        }
        val path = Path()
        values.forEachIndexed { i, v ->
            val px = pad + (size.width - pad * 2) * i / (values.size - 1)
            if (i == 0) path.moveTo(px, y(v)) else path.lineTo(px, y(v))
        }
        drawPath(path, color, style = Stroke(width = stroke.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
