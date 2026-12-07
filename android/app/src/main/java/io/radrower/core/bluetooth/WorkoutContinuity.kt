package io.radrower.core.bluetooth

internal enum class WorkoutContinuity { WAIT, CONTINUOUS, NEW }

internal fun workoutContinuity(
    previousElapsed: Double?,
    previousDistance: Double?,
    update: RowerMetricUpdate,
): WorkoutContinuity {
    val state = update.sessionState?.value ?: return WorkoutContinuity.WAIT
    val comparable = listOf(
        previousElapsed to update.elapsedS?.value,
        previousDistance to update.distanceM?.value,
    ).mapNotNull { (previous, next) ->
        if (previous != null && next != null && next.isFinite() && next >= 0) previous to next else null
    }
    if (state == SessionState.UNKNOWN && comparable.isEmpty()) return WorkoutContinuity.WAIT
    val continuous = state in listOf(SessionState.IN_PROGRESS, SessionState.PAUSED, SessionState.UNKNOWN) &&
        comparable.isNotEmpty() && comparable.all { (previous, next) -> next >= previous }
    if (continuous) return WorkoutContinuity.CONTINUOUS
    return if (state == SessionState.UNKNOWN) WorkoutContinuity.WAIT else WorkoutContinuity.NEW
}
