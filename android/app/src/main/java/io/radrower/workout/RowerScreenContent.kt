package io.radrower.workout

import android.os.SystemClock
import androidx.compose.foundation.layout.Grid
import androidx.compose.foundation.layout.GridTrackSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.radrower.core.bluetooth.ConnectionState
import io.radrower.core.bluetooth.MetricReading
import io.radrower.core.bluetooth.RowerReadings
import io.radrower.core.bluetooth.RowerUiState
import io.radrower.ui.theme.RadRowerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

@Composable
internal fun RowerScreenContent(
    state: RowerUiState,
    screenState: WorkoutScreenState,
    strokesGraphState: StateFlow<StrokesGraphState>,
    modifier: Modifier = Modifier,
) {
    val now = screenState.now
    val graphState by strokesGraphState.collectAsStateWithLifecycle()

    Grid(
        config = {
            gap(16.dp, 8.dp)
            column(0.5f)
            column(0.5f)
            row(GridTrackSize.Auto)
            row(GridTrackSize.Auto)
            row(GridTrackSize.Auto)
            row(GridTrackSize.Auto)
            row(GridTrackSize.Auto)
            row(GridTrackSize.Auto)
        },
        modifier =
            modifier
                .fillMaxWidth()
                .wrapContentHeight(Alignment.CenterVertically)
                .testTag("dashboardGrid"),
    ) {
        MinutesMetricCard(
            reading = state.readings.elapsedS,
            connection = state.connection,
            now = now,
            modifier = Modifier.padding(start = 8.dp),
        )
        DistanceMetricCard(
            reading = state.readings.distanceM,
            connection = state.connection,
            now = now,
            modifier = Modifier.padding(end = 8.dp),
        )

        PowerMetricCard(
            reading = state.readings.powerW,
            connection = state.connection,
            now = now,
            modifier = Modifier.gridItem(columnSpan = 2).padding(horizontal = 8.dp).testTag("powerMetric"),
        )
        StrokesGraph(
            timeAxisSeconds = STROKES_GRAPH_TIME_AXIS_SECONDS,
            initialMaxPowerWatts = STROKES_GRAPH_INITIAL_MAX_POWER_WATTS,
            state = graphState,
            modifier =
                Modifier
                    .gridItem(columnSpan = 2)
                    .fillMaxWidth()
                    .height(100.dp)
                    .testTag("strokesGraph"),
        )

        CadenceMetricCard(
            reading = state.readings.cadenceSpm,
            connection = state.connection,
            now = now,
            modifier = Modifier.gridItem(columnSpan = 2).padding(horizontal = 8.dp).testTag("cadenceMetric"),
        )

        HeartRateMetricCard(
            reading = state.readings.heartRateBpm,
            connection = state.connection,
            now = now,
            modifier = Modifier.padding(start = 8.dp),
        )
        MinutesMetricCard(
            reading = state.readings.paceSPer500M,
            unit = "/500m",
            connection = state.connection,
            now = now,
            modifier = Modifier.padding(end = 8.dp).testTag("paceMetric"),
        )

        StrokeCountMetricCard(
            reading = state.readings.strokesCount,
            connection = state.connection,
            now = now,
            modifier = Modifier.padding(start = 30.dp).testTag("strokeCountMetric"),
        )
        ResistanceMetricCard(
            reading = state.readings.resistanceLevel,
            connection = state.connection,
            now = now,
            modifier = Modifier.gridItem(alignment = Alignment.CenterEnd).padding(end = 8.dp).testTag("resistanceMetric"),
        )
    }
}

@Preview(name = "Workout content", widthDp = 360, heightDp = 800)
@Composable
private fun RowerScreenContentPreview() {
    val now = remember { SystemClock.elapsedRealtime() }
    val state =
        remember {
            RowerUiState(
                connection = ConnectionState.STREAMING,
                readings =
                    RowerReadings(
                        powerW = MetricReading(70.0, now),
                        elapsedS = MetricReading(710.0, now),
                        distanceM = MetricReading(12_500.0, now),
                        heartRateBpm = MetricReading(128, now),
                        cadenceSpm = MetricReading(26.0, now),
                        paceSPer500M = MetricReading(132.0, now),
                        resistanceLevel = MetricReading(15, now),
                    ),
            )
        }
    val graphState = rememberStrokesGraphPreviewState()
    val graphStateFlow = remember { MutableStateFlow(graphState) }
    RadRowerTheme {
        RowerScreenContent(
            state = state,
            screenState = workoutScreenState(state, BluetoothAvailability(), now),
            strokesGraphState = graphStateFlow,
            modifier = Modifier.fillMaxSize(),
        )
    }
}
