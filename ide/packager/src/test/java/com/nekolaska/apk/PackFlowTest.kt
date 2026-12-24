package com.nekolaska.apk

import com.nekolaska.language.RunDiagnostic
import org.junit.Assert.*
import org.junit.Test

class PackFlowTest {
    @Test fun confirmationIsRequiredAndSingleUse() {
        val flow = PackFlow()
        assertFalse(flow.confirm())
        assertTrue(flow.advance(PackStep.CONFIG))
        assertFalse(flow.advance(PackStep.TEMPLATE))
        assertTrue(flow.confirm())
        assertTrue(flow.accept())
        assertFalse(flow.accept())
        for (step in PackStep.entries.drop(2)) assertTrue(flow.advance(step))
        flow.complete()
        assertFalse(flow.cancel())
    }

    @Test fun cancelledConfirmationRejectsQueuedClickAndLateProgress() {
        val flow = PackFlow()
        flow.advance(PackStep.CONFIG)
        flow.confirm()
        assertTrue(flow.cancel())
        assertFalse(flow.accept())
        assertFalse(flow.cancel())
        assertFalse(flow.advance(PackStep.TEMPLATE))
    }

    @Test fun compileFailureUsesSourceAndCancellationFreezesStage() {
        val flow = PackFlow()
        flow.advance(PackStep.CONFIG)
        assertTrue(flow.failure(RunDiagnostic.from("配置错误")).contains("nelua.json"))
        flow.confirm()
        flow.accept()
        flow.advance(PackStep.TEMPLATE)
        flow.advance(PackStep.COMPILE)
        val failure = flow.failure(RunDiagnostic.at("语法错误", "main.lua", 7))
        assertTrue(failure.contains("编译模块") && failure.contains("main.lua:7"))
        assertFalse(failure.contains("nelua.json"))
        flow.cancel()
        assertFalse(flow.advance(PackStep.MERGE))
        assertEquals(PackStep.COMPILE, flow.step)
    }
}
