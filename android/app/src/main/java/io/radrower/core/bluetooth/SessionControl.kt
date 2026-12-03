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
