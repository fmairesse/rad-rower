package io.radrower.workout

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Grid
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.radrower.R
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.ui.formatMetric
import io.radrower.ui.theme.RadRowerTheme

@Composable
internal fun RowerMetrics(
    state: RowerUiState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Grid(
            config = {
                gap(16.dp)
                column(0.5f)
                column(1.dp)
                column(0.5f)
                row(150.dp)
                row(50.dp)
                row(1.dp)
                row(50.dp)
                row(1.dp)
                row(50.dp)
            }
        ) {
            RowerMetricCard(
                label = "Power",
                icon = R.drawable.ic_power,
                key = "powerW",
                reading = state.readings.powerW,
                unit = "W",
                connection = state.connection,
                now = now,
                style = MetricStyles.heading,
                modifier = Modifier.gridItem(columnSpan = 3)
            )

            RowerMetricCard(
                label = "Elapsed time",
                icon = R.drawable.ic_time,
                key = "elapsedS",
                reading = state.readings.elapsedS,
                unit = "",
                connection = state.connection,
                now = now,
                style = MetricStyles.normal,
            )

            VerticalDivider()

            RowerMetricCard(
                label = "Distance",
                icon = R.drawable.ic_distance,
                key = "distanceM",
                reading = state.readings.distanceM,
                unit = "m",
                connection = state.connection,
                now = now,
                style = MetricStyles.normal,
            )

            HorizontalDivider(modifier = Modifier.gridItem(columnSpan = 3))

            RowerMetricCard(
                label = "Heart rate",
                icon = R.drawable.ic_heart,
                key = "heartRateBpm",
                reading = state.readings.heartRateBpm,
                unit = "bpm",
                connection = state.connection,
                now = now,
                style = MetricStyles.normal,
            )

            VerticalDivider()

            RowerMetricCard(
                label = "Cadence",
                icon = R.drawable.ic_cadence,
                key = "cadenceSpm",
                reading = state.readings.cadenceSpm,
                unit = "str/min",
                connection = state.connection,
                now = now,
                style = MetricStyles.normal,
            )

            HorizontalDivider(modifier = Modifier.gridItem(columnSpan = 3))

            RowerMetricCard(
                label = "Resistance",
                icon = R.drawable.ic_resistance,
                key = "resistance",
                reading = state.readings.resistanceLevel,
                unit = "/ ${state.maxResistanceLevel ?: "?"}",
                connection = state.connection,
                now = now,
                style = MetricStyles.normal,
            )

            VerticalDivider()

            RowerMetricCard(
                label = "Pace",
                icon = R.drawable.ic_pace,
                key = "paceSPer500M",
                reading = state.readings.paceSPer500M,
                unit = "/ 500 m",
                connection = state.connection,
                now = now,
                style = MetricStyles.normal,
            )
        }
    }

}

data class MetricStyle(
    val value: TextStyle,
    val unit: TextStyle,
    val iconSize: Dp,
)

object MetricStyles {
    val normal: MetricStyle
        @Composable
        get() = MetricStyle(
            value = TextStyle(
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
            ),
            unit = TextStyle(
                fontSize = 20.sp,
            ),
            iconSize = 40.dp,
        )
    val heading: MetricStyle
        @Composable
        get() = MetricStyle(
            value = TextStyle(
                fontSize = 120.sp,
                fontWeight = FontWeight.Bold,
            ),
            unit = TextStyle(
                fontSize = 20.sp,
            ),
            iconSize = 60.dp,
        )
}

@Composable
private fun <T> RowerMetricCard(
    label: String,
    @DrawableRes icon: Int,
    key: String,
    reading: MetricReading<T>?,
    unit: String,
    connection: ConnectionState,
    now: Long,
    style: MetricStyle,
    modifier: Modifier = Modifier,
) {
    val stale =
        reading != null &&
                (connection != ConnectionState.STREAMING || now - reading.receivedAt > 5_000)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(style.iconSize)
        )
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                formatMetric(key, reading?.value),
                style = style.value,
                fontStyle = if (stale) FontStyle.Italic else null,
                color = if (stale) style.value.color.copy(alpha = 0.5f) else style.value.color,
            )
            if (unit.isNotEmpty()) {
                Text(
                    unit,
                    style = style.unit,
                    modifier = Modifier.padding(bottom = 4.dp),
                    color = if (stale) style.unit.color.copy(alpha = 0.5f) else style.unit.color,
                )
            }
        }
    }
}

private const val METRICS_PREVIEW_NOW = 10_000L

@Composable
private fun RowerMetricsPreviewContent(
    state: RowerUiState,
    darkTheme: Boolean = false,
) {
    RadRowerTheme(darkTheme = darkTheme) {
        RowerMetrics(
            state = state,
            now = METRICS_PREVIEW_NOW,
        )
    }
}

@Preview(name = "All metrics available")
@Composable
private fun RowerMetricsAvailablePreview() {
    RowerMetricsPreviewContent(
        RowerUiState(
            connection = ConnectionState.STREAMING,
            readings =
                RowerReadings(
                    powerW = MetricReading(142.0, METRICS_PREVIEW_NOW),
                    elapsedS = MetricReading(310.0, METRICS_PREVIEW_NOW),
                    distanceM = MetricReading(1_250.0, METRICS_PREVIEW_NOW),
                    heartRateBpm = MetricReading(128, METRICS_PREVIEW_NOW),
                    cadenceSpm = MetricReading(26.0, METRICS_PREVIEW_NOW),
                    paceSPer500M = MetricReading(132.0, METRICS_PREVIEW_NOW),
                ),
        ),
    )
}

@Preview(name = "Waiting for data")
@Composable
private fun RowerMetricsWaitingPreview() {
    RowerMetricsPreviewContent(RowerUiState(connection = ConnectionState.STREAMING))
}

@Preview(
    name = "Mixed availability",
    group = "Metrics",
)
@Composable
private fun RowerMetricsMixedAvailabilityPreview() {
    RowerMetricsPreviewContent(
        state =
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings =
                    RowerReadings(
                        powerW = MetricReading(142.0, METRICS_PREVIEW_NOW - 6_001),
                        elapsedS = MetricReading(null, METRICS_PREVIEW_NOW),
                        distanceM = MetricReading(1_250.0, METRICS_PREVIEW_NOW),
                        cadenceSpm = MetricReading(26.0, METRICS_PREVIEW_NOW),
                    ),
            ),
    )
}
