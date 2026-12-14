package io.radrower.workout

import android.os.SystemClock
import androidx.compose.foundation.layout.Grid
import androidx.compose.foundation.layout.GridTrackSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.radrower.R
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
            gap(16.dp)
            column(1.0f)
            row(50.dp)
            row(1.dp)
            row(150.dp)
            row(1.dp)
            row(120.dp)
            row(1.dp)
            row(100.dp)
            row(1.dp)
            row(50.dp)
        },
        modifier = modifier.fillMaxWidth().wrapContentHeight(Alignment.CenterVertically).testTag("dashboardGrid"),
    ) {
        Grid(
            config = {
                gap(8.dp)
                column(size = 152.dp)
                column(size = 1.dp)
                column(size = GridTrackSize.MaxContent)
            },
        ) {
            BasicMetricCard(
                icon = R.drawable.ic_time,
                key = "elapsedS",
                reading = state.readings.elapsedS,
                unit = "",
                connection = state.connection,
                now = now,
            )

            VerticalDivider()

            DistanceMetricCard(
                reading = state.readings.distanceM,
                connection = state.connection,
                now = now,
            )
        }

        HorizontalDivider()

        Grid(config = {
            gap(16.dp)
            column(GridTrackSize.MinMax(0.dp, 1.fr))
            column(1.dp)
            column(60.dp)
        }, modifier = Modifier.fillMaxSize().padding(end = 16.dp).testTag("powerMetricsRow")) {
            PowerMetricCard(
                reading = state.readings.powerW,
                connection = state.connection,
                now = now,
                modifier = Modifier.gridItem(alignment = Alignment.CenterEnd).testTag("powerMetric"),
            )
            VerticalDivider(modifier = Modifier.testTag("powerDivider"))

            ResistanceMetricCard(
                reading = state.readings.resistanceLevel,
                connection = state.connection,
                now = now,
                modifier = Modifier.fillMaxSize().testTag("resistanceMetric"),
            )
        }

        HorizontalDivider()

        StrokesGraph(
            timeAxisSeconds = STROKES_GRAPH_TIME_AXIS_SECONDS,
            initialMaxPowerWatts = STROKES_GRAPH_INITIAL_MAX_POWER_WATTS,
            state = graphState,
            modifier = Modifier.gridItem(columnSpan = 3).fillMaxSize().testTag("strokesGraph"),
        )

        HorizontalDivider()

        Grid(config = {
            column(1.0f)
        }, modifier = Modifier.fillMaxSize()) {
            CadenceMetricCard(
                reading = state.readings.cadenceSpm,
                connection = state.connection,
                now = now,
                modifier = Modifier.gridItem(alignment = Alignment.TopCenter).testTag("cadenceMetric"),
            )
        }

        HorizontalDivider(modifier = Modifier.gridItem(columnSpan = 3))

        Grid(config = {
            gap(16.dp)
            column(120.dp)
            column(1.dp)
            column(GridTrackSize.MinMax(0.dp, 1.fr))
        }) {
            BasicMetricCard(
                icon = R.drawable.ic_heart,
                key = "heartRateBpm",
                reading = state.readings.heartRateBpm,
                unit = null,
                connection = state.connection,
                now = now,
            )

            VerticalDivider()

            BasicMetricCard(
                icon = R.drawable.ic_pace,
                key = "paceSPer500M",
                reading = state.readings.paceSPer500M,
                unit = "/ 500 m",
                connection = state.connection,
                now = now,
            )
        }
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
                        powerW = MetricReading(370.0, now),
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
