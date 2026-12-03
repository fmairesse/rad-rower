package io.radrower.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

internal interface MetricStyle {
    val value: TextStyle
    val unit: TextStyle
}

internal interface MetricWithTextLegendStyle : MetricStyle {
    val legend: TextStyle
}

private data class BasicMetricWithTextLegendStyle(
    override val value: TextStyle,
    override val unit: TextStyle,
    override val legend: TextStyle,
) : MetricWithTextLegendStyle

internal object MetricWithTextLegendStyles {
    val normal: MetricWithTextLegendStyle
        @Composable @ReadOnlyComposable
        get() =
            BasicMetricWithTextLegendStyle(
                value = MaterialTheme.typography.headlineMedium,
                unit = MaterialTheme.typography.bodySmall,
                legend = MaterialTheme.typography.labelMedium,
            )
    val heading1: MetricWithTextLegendStyle
        @Composable @ReadOnlyComposable
        get() =
            BasicMetricWithTextLegendStyle(
                value = MaterialTheme.typography.displayLarge,
                unit = MaterialTheme.typography.bodyLarge,
                legend = MaterialTheme.typography.labelLarge,
            )
    val heading2: MetricWithTextLegendStyle
        @Composable @ReadOnlyComposable
        get() =
            BasicMetricWithTextLegendStyle(
                value = MaterialTheme.typography.displayMedium,
                unit = MaterialTheme.typography.bodyMedium,
                legend = MaterialTheme.typography.labelMedium,
            )
}
//
// /**
// * Split the given metric string in 2 parts:
// * - first part to be displayed bigger
// * - second part to be displayed smaller (for decimals or seconds)
// */
// private fun splitMetric(metric: String): Pair<String, String> {
//    val decimalIndex = metric.lastIndexOf(DecimalFormatSymbols.getInstance().decimalSeparator)
//    if (decimalIndex != -1) {
//        return metric.substring(0, decimalIndex) to metric.substring(decimalIndex)
//    }
//    val colonIndex = metric.lastIndexOf(':')
//    if (colonIndex != -1) {
//        return metric.substring(0, colonIndex) to metric.substring(colonIndex)
//    }
//    return metric to ""
// }

@Composable
internal fun MetricWithTextLegend(
    value: String,
    unit: String,
    legend: String,
    styles: MetricWithTextLegendStyle,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(legend, style = styles.legend)
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text(
                text = value,
                style = styles.value,
                modifier = Modifier.alignByBaseline(),
            )
            if (unit.isNotEmpty()) {
                Text(
                    text = unit,
                    style = styles.unit,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun MetricWithTextLegendPreview() {
    MetricWithTextLegend(
        value = "2:05",
        unit = "/ 500 m",
        legend = "Pace",
        styles = MetricWithTextLegendStyles.normal,
    )
}
