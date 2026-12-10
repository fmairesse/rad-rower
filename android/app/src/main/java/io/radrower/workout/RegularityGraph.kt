package io.radrower.workout

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.radrower.ui.theme.RadRowerTheme
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun RegularityGraph(
    value: Offset?,
    labelX: String,
    labelY: String,
    modifier: Modifier = Modifier,
) {
    val target = value?.let(::clampRegularityGraphValue)
    val position = remember(value != null) { Animatable(target ?: Offset.Zero, Offset.VectorConverter) }
    val animationTiming = remember { RegularityGraphAnimationTiming() }
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelMedium
    val axisColor = MaterialTheme.colorScheme.onSurface
    val pointColor = MaterialTheme.colorScheme.primary

    LaunchedEffect(value, position) {
        if (target == null) {
            animationTiming.reset()
        } else {
            val duration = animationTiming.onUpdate(SystemClock.elapsedRealtime())
            if (duration != null) animateRegularityGraphPosition(position, target, duration)
        }
    }

    Canvas(
        modifier =
            modifier.semantics { contentDescription = "$labelX, $labelY" },
    ) {
        val gap = 6.dp.toPx()
        val center = this.center
        val half = min(size.width, size.height) / 2f
        val labelConstraints = Constraints(maxWidth = (half - gap).coerceAtLeast(0f).roundToInt())
        val xLabel =
            textMeasurer.measure(
                labelX,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                constraints = labelConstraints,
            )
        val yLabel =
            textMeasurer.measure(
                labelY,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                constraints = labelConstraints,
            )
        val strokeWidth = 1.5.dp.toPx()
        val arrow = 7.dp.toPx()

        drawCircle(
            color = axisColor.copy(alpha = 0.6f),
            radius = half * 0.5f,
            center = center,
            style =
                Stroke(
                    width = strokeWidth,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())),
                ),
        )
        val xEnd = Offset(center.x + half, center.y)
        val yEnd = Offset(center.x, center.y - half)
        drawLine(axisColor, Offset(center.x - half, center.y), xEnd, strokeWidth)
        drawLine(axisColor, Offset(center.x, center.y + half), yEnd, strokeWidth)
        drawLine(axisColor, xEnd, xEnd + Offset(-arrow, -arrow / 2f), strokeWidth)
        drawLine(axisColor, xEnd, xEnd + Offset(-arrow, arrow / 2f), strokeWidth)
        drawLine(axisColor, yEnd, yEnd + Offset(-arrow / 2f, arrow), strokeWidth)
        drawLine(axisColor, yEnd, yEnd + Offset(arrow / 2f, arrow), strokeWidth)

        drawText(
            xLabel,
            color = axisColor,
            topLeft = Offset(xEnd.x - xLabel.size.width, center.y + gap),
        )
        drawText(
            yLabel,
            color = axisColor,
            topLeft = Offset(center.x + gap, yEnd.y),
        )

        regularityGraphPoint(if (value != null) position.value else null, center, half)?.let { point ->
            val pointRadius = 16.dp.toPx()
            drawCircle(color = pointColor, radius = pointRadius, center = point)
        }
    }
}

internal class RegularityGraphAnimationTiming {
    private var previousUpdate: Long? = null

    fun onUpdate(now: Long): Int? {
        val previous = previousUpdate
        previousUpdate = now
        return previous?.let { ((now - it) / 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
    }

    fun reset() {
        previousUpdate = null
    }
}

internal suspend fun animateRegularityGraphPosition(
    position: Animatable<Offset, AnimationVector2D>,
    target: Offset,
    durationMillis: Int,
) {
    position.animateTo(clampRegularityGraphValue(target), tween(durationMillis, easing = FastOutSlowInEasing))
}

internal fun regularityGraphPoint(
    value: Offset?,
    center: Offset,
    halfSize: Float,
): Offset? {
    if (value == null) return null
    val clamped = clampRegularityGraphValue(value)
    return Offset(
        x = center.x + clamped.x * halfSize,
        y = center.y - clamped.y * halfSize,
    )
}

private fun clampRegularityGraphValue(value: Offset): Offset {
    require(value.isSpecified && !value.x.isNaN() && !value.y.isNaN()) {
        "Graph coordinates must not be NaN or unspecified"
    }
    return Offset(
        x = value.x.coerceIn(-1f, 1f),
        y = value.y.coerceIn(-1f, 1f),
    )
}

@Preview(name = "Regularity graph - light")
@Preview(name = "Regularity graph - dark", uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun RegularityGraphPreview() {
    RadRowerTheme {
        RegularityGraph(
            value = Offset(0.35f, -0.5f),
            labelX = "Cadence",
            labelY = "Power",
            modifier = Modifier.size(300.dp),
        )
    }
}

@Preview(name = "Regularity graph - limited height")
@Composable
private fun RegularityGraphLimitedHeightPreview() {
    RadRowerTheme {
        RegularityGraph(
            value = Offset(0.35f, -0.5f),
            labelX = "Cadence",
            labelY = "Power",
            modifier = Modifier.size(width = 300.dp, height = 120.dp),
        )
    }
}
