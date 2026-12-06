package io.radrower.ui

import java.text.NumberFormat

internal fun formatMetric(
    key: String,
    value: Any?,
): String {
    if (value == null) return "—"
    if (value is Number) {
        if (key in listOf("paceSPer500M", "averagePace", "elapsedS", "paused")) {
            val seconds = value.toInt()
            return "%d:%02d".format(seconds / 60, seconds % 60)
        }
        if (key == "cadenceSpm") return NumberFormat.getIntegerInstance().format(value)
        return NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }.format(value)
    }
    return value.toString()
}

