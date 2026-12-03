package io.radrower.core.bluetooth

import java.util.logging.Logger

/** The UNKNOWN code is an application sentinel, not a rower protocol value. */
internal enum class SessionState(val code: Int) {
    UNKNOWN(-1),
    IDLE(1),
    IN_PROGRESS(2),
    PAUSED(3),
    FINISHED(4);

    companion object {
        private val logger = Logger.getLogger(SessionState::class.java.name)

        fun fromCode(code: Int): SessionState =
            entries.firstOrNull { it.code == code } ?: run {
                logger.warning("Unknown rower session state code $code.")
                UNKNOWN
            }
    }
}
