package com.nekolaska.ide

/** One instance per service binding. A stop request is not a completed stop. */
internal class DebugSessionState {
    enum class Phase { CONNECTING, RUNNING, PAUSED, STOPPING, ENDED }
    var phase = Phase.CONNECTING
        private set
    var pause = 0
        private set

    fun connected() = transition(Phase.CONNECTING, Phase.RUNNING)
    fun paused(number: Int): Boolean {
        if (number != pause + 1 || !transition(Phase.RUNNING, Phase.PAUSED)) return false
        pause = number
        return true
    }
    fun advance() = transition(Phase.PAUSED, Phase.RUNNING)
    fun stop() = when (phase) {
        Phase.CONNECTING, Phase.RUNNING, Phase.PAUSED -> transition(phase, Phase.STOPPING)
        else -> false
    }
    fun end() = phase != Phase.ENDED && transition(phase, Phase.ENDED)
    private fun transition(expected: Phase, next: Phase): Boolean {
        if (phase != expected) return false
        phase = next
        return true
    }
}
