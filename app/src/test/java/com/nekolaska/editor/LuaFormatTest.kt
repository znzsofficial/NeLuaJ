package com.nekolaska.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LuaFormatTest {
    @Test fun tabIndentPreservesLiteralsAndSelection() {
        val source = "if ok then\n  print('  x')\n  print(2)\nend"
        val expected = "if ok then\n\tprint('  x')\n\tprint(2)\nend"
        assertEquals(expected, LuaFormat.format(source, 4, 0, 0, true))
        assertEquals(source, LuaFormat.format(expected, 2))
        val start = source.indexOf("print")
        assertEquals(expected.replace("\tprint(2)", "  print(2)"),
            LuaFormat.format(source, 8, start, start + 1, true))
        assertEquals(expected.indexOf("x"), LuaFormat.mapOffset(source, expected, source.indexOf("x")))
    }

    @Test fun indentsNestedBlocksAndTablesWithoutExecutingTheChunk() {
        val source = "  function run(x)\nif x then\nreturn {\nvalue=x,\n }\n else\nerror('never')\n end\n end\nrun(false)"
        val expected = "function run(x)\n  if x then\n    return {\n      value = x,\n    }\n  else\n    error('never')\n  end\nend\nrun(false)"
        assertEquals(expected, LuaFormat.format(source, 2))
        assertEquals(expected, LuaFormat.format(expected, 2))
    }

    @Test fun keepsLongLiteralsEscapedNewlinesCommentsAndMixedLineEndingsIntact() {
        val comment = "   --[==[ if\r\n  elseif\n  ]==]  "
        val literal = "[=[中文😀\n \tend\n  ]=]"
        val quoted = "\"a\\\n   b\""
        val input = "\uFEFFdo\r\n$comment\r\nlocal t = $literal\n\tlocal s = $quoted  -- tail\r\n \t\rend\r"
        val expected = input.replace("local t", "  local t").replace("\tlocal s", "  local s")
        assertEquals(expected, LuaFormat.format(input, 2))
    }

    @Test fun supportsShortFunctionsAndLoopHeadersWithAndWithoutDo() {
        val source = "local show(items)\nfor item : items\nprint(item)\nend\nwhile ready do\nnextItem()\nend\nend\n"
        val expected = "local show(items)\n  for item : items\n    print(item)\n  end\n  while ready do\n    nextItem()\n  end\nend\n"
        assertEquals(expected, LuaFormat.format(source, 2))
    }

    @Test fun spacesCodeWithoutChangingStringsUnaryOperatorsAndLongComments() {
        val source = "local x,y=-1,2\nif x~=y then\nprint('a=b,c',x*-y,x<=y) -- x=y\nend"
        val expected = "local x, y = -1, 2\nif x ~= y then\n  print('a=b,c', x * -y, x <= y) -- x=y\nend"
        assertEquals(expected, LuaFormat.format(source, 2))
        assertEquals(expected, LuaFormat.format(expected, 2))
        assertEquals("local x = 1e-3\nx += 2", LuaFormat.format("local x=1e-3\nx+=2", 2))
        assertEquals("local a = -1 --[[ a,b ]]\nreturn a - -1",
            LuaFormat.format("local a=-1 --[[ a,b ]]\nreturn a- -1", 2))
    }

    @Test fun selectedLinesUseSurroundingDepthAndSkipTheExclusiveEndLine() {
        val source = "local a=0\r\ndo\r\nx='😀'\r\nprint(x,a)\r\nend"
        val left = source.indexOf("x=")
        val right = source.indexOf("print")
        val expected = source.replace("x=", "  x = ")
        assertEquals(expected, LuaFormat.format(source, 2, left + 1, right))
        assertEquals(expected.indexOf("😀"), LuaFormat.mapOffset(source, expected, source.indexOf("😀")))
        assertEquals(expected.indexOf("print"), LuaFormat.mapOffset(source, expected, right))
        assertEquals(LuaFormat.format(source, 2), LuaFormat.format(source, 2, right, right))
        assertNull(LuaFormat.format(source, 2, -1, right))
    }

    @Test fun refusesBrokenAmbiguousAndOversizedInputOrOutput() {
        for (text in listOf("do\nx()\n", "do\nlocal x =\nend", "return 'bad", "--[=[unfinished",
                "\u0000", "\u001bLua", "do\n\u00a0x()\nend", "--" + "字".repeat(44_000))) {
            assertNull(LuaFormat.format(text, 2))
        }
        assertNull(LuaFormat.format("return 1", 0))
        assertNull(LuaFormat.format("return 1", 17))
        val source = "do\n" + "f()\n".repeat(16) + "--" + "a".repeat(LuaSyntax.MAX_BYTES - 100) + "\nend"
        assertNull(LuaFormat.format(source, 16))
    }

    @Test fun mapsBothUtf16SelectionEdgesAndClampsInvalidBoundaries() {
        val before = " do\r\n\tprint('中文😀')\r\n    end\n"
        val after = "do\r\n    print('中文😀')\r\nend\n"
        assertEquals(after, LuaFormat.format(before, 4))
        fun move(offset: Int) = LuaFormat.mapOffset(before, after, offset)
        assertEquals(0, move(-1))
        assertEquals(after.indexOf("print"), move(before.indexOf("print")))
        assertEquals(after.indexOf("😀"), move(before.indexOf("😀") + 1))
        assertEquals(after.indexOf("')"), move(before.indexOf("')")))
        assertEquals(after.indexOf('\r'), move(before.indexOf('\n')))
        assertEquals(after.indexOf("end"), move(before.indexOf("end") - 1))
        assertEquals(after.length, move(Int.MAX_VALUE))
        // The offset between CRLF pairs is the empty line, not a split character.
        assertEquals(4, LuaFormat.mapOffset(" do\r\n\r\nend", "do\r\n\r\nend", 5))
    }
}
