package es.makensi.hdyn.ui.activity

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import es.makensi.hdyn.ui.theme.Spacing

/** Bars over time, from zero. The whole column of a bar takes the tap, however short or thin the bar. */
@Composable
fun BarChart(values: List<Long?>, labels: List<String>, goal: Long?, picked: Int?, describe: @Composable (Int) -> String, onPick: (Int) -> Unit) {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val bar = MaterialTheme.colorScheme.primary
    val base = MaterialTheme.colorScheme.outline
    val line = MaterialTheme.colorScheme.onSurfaceVariant
    val pick by rememberUpdatedState(onPick)
    val best = values.indices.filter { values[it] != null }.maxByOrNull { values[it]!! }
    val spoken = (picked ?: best)?.let { describe(it) } ?: ""
    Canvas(
        Modifier.fillMaxWidth().height(Spacing.barsHeight).semantics { contentDescription = spoken }
            .pointerInput(values.size) { detectTapGestures { o -> pick((o.x / size.width * values.size).toInt().coerceIn(0, values.size - 1)) } },
    ) {
        val text = measurer.measure("0", style).size.height + 6.dp.toPx()
        val h = size.height - text
        val max = maxOf(values.maxOf { it ?: 0 }, goal ?: 0).coerceAtLeast(1)
        val col = size.width / values.size
        val w = (col - 2.dp.toPx()).coerceAtMost(28.dp.toPx())
        val r = CornerRadius(minOf(4.dp.toPx(), w / 2))
        values.forEachIndexed { i, v ->
            val x = i * col + (col - w) / 2
            if (v != null && v > 0) {
                val top = h - (h * v / max).coerceAtLeast(2.dp.toPx())
                val path = Path().apply { addRoundRect(RoundRect(Rect(x, top, x + w, h), topLeft = r, topRight = r)) }
                drawPath(path, if (picked == null || picked == i) bar else bar.copy(alpha = 0.4f))
            }
            val label = labels.getOrNull(i).orEmpty()
            if (label.isNotEmpty()) {
                val m = measurer.measure(label, style, maxLines = 1, softWrap = false)
                drawText(m, topLeft = Offset((i * col + (col - m.size.width) / 2).coerceIn(0f, (size.width - m.size.width).coerceAtLeast(0f)), h + 6.dp.toPx()))
            }
        }
        drawLine(base, Offset(0f, h), Offset(size.width, h), 1.dp.toPx())
        if (goal != null) {
            val y = h - h * goal / max
            drawLine(line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
        }
    }
}
