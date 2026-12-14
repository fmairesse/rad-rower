package io.radrower.workout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.radrower.R
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.ui.RadRowerCard
import io.radrower.ui.formatMetric
import io.radrower.ui.theme.MetricFontFamily
import io.radrower.ui.theme.RadRowerTheme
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

internal fun formatDistance(
    distanceM: Double?,
    locale: Locale = Locale.getDefault(),
): DistanceDisplay {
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
    val valueStyle =
        TextStyle(fontFamily = MetricFontFamily, fontSize = 42.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    val unitStyle = TextStyle(fontSize = 20.sp)
    val fractionStyle =
        TextStyle(fontFamily = MetricFontFamily, fontSize = 35.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")

    RadRowerCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (distance.fraction == null) distance.whole.padStart(3, ' ') else distance.whole,
                style = valueStyle,
                fontStyle = metricFontStyle(stale),
                color = metricColor(valueStyle, stale),
                modifier = Modifier.alignByBaseline(),
            )
            if (distance.fraction != null) {
                Text(
                    distance.fraction,
                    style = fractionStyle,
                    fontStyle = metricFontStyle(stale),
                    color = metricColor(fractionStyle, stale),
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
    val valueStyle =
        TextStyle(fontFamily = MetricFontFamily, fontSize = 30.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), modifier = modifier) {
        Icon(
            painterResource(R.drawable.ic_resistance),
            contentDescription = null,
            modifier = Modifier.size(25.dp).align(Alignment.CenterVertically),
        )
        Text(
            formatMetric("resistance", reading?.value).padStart(2, ' '),
            style = valueStyle,
            fontStyle = metricFontStyle(stale),
            color = metricColor(valueStyle, stale),
            modifier = Modifier.align(Alignment.CenterVertically),
        )
    }
}

@Composable
internal fun StrokeCountMetricCard(
    reading: MetricReading<Double>?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val stale = isMetricStale(reading, connection, now)
    val valueStyle =
        TextStyle(fontFamily = MetricFontFamily, fontSize = 30.sp, fontWeight = FontWeight.Normal, fontFeatureSettings = "tnum")
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            painterResource(R.drawable.ic_strokecount),
            contentDescription = null,
            modifier = Modifier.size(25.dp).align(Alignment.CenterVertically),
        )
        Text(
            formatMetric("strokecount", reading?.value),
            style = valueStyle,
            fontStyle = metricFontStyle(stale),
            color = metricColor(valueStyle, stale),
            modifier = Modifier.align(Alignment.CenterVertically),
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
    val valueStyle =
        TextStyle(
            fontFamily = MetricFontFamily,
            fontSize = 130.sp,
            fontWeight = FontWeight.Bold,
            fontFeatureSettings = "tnum",
        )
    val unitStyle = TextStyle(fontSize = 40.sp)
    RadRowerCard(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                " ",
                style = unitStyle,
                modifier = Modifier.alignByBaseline(),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
            ) {
                Text(
                    formatMetric("powerW", reading?.value).padStart(3, ' '),
                    style = valueStyle,
                    fontStyle = metricFontStyle(stale),
                    color = metricColor(valueStyle, stale),
                    autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 120.sp),
                    maxLines = 1,
                )
            }
            Text(
                "W",
                style = unitStyle,
                color = metricColor(unitStyle, stale),
                modifier = Modifier.alignByBaseline(),
            )
        }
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
    val valueStyle =
        TextStyle(
            fontFamily = MetricFontFamily,
            fontSize = 80.sp,
            fontWeight = FontWeight.Bold,
            fontFeatureSettings = "tnum",
        )
    val unitStyle = TextStyle(fontSize = 30.sp)
    RadRowerCard(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("   ", style = unitStyle)
            Text(
                formatMetric("cadenceSpm", reading?.value),
                style = valueStyle,
                fontStyle = metricFontStyle(stale),
                color = metricColor(valueStyle, stale),
                autoSize = TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 80.sp),
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            Text(
                "spm",
                style = unitStyle,
                color = metricColor(unitStyle, stale),
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

@Preview(name = "Cadence value centering", widthDp = 360, showBackground = true)
@Composable
private fun CadenceMetricCardPreview() {
    RadRowerTheme {
        Column {
            for (value in listOf(null, 9.0, 26.0, 100.0)) {
                CadenceMetricCard(
                    reading = MetricReading(value, 0L),
                    connection = ConnectionState.STREAMING,
                    now = 0L,
                )
            }
        }
    }
}

@Composable
internal fun MinutesMetricCard(
    reading: MetricReading<Double>?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
    unit: String? = null,
) {
    val stale = isMetricStale(reading, connection, now)
    val valueStyle =
        TextStyle(fontFamily = MetricFontFamily, fontSize = 42.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    val unitStyle = TextStyle(fontSize = 20.sp)
    val normalFontFamily = LocalTextStyle.current.fontFamily ?: FontFamily.Default
    val value =
        buildAnnotatedString {
            val formatted = formatMetric("elapsedS", reading?.value)
            append(formatted)
            val separator = formatted.indexOf('′')
            if (separator >= 0) {
                addStyle(SpanStyle(fontFamily = normalFontFamily), separator, separator + 1)
            }
        }

    RadRowerCard(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                value,
                style = valueStyle,
                fontStyle = metricFontStyle(stale),
                color = metricColor(valueStyle, stale),
                modifier = Modifier.alignByBaseline(),
            )
            if (!unit.isNullOrEmpty()) {
                Text(
                    unit,
                    style = unitStyle,
                    color = metricColor(unitStyle, stale),
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
    }
}

@Composable
internal fun HeartRateMetricCard(
    reading: MetricReading<Int>?,
    connection: ConnectionState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    val stale = isMetricStale(reading, connection, now)
    val valueStyle =
        TextStyle(
            color = MaterialTheme.colorScheme.secondary,
            fontFamily = MetricFontFamily,
            fontSize = 40.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum",
        )
    RadRowerCard(modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Icon(
                painterResource(R.drawable.ic_heart),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(35.dp).align(Alignment.CenterVertically),
            )
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    formatMetric("heartRate", reading?.value),
                    style = valueStyle,
                    fontStyle = metricFontStyle(stale),
                    color = metricColor(valueStyle, stale),
                    modifier = Modifier.alignByBaseline(),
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
            MinutesMetricCard(MetricReading(710.0, now), ConnectionState.STREAMING, now)
            MinutesMetricCard(MetricReading(132.0, now - 6_000), ConnectionState.STREAMING, now, unit = "/500m")
            MinutesMetricCard(null, ConnectionState.STREAMING, now)
        }
    }
}
