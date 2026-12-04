package com.maxrave.common

/** Owns the exact session announced to external equalizers. Used on the player's thread. */
class AudioEffectSession {
    data class Command(val open: Boolean, val sessionId: Int)
    private var announced = 0

    fun update(sessionId: Int, active: Boolean): List<Command> {
        val target = if (active && sessionId > 0) sessionId else 0
        if (target == announced) return emptyList()
        val commands = buildList {
            if (announced > 0) add(Command(false, announced))
            if (target > 0) add(Command(true, target))
        }
        announced = target
        return commands
    }
}
