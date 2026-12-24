package com.nekolaska.ide

import com.nekolaska.editor.EditorDiagnostics
import com.nekolaska.editor.NeLuaRun
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProblemRowsTest {
    private val root = File("project")
    private val file = root.resolve("main.lua")

    @Test fun onlyTheLatestCommitMayPositionTheSameOpenPanelAndRun() {
        val submitted = ProblemRows.Submission(8, 3, 7)
        assertTrue(submitted.current(8, 3, 7, true))
        assertFalse(submitted.current(9, 3, 7, true))
        assertFalse(submitted.current(8, 3, 7, false))
        assertFalse(submitted.current(8, 4, 7, true))
        assertFalse(submitted.current(8, 3, 8, true))
        assertFalse(submitted.current(8, 3, null, true))
    }

    @Test fun identicalLabelsDoNotTransferNavigationBetweenSourcesOrLaunches() {
        val hit = NeLuaRun.Location(file.path, 1, null, 0)
        fun data(location: NeLuaRun.Location?) = ProblemRows("", listOf(ProblemRows.Row("#1", "same", location)))
        val old = data(hit).rows
        assertSame(old.single(), data(hit).outputRows(old, 1L, 1L).single())
        assertNotSame(old.single(), data(hit).outputRows(old, 1L, 2L).single())
        assertNull(data(null).outputRows(old, 1L, 1L).single().location)
        val other = data(hit.copy(path = root.resolve("other.lua").path)).rows
        val anchor = ProblemRows.Anchor(old.single(), -9, null, false)
        assertNull(anchor.indexIn(other, null))
        assertEquals(1 to -9, anchor.position(other + old, null))
        assertNull(anchor.position(old, 1L))
    }

    @Test fun onlyTheCurrentStructuredSuggestionMayEditItsOwnFile() {
        val fix = EditorDiagnostics.Fix(4, "titel", "title", "改为 title")
        val issue = EditorDiagnostics.Problem(4, "L1:5    未知字段", fix = fix)
        val row = ProblemRows.file(file, listOf(issue)).rows.single()
        assertSame(fix, row.currentFix(file, listOf(issue)))
        assertNull(row.currentFix(file, listOf(issue.copy(fix = fix.copy()))))
        assertNull(row.currentFix(file, listOf(issue.copy(offset = 2))))
        assertNull(row.currentFix(root.resolve("other.lua"), listOf(issue)))
        assertNull(row.currentFix(file, null))
        assertNull(ProblemRows.file(file, listOf(issue.copy(fix = null))).rows.single().fix)
    }

    @Test fun previewUsesTheEditRangeAndRejectsStaleOrSplitText() {
        val source = "-- 😀\r\nif ok then"
        val insert = EditorDiagnostics.Fix(source.length, "", "\r\nend", "补充 end")
        assertEquals("if ok then" to "if ok then\r\nend", insert.preview(source))
        assertNull(insert.copy(start = 4).preview(source))
        assertNull(insert.copy(start = 6).preview(source))
        assertNull(insert.copy(start = Int.MAX_VALUE).preview(source))
        val replace = EditorDiagnostics.Fix(source.indexOf("ok"), "ok", "ready", "替换")
        assertEquals("if ok then" to "if ready then", replace.preview(source))
        assertNull(replace.preview(source.replace("ok", "no")))
        assertEquals("if ok then" to "if  then", replace.copy(replacement = "").preview(source))
    }

    @Test fun initializerPreviewKeepsTrailingCommentAndNeverChangesTheSource() {
        val source = "local value = nil -- note\r\nprint(value)"
        val fix = EditorDiagnostics.Fix(source.indexOf(" = nil"), " = nil", "", "移除初始化")
        val issue = EditorDiagnostics.Problem(source.indexOf('='), "L1:13    多余的初始化", fix = fix)
        val row = ProblemRows.file(file, listOf(issue)).rows.single()
        assertEquals("local value = nil -- note" to "local value -- note",
            row.currentFix(file, listOf(issue))?.preview(source))
        assertNull(fix.preview(source.replace("nil", "123")))
        assertNull(row.currentFix(file, listOf(issue.copy(fix = fix.copy()))))
    }

    @Test fun fileOffsetsStayInUtf16AndEmptyInputErrorsRemainVisible() {
        val offset = "-- 😀\n".length
        val data = ProblemRows.file(file, listOf(
            EditorDiagnostics.Problem(0, "空输入", error = true),
            EditorDiagnostics.Problem(offset, "L2:1    不存在    其他信息")
        ))
        assertEquals("空输入", data.rows.first().detail)
        assertEquals(1, data.errors)
        assertEquals(2, data.locations)
        assertEquals("L2:1", data.rows.last().label)
        assertEquals("不存在    其他信息", data.rows.last().detail)
        assertEquals(offset, data.rows.last().location?.offset)
    }

    @Test fun onlyStructuredTargetsNavigateAndMembersBelongToCallSite() {
        val hit = NeLuaRun.Location(root.resolve("lib/a.lua").path, 2, "v1", 8)
        val member = EditorDiagnostics.MissingMember(18, 4, "load", "lib/a.lua")
        val report = "outside.lua:6：message\n../m.lua:1：用户的 · 和 •"
        val data = ProblemRows.project(root, file, report, hit, "有误", listOf(member))
        assertEquals(2, data.locations)
        assertEquals(1, data.errors)
        val rows = data.rows
        assertSame(hit, rows.first().location)
        assertEquals("lib/a.lua:2", rows.first().label)
        assertEquals(NeLuaRun.Location(file.path, 4, null, 18), rows[1].location)
        assertNull(rows.last().location)
        assertEquals(report, rows.last().detail)
        assertNull(ProblemRows.project(root, file, report, null, null, emptyList()).rows.single().location)
    }

    @Test fun draftRequiresIdenticalBytesAndDiskHistoryRequiresCleanVersion() {
        val old = "local a = '😀'"
        val disk = NeLuaRun.Location(file.path, 1, "v1", 5)
        val draft = disk.copy(draft = NeLuaRun.fingerprint(old))
        assertTrue(locationMatches(draft, old, true, "v1"))
        assertFalse(locationMatches(draft, old.replace('a', 'b'), true, "v1"))
        assertTrue(locationMatches(draft, old, false, "saved"))
        assertTrue(locationMatches(disk, old, false, "v1"))
        assertFalse(locationMatches(disk, old, true, "v1"))
        assertFalse(locationMatches(disk, old, false, "v2"))
    }
}
