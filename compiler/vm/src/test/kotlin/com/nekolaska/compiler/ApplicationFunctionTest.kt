package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.editor.LuaLocalLowering
import com.nekolaska.language.PhoneBundle
import org.junit.Assert.*
import org.junit.Test
import org.luajvm.core.LuaFunction
import org.luajvm.core.LuaValue
import org.luajvm.vm.LuaPlatform

class ApplicationFunctionTest {
    @Test fun rejectKnownWrongArgumentBeforeChoosingBackend() {
        val code = "local function add(a: Int, b: Int) return a+b end\nreturn add(1,'2')"
        val result = Preparation.prepare(code, Dialect.APPLICATION)
        assertNull(result.input)
        assertEquals(code.indexOf("'2'"), result.issue?.offset)
        assertTrue(result.issue!!.message.contains("第 2 个参数 b"))
        assertNotNull(Preparation.prepare(code.replace("'2'", "2"), Dialect.APPLICATION).input)
    }

    @Test fun applicationNumbersPreserveHexadecimalBitsAndFloatExponents() {
        val source = "return 0xFe+2, 0xffffffffffffffff, 0x10000000000000001, 0x1.8p+1, 0x1.8"
        val input = Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals
        val values = (input.body.single() as Statement.Exit).values
        assertEquals("-1", (values[1] as Value.Constant).spelling)
        assertEquals("1", (values[2] as Value.Constant).spelling)
        val compiled = LuaCompiler.compile("hex.lua", source, Dialect.APPLICATION) as LuaCompiler.Compiled
        val g = LuaPlatform.bareGlobals()
        try {
            val fn = g.loadBytes(compiled.bytecode(), "@hex.lua", "b", g).arg1() as LuaFunction
            val result = g.invoke(fn, LuaValue.NONE)
            assertEquals(listOf(256L, -1L, 1L), (1..3).map { result.arg(it).tolong() })
            assertEquals(3.0, result.arg(4).todouble(), 0.0)
            assertEquals(1.5, result.arg(5).todouble(), 0.0)
        } finally { g.close() }
        for (bad in listOf("0x", "0x1p", "0x1g", "3f", "2D", "0x.p0"))
            assertNull(bad, Preparation.prepare("return $bad", Dialect.APPLICATION).input)
    }

    @Test fun variadicFunctionsPreserveTailAndRejectCrossClosureReads() {
        val source = """
            --!nelua
            local function pack(head: Int = 1, ...)
                local list = {...}
                return head, list[2], (...), ...
            end
            local t = {}
            function t:run(...) return pack(nil, ...) end
            return t:run(false, 42, nil)
        """.trimIndent()
        val compiled = LuaCompiler.compile("args.lua", source, Dialect.APPLICATION)
        assertTrue(compiled.toString(), compiled is LuaCompiler.Compiled)
        val lowered = requireNotNull(LuaLocalLowering.lower(source, Dialect.APPLICATION).code)
        val phone = PhoneBundle.compile(mapOf("main.lua" to "return 1".toByteArray(), "args.lua" to lowered.toByteArray()))
        assertArrayEquals((compiled as LuaCompiler.Compiled).bytecode(), phone.getValue("assets/args.luac"))
        val g = LuaPlatform.bareGlobals()
        try {
            val fn = g.loadBytes(phone.getValue("assets/args.luac"), "@args.lua", "b", g).arg1() as LuaFunction
            val result = g.invoke(fn, LuaValue.NONE)
            assertEquals(6, result.narg())
            assertEquals(1L, result.arg(1).tolong())
            assertEquals(42L, result.arg(2).tolong())
            assertEquals(LuaValue.FALSE, result.arg(3))
            assertEquals(LuaValue.FALSE, result.arg(4))
            assertEquals(42L, result.arg(5).tolong())
            assertTrue(result.arg(6).isnil())
        } finally { g.close() }
        assertNull(Preparation.prepare("return ...", Dialect.LOCAL_PLUS).input)
        for (bad in listOf("return function() return ... end",
                "return function(...) return function() return ... end end",
                "--!nelua\ntry return ... finally end",
                "--!nelua\nreturn function(...) try return ... finally end end")) {
            assertNull(bad, Preparation.prepare(bad, Dialect.APPLICATION).input)
        }
    }

    @Test fun variadicTupleIsLiveOnlyWhenUsedAfterSuspension() {
        val source = "--!nelua\nlocal async function f(...) local v = await('key') return v,... end"
        val input = Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals
        assertEquals(listOf(source.indexOf("...")), input.metadata.liveAcross.single().locals)
    }

    @Test fun forwardDeclarationsShareCellsAcrossMutualRecursion() {
        val source = """
            --!nelua
            local even, odd
            function even(n)
                if n == 0 then return 1 end
                return odd(n - 1)
            end
            function odd(n)
                if n == 0 then return 0 end
                return even(n - 1)
            end
            return even(4) * 10 + odd(4)
        """.trimIndent()
        val input = Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals
        val ids = (input.body.first() as Statement.Declare).symbols
        for (i in 0..1) {
            val assignment = input.body[i + 1] as Statement.AssignList
            assertEquals(ids[i], (assignment.targets.single() as Destination.Slot).symbol)
            assertEquals(listOf(ids[1 - i]), (assignment.values.single() as Value.Lambda).captures)
        }
        val result = LuaCompiler.compile("forward.lua", source, Dialect.APPLICATION)
        assertTrue(result.toString(), result is LuaCompiler.Compiled)
        val g = LuaPlatform.bareGlobals()
        try {
            val fn = g.loadBytes((result as LuaCompiler.Compiled).bytecode(), "@forward.lua", "b", g).arg1() as LuaFunction
            assertEquals(10L, g.invoke(fn, LuaValue.NONE).arg1().tolong())
        } finally { g.close() }
    }

    @Test fun nestedDeclarationWritesOuterSlotWithoutCapturingItInTheAssignedFunction() {
        val source = "local f local function install() function f() return 1 end end"
        val input = Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals
        val install = input.body.last() as Statement.LocalFunction
        val id = (input.body.first() as Statement.Declare).symbols.single()
        assertEquals(listOf(id), install.captures)
        val assignment = install.body.single() as Statement.AssignList
        assertEquals(id, (assignment.targets.single() as Destination.Slot).symbol)
        assertTrue((assignment.values.single() as Value.Lambda).captures.isEmpty())
    }

    @Test fun declarationDoesNotCreateGlobalsOrExtendLocalPlus() {
        for (code in listOf("function f() end", "do local f end function f() end",
                "function print() end", "function f() end local f")) {
            assertNull(code, Preparation.prepare(code, Dialect.APPLICATION).input)
        }
        assertNull(Preparation.prepare("local f function f() end", Dialect.LOCAL_PLUS).input)
    }
}
