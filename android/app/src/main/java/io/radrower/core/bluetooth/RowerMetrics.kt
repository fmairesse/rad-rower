package io.radrower.core.bluetooth

/** A reported field; a null value explicitly marks the field as unavailable. */
internal data class MetricUpdate<out T>(val value: T?)

/** A partial update; a null field means that the metric was not reported. */
internal data class RowerMetricUpdate(
    val powerW: MetricUpdate<Double>? = null,
    val distanceM: MetricUpdate<Double>? = null,
    val resistanceLevel: MetricUpdate<Int>? = null,
    val sessionState: MetricUpdate<SessionState>? = null,
    val elapsedS: MetricUpdate<Double>? = null,
    val caloriesKcal: MetricUpdate<Double>? = null,
    val averageWatts: MetricUpdate<Double>? = null,
    val paused: MetricUpdate<Double>? = null,
    val caloriesPerHour: MetricUpdate<Double>? = null,
    val heartRateBpm: MetricUpdate<Int>? = null,
    val averageHeartRateBpm: MetricUpdate<Int>? = null,
    val strokesCount: MetricUpdate<Double>? = null,
    val cadenceSpm: MetricUpdate<Double>? = null,
    val paceSPer500M: MetricUpdate<Double>? = null,
    val averagePace: MetricUpdate<Double>? = null,
    val calculatedAveragePace: MetricUpdate<Double>? = null,
    val speedKmh: MetricUpdate<Double>? = null,
)

internal data class MetricReading<out T>(val value: T?, val receivedAt: Long)

internal data class RowerReadings(
    val powerW: MetricReading<Double>? = null,
    val distanceM: MetricReading<Double>? = null,
    val resistanceLevel: MetricReading<Int>? = null,
    val sessionState: MetricReading<SessionState>? = null,
    val elapsedS: MetricReading<Double>? = null,
    val caloriesKcal: MetricReading<Double>? = null,
    val averageWatts: MetricReading<Double>? = null,
    val paused: MetricReading<Double>? = null,
    val caloriesPerHour: MetricReading<Double>? = null,
    val heartRateBpm: MetricReading<Int>? = null,
    val averageHeartRateBpm: MetricReading<Int>? = null,
    val strokesCount: MetricReading<Double>? = null,
    val cadenceSpm: MetricReading<Double>? = null,
    val paceSPer500M: MetricReading<Double>? = null,
    val averagePace: MetricReading<Double>? = null,
    val calculatedAveragePace: MetricReading<Double>? = null,
    val speedKmh: MetricReading<Double>? = null,
) {
    val isEmpty: Boolean
        get() = powerW == null && distanceM == null && resistanceLevel == null && sessionState == null &&
            elapsedS == null && caloriesKcal == null && averageWatts == null && paused == null &&
            caloriesPerHour == null && heartRateBpm == null && averageHeartRateBpm == null &&
            strokesCount == null && cadenceSpm == null && paceSPer500M == null &&
            averagePace == null && calculatedAveragePace == null && speedKmh == null

    fun apply(update: RowerMetricUpdate, receivedAt: Long): RowerReadings {
        fun <T> MetricUpdate<T>?.readingOr(previous: MetricReading<T>?): MetricReading<T>? =
            this?.let { MetricReading(it.value, receivedAt) } ?: previous

        return copy(
            powerW = update.powerW.readingOr(powerW),
            distanceM = update.distanceM.readingOr(distanceM),
            resistanceLevel = update.resistanceLevel.readingOr(resistanceLevel),
            sessionState = update.sessionState.readingOr(sessionState),
            elapsedS = update.elapsedS.readingOr(elapsedS),
            caloriesKcal = update.caloriesKcal.readingOr(caloriesKcal),
            averageWatts = update.averageWatts.readingOr(averageWatts),
            paused = update.paused.readingOr(paused),
            caloriesPerHour = update.caloriesPerHour.readingOr(caloriesPerHour),
            heartRateBpm = update.heartRateBpm.readingOr(heartRateBpm),
            averageHeartRateBpm = update.averageHeartRateBpm.readingOr(averageHeartRateBpm),
            strokesCount = update.strokesCount.readingOr(strokesCount),
            cadenceSpm = update.cadenceSpm.readingOr(cadenceSpm),
            paceSPer500M = update.paceSPer500M.readingOr(paceSPer500M),
            averagePace = update.averagePace.readingOr(averagePace),
            calculatedAveragePace = update.calculatedAveragePace.readingOr(calculatedAveragePace),
            speedKmh = update.speedKmh.readingOr(speedKmh),
        )
    }
}
