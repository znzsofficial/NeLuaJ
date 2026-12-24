package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import org.junit.Assert.*
import org.junit.Test

class JavaInferenceTest {
    @Test fun knownLuaTailSlotsAreCheckedAtTheirProducer() {
        val head = math + "local function pair() return 1,false end local function none() end\n"
        val code = head + "return M.max(pair())"
        val issue = warnings(code).single()
        assertEquals(code.lastIndexOf("pair"), issue.start)
        assertTrue(issue.message, "第 2 个参数" in issue.message)
        assertTrue("数量" in warnings(head + "return M.max((pair()))").single().message)
        assertTrue("数量" in warnings(head + "return M.max(1,none())").single().message)
        assertTrue(warnings(head.replace("1,false", "1,2") + "return M.max(pair())").isEmpty())
        assertTrue(warnings(head + "return M.max(1,dynamic())").isEmpty())
    }

    private val math = "import 'java.lang.Math' as M\n"
    private fun warnings(code: String) = EditorChecks.inspect(code, NeLuaSource.analyze(code))
        .filter { "Java 重载" in it.message }

    @Test fun singleSignatureConvertsWithoutOverloadScoring() {
        val header = "import 'java.lang.Boolean' as B\n"
        for (call in listOf("B.parseBoolean(true)", "B.logicalAnd(1,true)", "B.logicalAnd(nil,true)"))
            assertTrue(call, warnings(header + "return " + call).isEmpty())
        assertEquals("false", warnings(math + "return M.max(1,false)").single().text)
    }

    @Test fun overloadsCheckCompleteCallsOnly() {
        for (arg in listOf("'2'", "false", "t.v")) {
            val code = math + "local t={v=false} return M.max(1,$arg)"
            val warning = warnings(code).single()
            assertEquals(code.lastIndexOf(arg), warning.start)
            assertTrue(warning.message.contains("第 2 个参数"))
        }
        assertTrue(warnings(math+"return M.max(1)").single().message.contains("数量"))
        for (call in listOf("M.max(1,2)", "M.max(1,unknown)", "M.max(get())", "M.max(1,2.5)",
            "M.max(1,...)")) assertTrue(call, warnings(math+"return "+call).isEmpty())
        assertTrue(warnings(math+"local M={} return M.max(false)").isEmpty())
    }

    @Test fun constructorsAndReturnedObjects() {
        val code = "import 'java.io.File' as F\nlocal parent=F('a').getParentFile()\n"
        assertTrue(warnings(code+"return parent.setReadable('bad')").single().message.contains("setReadable"))
        assertTrue(warnings(code+"return F(1,2,3,4)").single().message.contains("数量"))
        assertTrue(warnings(code+"return parent.setReadable(true)").isEmpty())
    }

    @Test fun javaTailIsOneValueButLuaTailCanExpand() {
        assertTrue(warnings(math + "return M.max(M.abs(1))").single().message.contains("数量"))
        val file = "import 'java.io.File' as F\nlocal f=F('x')\n"
        for (expression in listOf("f.exists()", "f:exists()", "f.getName()")) {
            val code = math + file + "return M.max(1,$expression)"
            assertEquals(expression, code.lastIndexOf(expression), warnings(code).single().start)
        }
        for (expression in listOf("M.abs(1)", "f.length()", "get()", "get{}", "get 'x'"))
            assertTrue(expression, warnings(math + file + "return M.max(1,$expression)").isEmpty())
    }

    @Test fun nilAndPlatformArraysRespectCoercion() {
        assertTrue(warnings(math + "return M.max(1,nil)").single().message.contains("第 2 个参数"))
        val head = "import 'java.util.Arrays' as A\n"
        assertTrue(warnings(head + "return A.sort(false)").single().message.contains("第 1 个参数"))
        for (arg in listOf("nil", "{1,2}", "'bytes'", "unknown"))
            assertTrue(arg, warnings(head + "return A.sort($arg)").isEmpty())
    }

    @Test fun sequenceFieldsShareEvidenceWithCompletion() {
        val head = "local list={{user={name='a'}},['1']=true}\n"
        val code = head+"return list[1].user.na"
        val rows = NativeCompletion().query("", "main.lua", code, code.length)!!.rows
        assertTrue(rows.any { it.label == "name" && it.detail.contains("string") })
        assertTrue(NeLuaSource.analyze(head+"local s:Int=list[1].user.name").issues.isNotEmpty())
        assertTrue(NeLuaSource.analyze(head+"local b:Boolean=list['1']").issues.isEmpty())
        assertTrue(NeLuaSource.analyze(head+"list[1].user.name=1 local s:Int=list[1].user.name").issues.isEmpty())
    }
}
