package com.nekolaska.ktx.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LuaConfigParserTest {
    @Test fun literalStringLookupDistinguishesMissingFromShadowedOrChangedValues() {
        val source = "-- 😀\r\ntitle = '你好'"
        assertEquals(source.indexOf("title"), LuaConfigParser.stringDeclaration(source, "title", "你好"))
        assertNull(LuaConfigParser.stringDeclaration(source, "missing", "你好"))
        assertNull(LuaConfigParser.stringDeclaration("return {title='你好'}", "title", "你好"))
        for (code in listOf("title = 'old'", "title = compute()", "title = '你好'\ntitle = '你好'")) {
            assertThrows(IllegalArgumentException::class.java) {
                LuaConfigParser.stringDeclaration(code, "title", "你好")
            }
        }
    }
}
