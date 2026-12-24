package com.nekolaska.ide

import com.nekolaska.editor.NeLuaRun
import com.nekolaska.language.RunDiagnostic
import org.junit.Assert.*
import org.junit.Test

class EditorOutputTest {
    private val log = EditorOutput()
    private val target = NeLuaRun.Location("src/lib.lua", 8, "v1", 34)

    @Test fun navigationPreservesOtherHitsButNeverRevivesEditedSources() {
        val id = log.start(false, 1)
        val other = target.copy(path = "src/other.lua")
        log.append(id, "a", target)
        log.append(id, "b", other)
        log.followNavigation(1, 2)
        log.followNavigation(2, 3)
        assertEquals(listOf(target, other), log.snapshot(3).rows.map { it.location })
        log.invalidate()
        log.followNavigation(3, 4)
        assertTrue(log.snapshot(4).rows.all { it.location == null })
    }

    @Test fun detachedPanelReceivesNoCallsButSessionKeepsFilterAndEvents() {
        val id = log.start(false, 8)
        var updates = 0
        log.changed = { updates++ }
        val page = log.connect(id, true, true) { target }
        assertTrue(log.launching)
        assertThrows(IllegalStateException::class.java) { log.connect(id, true, true) { null } }
        page.ready(); page.ready()
        assertEquals(1, updates)
        log.leftEditor()
        assertFalse(log.launching)
        log.changed = null
        log.applyFilter(id, EditorOutput.Filter(errorsOnly = true))
        val issue = RunDiagnostic.at("callback", "lib.lua", 8)
        page.problem(issue, false); page.problem(issue, false)
        assertEquals(1, updates)
        assertEquals(2, log.snapshot(8).rows.count { it.location == target })
        log.changed = { updates++ }
        page.ended(); page.ended(); page.log("late"); page.problem(issue, true)
        assertEquals(2, updates)
        log.applyFilter(id, EditorOutput.Filter())
        assertEquals(listOf("页面已就绪", "callback", "callback", "运行结束"), log.snapshot(8).rows.map { it.detail })
    }

    @Test fun oldReceiverCannotWriteAfterRerunOrExit() {
        val first = log.connect(log.start(false, 1), true, false) { fail("stale lookup"); null }
        val second = log.connect(log.start(false, 1), true, false) { target }
        val error = RunDiagnostic.at("startup", "lib.lua", 8)
        first.ready(); first.problem(error, false); first.ended()
        assertTrue(log.launching)
        second.problem(error, true); second.ended()
        assertFalse(log.launching)
        assertEquals("startup", log.snapshot(1).rows.single().detail)
        val last = log.connect(log.start(false, 2), true, false) { null }
        log.disconnect()
        last.log("late"); last.ready(); last.ended()
        assertTrue(log.snapshot(2).rows.isEmpty())
    }

    @Test fun phaseLabelsKeepLocationFilteringAndLateReplyProtection() {
        val id = log.start(false, 3)
        log.append(id, "页面已就绪")
        log.append(id, "callback", target, failure = EditorOutput.Failure.CALLBACK)
        log.append(id, "运行结束")
        log.applyFilter(id, EditorOutput.Filter(errorsOnly = true))
        val row = log.snapshot(3).rows.single()
        assertTrue(row.label.contains("回调异常"))
        assertSame(target, row.location)
        assertNull(log.snapshot(4).rows.single().location)
        val next = log.start(false, 4)
        assertFalse(log.append(id, "late", failure = EditorOutput.Failure.CALLBACK))
        log.append(next, "failed", failure = EditorOutput.Failure.START)
        val failed = log.snapshot(4).rows.single()
        assertTrue(failed.error && failed.label.contains("启动失败"))
        assertNull(failed.location)
    }

    @Test fun contextAdviceIsScopedAndPreservesOriginalTrace() {
        val raw = "main.lua:2: public android.widget.Button(android.content.Context) java.lang.NullPointerException: " +
            "Attempt to invoke virtual method 'android.content.res.Resources android.content.Context.getResources()' on a null object reference"
        val detail = EditorOutput.startupDetail(raw, true, false)
        assertTrue(detail.contains("experimentalSyncUi") && detail.endsWith(raw))
        assertEquals(raw, EditorOutput.startupDetail(raw, true, true))
        assertEquals(raw, EditorOutput.startupDetail(raw, false, false))
        val unrelated = raw.replace("getResources", "getPackageName")
        assertEquals(unrelated, EditorOutput.startupDetail(unrelated, true, false))
    }

    @Test fun openingOutputBeforeAnyRunDoesNotInventALaunch() {
        assertNull(log.rerunPack)
        assertTrue(log.snapshot(0).rows.isEmpty())
        assertEquals("尚无运行或打包输出", log.snapshot(0).title)
        assertEquals(0L, log.run)
    }

    @Test fun rerunRemembersOnlyTheActionAndOldSourcesCannotNavigate() {
        val old = log.start(true, 3)
        log.append(old, "failed", target)
        log.invalidate()
        assertEquals(true, log.rerunPack)
        assertNull(log.snapshot(3).rows.single().location)
        val fresh = log.start(requireNotNull(log.rerunPack), 4)
        assertTrue(log.snapshot(4).rows.isEmpty())
        assertFalse(log.append(old, "late", target))
        log.append(fresh, "new", target, sourceLog = true)
        assertSame(target, log.snapshot(4).rows.single().location)
        log.start(false, 4)
        log.invalidate()
        assertEquals(false, log.rerunPack)
    }

    @Test fun sourceLogsNavigateWithoutEnteringErrorFiltersOrInterceptingErrorFocus() {
        val id = log.start(false, 1)
        log.append(id, "print", target, sourceLog = true)
        val before = log.snapshot(1).rows
        assertFalse(before.single().error)
        assertSame(target, before.single().location)
        log.append(id, "failure", target, error = true)
        log.append(id, "finished")
        val after = log.snapshot(1).rows
        assertEquals(1, EditorOutput.focus(before, after, reset = false, following = false))
        assertEquals(1, EditorOutput.focus(after, after, reset = true, following = true))
        assertEquals("print\nfailure\nfinished", EditorOutput.copyText(after))
        log.append(id, "more")
        assertNull(EditorOutput.focus(after, log.snapshot(1).rows, reset = false, following = true))
        log.applyFilter(id, EditorOutput.Filter(errorsOnly = true))
        assertEquals("failure", log.snapshot(1).rows.single().detail)
        log.applyFilter(id, EditorOutput.Filter("print"))
        assertNull(log.snapshot(2).rows.single().location)
        assertEquals(0, EditorOutput.focus(after, log.snapshot(2).rows, reset = true, following = false))
    }

    @Test fun priorLaunchCannotAppendToNewLogEvenAtSameRevision() {
        assertFalse(log.append(0, "no run"))
        val first = log.start(false, 4)
        assertTrue(log.append(first, "failure", target))
        val second = log.start(true, 4)
        assertTrue(second > first)
        assertFalse(log.append(first, "late", target))
        assertTrue(log.append(second, "done"))
        val result = log.snapshot(4)
        assertTrue(result.title.contains("打包输出 #$second"))
        assertEquals("done", result.rows.single().detail)
        assertNull(result.rows.single().location)
    }

    @Test fun staleRevisionPreservesDetailsButNeverLocations() {
        val id = log.start(false, 2)
        log.append(id, "src/lib.lua:8", error = true)
        log.append(id, "failed", target)
        val fresh = log.snapshot(2)
        assertNull(fresh.rows.first().location)
        assertSame(target, fresh.rows.last().location)
        assertTrue(fresh.rows.all { it.error })
        assertNull(log.snapshot(3).rows.last().location)
        log.invalidate()
        log.append(id, "late", target)
        val expired = log.snapshot(2)
        assertEquals("late", expired.rows.last().detail)
        assertTrue(expired.rows.all { it.location == null })
    }

    @Test fun filtersCombineWithoutRenumberingOrRestoringStaleLocations() {
        val id = log.start(false, 2)
        log.append(id, "error [Lua]")
        log.append(id, "other", error = true)
        log.append(id, "trace\n[Lua] failed", target)
        assertTrue(log.applyFilter(id, EditorOutput.Filter(" [lua] ", true)))
        val row = log.snapshot(2).rows.single()
        assertEquals("#3 错误  lib.lua:8", row.label)
        assertSame(target, row.location)
        log.invalidate()
        log.append(id, "[LUA] late", error = true)
        val stale = log.snapshot(2).rows
        assertTrue(stale.all { it.location == null })
        assertTrue(stale.first().label.endsWith("（位置已过期）"))
        assertEquals("trace\n[Lua] failed\n[LUA] late", EditorOutput.copyText(stale))
        log.applyFilter(id, EditorOutput.Filter("absent"))
        assertTrue(log.snapshot(2).rows.isEmpty())
        log.applyFilter(id, EditorOutput.Filter())
        assertEquals(4, log.snapshot(2).rows.size)
    }

    @Test fun separatorsInUserOutputAndPathsAreNeverRewritten() {
        val id = log.start(false, 1)
        val text = "用户内容 · demo • value"
        val location = target.copy(path = "lib/α·β.lua")
        log.append(id, text, location, sourceLog = true)
        val row = log.snapshot(1).rows.single()
        assertEquals("#1  α·β.lua:${target.line}", row.label)
        assertSame(location, row.location)
        assertEquals(text, EditorOutput.copyText(listOf(row)))
    }

    @Test fun newLaunchResetsFilterAndReportCopiesKeepBothHeaderLines() {
        val old = log.start(false, 1)
        log.applyFilter(old, EditorOutput.Filter(errorsOnly = true))
        val id = log.start(true, 1)
        assertFalse(log.applyFilter(old, EditorOutput.Filter("late")))
        val digest = "0123456789abcdef".repeat(4)
        val report = "自动混合编译\n用户代码 SHA-256  $digest\n详情"
        log.append(id, report)
        val text = EditorOutput.copyText(log.snapshot(1).rows)
        assertEquals(report, text)
        assertEquals(digest, EditorOutput.digest(text))
        assertNull(EditorOutput.digest("prefix\n$text"))
        assertNull(EditorOutput.digest(text.replace(digest, digest.dropLast(1))))
    }

    @Test fun countAndTextBudgetsRetainMostRecentEventsWithoutSplittingPairs() {
        val id = log.start(false, 1)
        repeat(EditorOutput.MAX_EVENTS + 1) { log.append(id, it.toString()) }
        val short = log.snapshot(1)
        assertEquals(EditorOutput.MAX_EVENTS, short.rows.size)
        assertEquals("1", short.rows.first().detail)
        val text = "a".repeat(EditorOutput.MAX_EVENT_UNITS - 2) + "😀x"
        repeat(20) { log.append(id, text) }
        val long = log.snapshot(1)
        assertTrue(long.rows.sumOf { it.detail.length } <= EditorOutput.MAX_UNITS)
        assertTrue(long.rows.last().detail.endsWith("a…"))
        assertTrue(long.rows.size < 20)
    }
}
