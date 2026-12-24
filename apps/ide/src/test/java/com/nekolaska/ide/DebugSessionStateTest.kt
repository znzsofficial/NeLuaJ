package com.nekolaska.ide

import org.junit.Assert.*
import org.junit.Test

class DebugSessionStateTest {
    @Test fun cancellationBeforeConnectionCannotStartVm() {
        val state = DebugSessionState()
        assertTrue(state.stop())
        assertFalse(state.connected())
        assertFalse(state.paused(1))
        assertTrue(state.end())
        assertFalse(state.end())
        assertFalse(state.stop())
    }

    @Test fun oneCommandPerPauseAndNoLateResumeDuringStop() {
        val state = DebugSessionState()
        assertTrue(state.connected())
        assertFalse(state.advance())
        assertTrue(state.paused(1))
        assertTrue(state.advance())
        assertFalse(state.advance())
        assertFalse(state.paused(1))
        assertFalse(state.paused(3))
        assertTrue(state.paused(2))
        assertTrue(state.stop())
        assertFalse(state.advance())
        assertFalse(state.stop())
        assertTrue(state.end())
        assertFalse(state.paused(3))
    }
}
