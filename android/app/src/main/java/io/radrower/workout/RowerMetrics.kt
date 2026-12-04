package io.radrower.workout

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.ui.formatMetric
import io.radrower.ui.theme.RadRowerTheme

private data class MetricDefinition(
    val key: String,
    val label: String,
    val unit: String,
    val reading: (RowerReadings) -> MetricReading<Any>?,
)

private val metrics =
    listOf(
        MetricDefinition("powerW", "Power", "W") { it.powerW },
        MetricDefinition("elapsedS", "Elapsed time", "") { it.elapsedS },
        MetricDefinition("distanceM", "Distance", "m") { it.distanceM },
        MetricDefinition("heartRateBpm", "Heart rate", "bpm") { it.heartRateBpm },
        MetricDefinition("cadenceSpm", "Cadence", "str/min") { it.cadenceSpm },
        MetricDefinition("paceSPer500M", "Pace", "/ 500 m") { it.paceSPer500M },
    )

@Composable
internal fun RowerMetrics(
    state: RowerUiState,
    now: Long,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val spacing = 12.dp
        val availableWidth = maxWidth - 32.dp
        val columns = maxOf(2, ((availableWidth + spacing) / (160.dp + spacing)).toInt())
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = modifier,
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            items(metrics, key = { it.key }) { definition ->
                val reading = definition.reading(state.readings)
                val stale =
                    reading != null &&
                        (state.connection != ConnectionState.STREAMING || now - reading.receivedAt > 5_000)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(definition.label, style = MaterialTheme.typography.labelLarge)
                        Text(
                            listOf(
                                formatMetric(definition.key, reading?.value),
                                definition.unit,
                            ).filter { it.isNotEmpty() }
                                .joinToString(" "),
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            when {
                                reading == null -> "Waiting for data"
                                stale -> "Last value · not up to date"
                                reading.value == null -> "Value unavailable"
                                else -> "Data from the rower"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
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
            modifier = Modifier.fillMaxSize(),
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
