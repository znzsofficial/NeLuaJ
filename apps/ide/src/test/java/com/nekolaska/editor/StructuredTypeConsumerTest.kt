package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import org.junit.Assert.*
import org.junit.Test

class StructuredTypeConsumerTest {
    @Test fun javaTailKeepsCompositeSlotsWithoutScoringThemAsScalars() {
        for (type in listOf("String[]", "Map<String,Int>", "(Int)->(String)", "Int?")) {
            val code = "import 'java.lang.Math' as M\nlocal function pair(): ($type,Boolean) return read() end\nreturn M.max(pair())"
            val issue = EditorChecks.inspect(code, NeLuaSource.analyze(code)).single { "Java 重载" in it.message }
            assertTrue("$type: ${issue.message}", "第 2 个参数" in issue.message)
        }
    }

    @Test fun safeCompletionUsesOnlyTheNamedSlotAsARow() {
        val engine = NativeCompletion()
        val head = "type Row = { name:String }\nlocal function get(): (Row?,Row[]?,Map<String,Row>?) return read() end\n" +
            "local item,rows,index=get()\n"
        fun suggestsName(receiver: String): Boolean {
            val code = head + "return $receiver?.na"
            return engine.query("", "main.lua", code, code.length)?.rows.orEmpty().any { it.label == "name" }
        }
        assertTrue(suggestsName("item"))
        assertFalse(suggestsName("rows"))
        assertFalse(suggestsName("index"))
    }
}
