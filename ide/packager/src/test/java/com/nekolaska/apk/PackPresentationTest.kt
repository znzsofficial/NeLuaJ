package com.nekolaska.apk

import com.nekolaska.config.ModuleSelection
import com.nekolaska.language.RunDiagnostic
import org.junit.Assert.*
import org.junit.Test

class PackPresentationTest {
    @Test fun absentAndEmptyListsDescribeDifferentBuilds() {
        for (owner in listOf(false, true)) {
            val automatic = compilationPlan(ModuleSelection.forPage(owner, false, emptyList()))
            assertTrue(automatic.contains("VM"))
            assertTrue(automatic.contains("AOT") xor automatic.contains("未内置 D8"))
            assertEquals("全 VM", compilationPlan(ModuleSelection.forPage(owner, true, emptyList())))
        }
        val strict = ModuleSelection.forPage(false, true, listOf("a.lua", "b.lua"))
        if (compilationPlan(ModuleSelection.forPage(false, false, emptyList())).contains("未内置 D8")) {
            val failure = runCatching { compilationPlan(strict) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException && failure.message.orEmpty().contains("D8"))
        } else {
            assertTrue(compilationPlan(strict).contains("2 个模块"))
        }
    }

    @Test fun recoveryUsesStructuredLocationOrKnownConfigStageOnly() {
        val source = RunDiagnostic.at("编译失败", "main.lua", 12)
        assertTrue(recoveryHint(source, false).contains("main.lua:12"))
        val other = RunDiagnostic.from("读取失败")
        assertTrue(recoveryHint(other, true).contains("nelua.json"))
        assertEquals("", recoveryHint(other, false))
    }
}
