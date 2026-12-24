package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class IpairsCompletionTest {
    @Test fun scopeCandidateUsesIteratorEvidenceOnlyForStableLists() {
        val engine = NativeCompletion()
        fun type(extra: String): String? {
            val source = "local names={'Ada','Lin'}\n$extra\nfor i,person in ipairs(names) do print(per) end"
            val caret = source.lastIndexOf("per") + 3
            return engine.query("", "main.lua", source, caret)!!.rows.single { it.label == "person" }.valueType
        }
        assertEquals("string", type(""))
        assertNull(type("local ipairs=other"))
        assertNull(type("names[1]=false"))
    }
}
