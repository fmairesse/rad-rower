package io.radrower.core.bluetooth

internal data class CommandStep(
    val messages: List<List<ByteArray>>,
    val expectedState: SessionState,
    val required: Boolean = true,
)

internal fun commandSteps(state: SessionState?, stop: Boolean): List<CommandStep>? =
    when {
        stop && state == SessionState.IN_PROGRESS -> listOf(
            CommandStep(ProFormSportRlProtocol.pause, SessionState.PAUSED),
            CommandStep(ProFormSportRlProtocol.end, SessionState.FINISHED, required = false),
            CommandStep(ProFormSportRlProtocol.idle, SessionState.IDLE),
        )
        stop && state == SessionState.PAUSED -> listOf(
            CommandStep(ProFormSportRlProtocol.end, SessionState.FINISHED, required = false),
            CommandStep(ProFormSportRlProtocol.idle, SessionState.IDLE),
        )
        !stop && state == SessionState.IN_PROGRESS -> listOf(CommandStep(ProFormSportRlProtocol.pause, SessionState.PAUSED))
        !stop && state == SessionState.IDLE || state == SessionState.PAUSED -> listOf(CommandStep(ProFormSportRlProtocol.start, SessionState.IN_PROGRESS))
        else -> null
    }

internal suspend fun runCommandSteps(
    steps: List<CommandStep>,
    send: suspend (CommandStep) -> Unit,
) {
    for (step in steps) send(step)
}
