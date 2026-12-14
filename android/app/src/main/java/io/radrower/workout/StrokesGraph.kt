package io.radrower.workout

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.radrower.ui.theme.MainMetricFontFamily
import io.radrower.ui.theme.RadRowerTheme
import io.radrower.ui.theme.previewSafeFontFamily
import java.text.NumberFormat
import kotlin.math.ceil
import kotlin.math.roundToInt

internal const val STROKES_GRAPH_CURRENT_POSITION = 0.95f
internal const val STROKES_GRAPH_TIME_AXIS_SECONDS = 12f
internal const val STROKES_GRAPH_INITIAL_MAX_POWER_WATTS = 300f
private const val HALO_DURATION_MS = 600L

internal data class GraphStroke(
    val timeMillis: Long,
    val powerWatts: Float,
)

internal class StrokesGraphState(
    timeAxisSeconds: Float,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    internal val strokes: List<GraphStroke>
        field = mutableStateListOf<GraphStroke>()
    internal var peakPowerWatts by mutableFloatStateOf(0f)
        private set
    internal var averagePowerWatts by mutableStateOf<Float?>(null)
        private set
    private var lastStrokeTime: Long? = null
    private var retentionSeconds = validAxisLength(timeAxisSeconds)

    fun addStroke(
        powerWatts: Float,
        timeMillis: Long = clock(),
    ) {
        require(powerWatts.isFinite() && powerWatts >= 0f) {
            "Stroke power must be finite and non-negative"
        }
        val now = clock()
        val previousTime = lastStrokeTime
        require(timeMillis <= now && (previousTime == null || timeMillis >= previousTime)) {
            "Stroke timestamps must be ordered and not in the future"
        }
        strokes.add(GraphStroke(timeMillis, powerWatts))
        peakPowerWatts = maxOf(peakPowerWatts, powerWatts)
        lastStrokeTime = timeMillis
        discardExpired(now)
    }

    fun reset() {
        strokes.clear()
        peakPowerWatts = 0f
        averagePowerWatts = null
        lastStrokeTime = null
    }

    fun updateAveragePower(powerWatts: Float?) {
        require(powerWatts == null || (powerWatts.isFinite() && powerWatts >= 0f)) {
            "Average power must be finite and non-negative"
        }
        averagePowerWatts = powerWatts
        if (powerWatts != null) peakPowerWatts = maxOf(peakPowerWatts, powerWatts)
    }

    internal fun updateTimeAxis(
        timeAxisSeconds: Float,
        now: Long,
    ) {
        retentionSeconds = validAxisLength(timeAxisSeconds)
        discardExpired(now)
    }

    internal fun now(): Long = clock()

    private fun discardExpired(now: Long) {
        val windowMillis = retentionSeconds.toDouble() * 1_000.0
        while (strokes.isNotEmpty() &&
            now.toDouble() - strokes.first().timeMillis.toDouble() > windowMillis
        ) {
            strokes.removeAt(0)
        }
    }
}

@Composable
internal fun StrokesGraph(
    timeAxisSeconds: Float,
    initialMaxPowerWatts: Float,
    state: StrokesGraphState,
    modifier: Modifier = Modifier,
) {
    validAxisLength(timeAxisSeconds)
    validAxisLength(initialMaxPowerWatts)
    var now by remember(state) { mutableLongStateOf(state.now()) }
    val hasStrokes = state.strokes.isNotEmpty()
    val axisColor = MaterialTheme.colorScheme.onSurfaceVariant
    val averageLineColor = MaterialTheme.colorScheme.onSurface
    val barColor = MaterialTheme.colorScheme.primary
    val barGradientColors = listOf(barColor, MaterialTheme.colorScheme.tertiary)
    val labelStyle = MaterialTheme.typography.displayMedium.copy(fontFamily = previewSafeFontFamily(MainMetricFontFamily))
    val textMeasurer = rememberTextMeasurer()

    LaunchedEffect(state, timeAxisSeconds, hasStrokes) {
        do {
            now = state.now()
            state.updateTimeAxis(timeAxisSeconds, now)
            if (state.strokes.isEmpty()) break
            withFrameNanos { }
        } while (true)
    }

    Canvas(modifier.semantics { contentDescription = "Stroke power history" }) {
        val width = size.width
        val height = size.height
        val axisWidth = 1.dp.toPx()
        val barWidth = 4.dp.toPx()
        val gridColor = axisColor.copy(alpha = 0.5f)
        val maxPower = strokesGraphMaxPower(initialMaxPowerWatts, state.peakPowerWatts)
        val latest = state.strokes.lastOrNull()

        drawLine(axisColor, Offset(0f, height), Offset(width, height), axisWidth)
        clipRect(top = -7.dp.toPx(), bottom = height + 7.dp.toPx()) {
            strokesGraphGridLevels(maxPower, height).forEach { power ->
                val y = height * (1f - (power / maxPower).toFloat())
                drawLine(gridColor, Offset(0f, y), Offset(width, y), axisWidth)
            }
            strokesGraphTimeGridSeconds(timeAxisSeconds, width).forEach { seconds ->
                val x = strokesGraphX(seconds * 1_000.0, timeAxisSeconds, width)
                drawLine(gridColor, Offset(x, 0f), Offset(x, height), axisWidth)
            }

            state.averagePowerWatts?.let { average ->
                val y = height * (1f - (average / maxPower).toFloat())
                drawLine(
                    color = averageLineColor,
                    start = Offset(0f, y),
                    end = Offset(width, y),
                    strokeWidth = axisWidth,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())),
                )
                val label =
                    textMeasurer.measure(
                        formatStrokesGraphAverage(average),
                        style = labelStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(maxWidth = width.roundToInt().coerceAtLeast(0)),
                    )
                drawText(
                    label,
                    color = axisColor,
                    topLeft =
                        Offset(
                            0f,
                            strokesGraphAverageLabelY(y, height, label.size.height.toFloat()),
                        ),
                )
            }

            state.strokes.forEach { stroke ->
                val ageMillis = now.toDouble() - stroke.timeMillis.toDouble()
                val x = strokesGraphX(ageMillis, timeAxisSeconds, width)
                if (x in 0f..width) {
                    val top = height * (1f - (stroke.powerWatts / maxPower).toFloat())
                    val start = Offset(x, height)
                    val end = Offset(x, top)
                    if (stroke === latest) {
                        val alpha = strokesGraphHaloAlpha(ageMillis)
                        if (alpha > 0f) {
                            drawLine(
                                barColor.copy(alpha = alpha * 0.20f),
                                start,
                                end,
                                14.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                            drawLine(
                                barColor.copy(alpha = alpha * 0.38f),
                                start,
                                end,
                                9.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                    if (top < height) {
                        drawLine(
                            brush = Brush.verticalGradient(barGradientColors, startY = top, endY = height),
                            start = start,
                            end = end,
                            strokeWidth = barWidth,
                        )
                    } else {
                        drawLine(barColor, start, end, barWidth)
                    }
                }
            }
        }
    }
}

internal fun strokesGraphGridLevels(maxPower: Double, height: Float): Sequence<Double> {
    if (height <= 0f) return emptySequence()
    // Avoid drawing multiple indistinguishable lines per pixel at extreme power values.
    val step = 100.0 * maxOf(1.0, ceil(maxPower / (100.0 * height)))
    return generateSequence(step) { it + step }.takeWhile { it <= maxPower }
}

internal fun strokesGraphTimeGridSeconds(timeAxisSeconds: Float, width: Float): Sequence<Double> {
    val visibleSeconds = validAxisLength(timeAxisSeconds).toDouble() * STROKES_GRAPH_CURRENT_POSITION
    if (width <= 0f) return emptySequence()
    val step = maxOf(1.0, ceil(visibleSeconds / width))
    return generateSequence(step) { it + step }.takeWhile { it < visibleSeconds }
}

internal fun strokesGraphX(
    ageMillis: Double,
    timeAxisSeconds: Float,
    width: Float,
): Float = (width * (STROKES_GRAPH_CURRENT_POSITION - ageMillis / (validAxisLength(timeAxisSeconds) * 1_000.0))).toFloat()

internal fun strokesGraphMaxPower(
    initialMaxPowerWatts: Float,
    peakPowerWatts: Float,
): Double {
    validAxisLength(initialMaxPowerWatts)
    require(peakPowerWatts.isFinite() && peakPowerWatts >= 0f) {
        "Peak power must be finite and non-negative"
    }
    return if (peakPowerWatts > initialMaxPowerWatts) peakPowerWatts.toDouble() * 1.1 else initialMaxPowerWatts.toDouble()
}

internal fun strokesGraphHaloAlpha(ageMillis: Double): Float =
    when {
        ageMillis !in 0.0..<600.0 -> 0f
        ageMillis <= HALO_DURATION_MS / 2.0 -> (ageMillis / (HALO_DURATION_MS / 2.0)).toFloat()
        else -> ((HALO_DURATION_MS - ageMillis) / (HALO_DURATION_MS / 2.0)).toFloat()
    }

internal fun strokesGraphAverageLabelY(
    lineY: Float,
    height: Float,
    labelHeight: Float,
): Float {
    val desired = if (lineY >= height - lineY) lineY - labelHeight else lineY
    return desired.coerceIn(0f, (height - labelHeight).coerceAtLeast(0f))
}

internal fun formatStrokesGraphAverage(value: Float): String = NumberFormat.getIntegerInstance().format(value)

private fun validAxisLength(value: Float): Float {
    require(value.isFinite() && value > 0f) { "Axis length must be finite and positive" }
    return value
}

@Composable
internal fun rememberStrokesGraphPreviewState(): StrokesGraphState =
    remember {
        val now = SystemClock.elapsedRealtime()
        StrokesGraphState(timeAxisSeconds = STROKES_GRAPH_TIME_AXIS_SECONDS).apply {
            addStroke(230f, now - 6_000)
            addStroke(310f, now - 4_500)
            addStroke(550f, now - 3_000)
            addStroke(280f, now - 1_500)
            addStroke(370f, now)
            updateAveragePower(340f)
        }
    }

@Preview(name = "Strokes graph - light")
@Preview(name = "Strokes graph - dark", uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
internal fun StrokesGraphPreview() {
    val state = rememberStrokesGraphPreviewState()
    RadRowerTheme {
        StrokesGraph(
            timeAxisSeconds = 12f,
            initialMaxPowerWatts = 500f,
            state = state,
            modifier = Modifier.size(width = 320.dp, height = 180.dp),
        )
    }
}
