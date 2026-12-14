package io.radrower.workout

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.radrower.R
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.ui.formatMetric
import io.radrower.ui.theme.MainMetricFontFamily
import io.radrower.ui.theme.RadRowerTheme
import io.radrower.ui.theme.RegularMetricFontFamily
import io.radrower.ui.theme.previewSafeFontFamily
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale

internal fun isMetricStale(
    reading: MetricReading<*>?,
    connection: ConnectionState,
    now: Long,
): Boolean = reading != null && (connection != ConnectionState.STREAMING || now - reading.receivedAt > 5_000)

private fun metricColor(
    style: TextStyle,
    stale: Boolean,
) = if (stale) style.color.copy(alpha = 0.5f) else style.color

private fun metricFontStyle(stale: Boolean) = if (stale) FontStyle.Italic else null

internal data class DistanceDisplay(
    val whole: String,
    val fraction: String?,
    val unit: String,
)

internal fun formatDistance(distanceM: Double?, locale: Locale = Locale.getDefault()): DistanceDisplay {
    val formatter = NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 }
    if (distanceM == null) return DistanceDisplay("—", null, "m")
    if (!distanceM.isFinite() || distanceM < 1_000.0) {
        return DistanceDisplay(formatter.format(distanceM), null, "m")
    }

    formatter.minimumFractionDigits = 2
    formatter.roundingMode = RoundingMode.HALF_UP
    val formatted = formatter.format(BigDecimal.valueOf(distanceM).movePointLeft(3))
    val separator = formatted.lastIndexOf(DecimalFormatSymbols.getInstance(locale).decimalSeparator)
    check(separator >= 0) { "Formatted kilometer distance has no decimal separator" }
    return DistanceDisplay(formatted.substring(0, separator), formatted.substring(separator), "km")
}

@Composable
internal fun DistanceMetricCard(
    reading: MetricReading<Double>?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val stale = isMetricStale(reading, connection, now)
    val distance = formatDistance(reading?.value)
    val fontFamily = previewSafeFontFamily(RegularMetricFontFamily)
    val valueStyle = TextStyle(fontFamily = fontFamily, fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
    val unitStyle = TextStyle(fontFamily = fontFamily, fontSize = 20.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        Icon(
            painterResource(R.drawable.ic_distance),
            contentDescription = null,
            modifier = Modifier.size(35.dp).align(Alignment.CenterVertically),
        )
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                distance.whole,
                style = valueStyle,
                fontStyle = metricFontStyle(stale),
                color = metricColor(valueStyle, stale),
                modifier = Modifier.alignByBaseline(),
            )
            if (distance.fraction != null) {
                Text(
                    distance.fraction,
                    style = unitStyle,
                    fontStyle = metricFontStyle(stale),
                    color = metricColor(unitStyle, stale),
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Text(
                distance.unit,
                style = unitStyle,
                color = metricColor(unitStyle, stale),
                modifier = Modifier.padding(start = 2.dp).alignByBaseline(),
            )
        }
    }
}

@Composable
internal fun ResistanceMetricCard(
    reading: MetricReading<Int>?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val stale = isMetricStale(reading, connection, now)
    val valueStyle = TextStyle(fontFamily = previewSafeFontFamily(RegularMetricFontFamily), fontSize = 40.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    Column(modifier = modifier) {
        Icon(
            painterResource(R.drawable.ic_resistance),
            contentDescription = null,
            modifier = Modifier.size(25.dp).align(Alignment.CenterHorizontally),
        )
        Text(
            formatMetric("resistance", reading?.value),
            style = valueStyle,
            fontStyle = metricFontStyle(stale),
            color = metricColor(valueStyle, stale),
            modifier= Modifier.align(Alignment.CenterHorizontally),
        )
    }
}

@Composable
internal fun PowerMetricCard(
    reading: MetricReading<Double>?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val stale = isMetricStale(reading, connection, now)
    val fontFamily = previewSafeFontFamily(MainMetricFontFamily)
    val valueStyle = TextStyle(fontFamily = fontFamily, fontSize = 120.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
    val unitStyle = TextStyle(fontFamily = fontFamily, fontSize = 20.sp)
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = modifier) {
        Text(
            formatMetric("powerW", reading?.value),
            style = valueStyle,
            fontStyle = metricFontStyle(stale),
            color = metricColor(valueStyle, stale),
            autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 120.sp),
            maxLines = 1,
            modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
        )
        Text(
            "W",
            style = unitStyle,
            color = metricColor(unitStyle, stale),
            modifier = Modifier.alignByBaseline(),
        )
    }
}

@Composable
internal fun CadenceMetricCard(
    reading: MetricReading<Double>?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val stale = isMetricStale(reading, connection, now)
    val fontFamily = previewSafeFontFamily(MainMetricFontFamily)
    val valueStyle = TextStyle(fontFamily = fontFamily, fontSize = 80.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
    val unitStyle = TextStyle(fontFamily = fontFamily, fontSize = 20.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                formatMetric("cadenceSpm", reading?.value),
                style = valueStyle,
                fontStyle = metricFontStyle(stale),
                color = metricColor(valueStyle, stale),
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 80.sp),
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
            )
            Text(
                "str/min",
                style = unitStyle,
                color = metricColor(unitStyle, stale),
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

@Composable
internal fun <T> BasicMetricCard(
    key: String,
    @DrawableRes icon: Int?,
    reading: MetricReading<T>?,
    unit: String?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val stale = isMetricStale(reading, connection, now)
    val fontFamily = previewSafeFontFamily(RegularMetricFontFamily)
    val valueStyle = TextStyle(fontFamily = fontFamily, fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
    val unitStyle = TextStyle(fontFamily = fontFamily, fontSize = 20.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        if (icon != null) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(35.dp).align(Alignment.CenterVertically),
            )
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                formatMetric(key, reading?.value),
                style = valueStyle,
                fontStyle = metricFontStyle(stale),
                color = metricColor(valueStyle, stale),
                modifier = Modifier.alignByBaseline(),
            )
            if (unit?.isNotEmpty() == true) {
                Text(
                    unit,
                    style = unitStyle,
                    modifier = Modifier.alignByBaseline(),
                    color = metricColor(unitStyle, stale),
                )
            }
        }
    }
}

@Preview(name = "Metric cards", showBackground = true)
@Composable
private fun MetricCardsPreview() {
    val now = 10_000L
    RadRowerTheme {
        Column {
            PowerMetricCard(MetricReading(142.0, now), ConnectionState.STREAMING, now)
            ResistanceMetricCard(MetricReading(15, now), ConnectionState.STREAMING, now)
            CadenceMetricCard(MetricReading(26.0, now - 6_000), ConnectionState.STREAMING, now)
            DistanceMetricCard(MetricReading(999.0, now), ConnectionState.STREAMING, now)
            DistanceMetricCard(MetricReading(1_250.0, now), ConnectionState.STREAMING, now)
        }
    }
}
