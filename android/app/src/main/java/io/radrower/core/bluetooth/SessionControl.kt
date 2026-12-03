package io.radrower.core.bluetooth

import java.util.logging.Logger

/** Rower session states; code 10 and unrecognized codes are treated as idle. */
internal enum class SessionState(val code: Int) {
    IDLE(1),
    IN_PROGRESS(2),
    PAUSED(3),
    FINISHED(4);

    companion object {
        private val logger = Logger.getLogger(SessionState::class.java.name)

        fun fromCode(code: Int): SessionState =
            if (code == 10) {
                IDLE
            } else {
                entries.firstOrNull { it.code == code } ?: run {
                    logger.warning("Unknown rower session state code $code; treating it as idle.")
                    IDLE
                }
            }
    }
}

internal data class CommandStep(
    val messages: List<List<ByteArray>>,
    val expectedState: SessionState,
    val required: Boolean = true,
)

internal fun commandSteps(state: SessionState?, stop: Boolean): List<CommandStep>? =
    when {
        stop && state == SessionState.IN_PROGRESS -> listOf(
            CommandStep(RowerProtocol.pause, SessionState.PAUSED),
            CommandStep(RowerProtocol.end, SessionState.FINISHED, required = false),
            CommandStep(RowerProtocol.idle, SessionState.IDLE),
        )
        stop && state == SessionState.PAUSED -> listOf(
            CommandStep(RowerProtocol.end, SessionState.FINISHED, required = false),
            CommandStep(RowerProtocol.idle, SessionState.IDLE),
        )
        !stop && state == SessionState.IN_PROGRESS -> listOf(CommandStep(RowerProtocol.pause, SessionState.PAUSED))
        !stop && state == SessionState.IDLE || state == SessionState.PAUSED -> listOf(CommandStep(RowerProtocol.start, SessionState.IN_PROGRESS))
        else -> null
    }

internal suspend fun runCommandSteps(
    steps: List<CommandStep>,
    send: suspend (CommandStep) -> Unit,
) {
    for (step in steps) send(step)
}
