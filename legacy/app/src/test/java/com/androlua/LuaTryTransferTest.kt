package com.androlua

import com.myopicmobile.textwarrior.common.Flag
import com.myopicmobile.textwarrior.common.LuaC as EditorLuaC
import com.myopicmobile.textwarrior.common.LuaParser as EditorLuaParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.luaj.LuaError
import org.luaj.compiler.DumpState
import org.luaj.lib.jse.JsePlatform
import java.io.ByteArrayOutputStream
import java.util.Base64

class LuaTryTransferTest {
    @Test fun editorLexerReportsExhaustedStackAsUnsuccessfulHighlighting() {
        var read = false
        val interruptedInput = object : CharSequence by "x" {
            override fun toString(): String {
                read = true
                throw StackOverflowError("Simulated highlighting failure")
            }
        }
        assertFalse(EditorLuaParser.lexer(interruptedInput, JsePlatform.sandboxGlobals(), Flag()))
        assertEquals(true, read)
    }

    @Test fun loopTransfersRunFinallyAndSurviveBytecodeDumpAndLoad() {
        val source = """
            local trace = {}
            for i = 1, 4 do
                try
                    if i == 1 then continue end
                    if i == 3 then break end
                    table.insert(trace, "body" .. i)
                finally
                    table.insert(trace, "finally" .. i)
                end
                table.insert(trace, "after" .. i)
            end
            return table.concat(trace, ",")
        """.trimIndent()
        val globals = JsePlatform.sandboxGlobals()
        val closure = globals.load(source, "@try-loop.lua").checkclosure()
        val expected = "finally1,body2,finally2,after2,finally3"
        assertEquals(expected, closure.call().checkjstring())

        val output = ByteArrayOutputStream()
        DumpState.dump(closure.c, output, true)
        val fresh = JsePlatform.sandboxGlobals()
        assertEquals(expected, fresh.load(output.toByteArray().inputStream(), "@try-loop.luac", "b", fresh).call().checkjstring())

        // The editor runs its own compiler as users type; it should accept the same source.
        EditorLuaC.lexer(source, "@try-loop.lua", globals, Flag())
    }

    @Test fun nestedTriesRespectTheNearestLoopAndFinallyCanOverrideACatchTransfer() {
        val globals = JsePlatform.sandboxGlobals()
        val result = globals.load("""
            local trace = {}
            for i = 1, 4 do
                try
                    try
                        if i == 1 then error("caught") end
                        if i == 2 then
                            for j = 1, 3 do
                                if j == 1 then continue end
                                table.insert(trace, "loop" .. j)
                                break
                            end
                        end
                        if i == 3 then continue end
                    catch(e)
                        table.insert(trace, "caught")
                        continue
                    finally
                        table.insert(trace, "inner" .. i)
                    end
                    table.insert(trace, "after-inner" .. i)
                finally
                    table.insert(trace, "outer" .. i)
                    if i == 3 then break end
                end
                table.insert(trace, "after-outer" .. i)
            end
            return table.concat(trace, ",")
        """.trimIndent(), "@nested-try.lua").call().checkjstring()
        assertEquals("caught,inner1,outer1,loop2,inner2,after-inner2,outer2,after-outer2,inner3,outer3", result)
    }

    @Test fun aNormalFunctionIsStillABoundaryForLoopControl() {
        val source = """
            for i = 1, 2 do
                try
                    local function inner()
                        continue
                    end
                finally
                    local cleanup = true
                end
            end
        """.trimIndent()
        assertThrows(LuaError::class.java) { JsePlatform.sandboxGlobals().load(source, "@invalid-transfer.lua") }
    }

    @Test fun existingBytecodeAndOrdinaryReturnsStillWork() {
        // Dumped by the original Android JAR from:
        // local n=0; for i=1,3 do try n=n+i finally n=n+10 end end; return n
        val oldChunk = Base64.getDecoder().decode(
            "G0x1YVIAAAgEBAgEGZMNChoKAAAAAAAAAAAAAQkAAAAOAAAABQAAAG4AAECBAACAwQAAwQEAAIFBgADA4QAAAeUAAEIlAAIB" +
                "9X//wdd//oDgAQAAnwCAAB8AAAAEBAAAAAPdxQD+AAAAAAAAAAD+AAAAAAAAAAH+AAAAAAAAAAMAAAACAAAAAQAAAAEAAAIA" +
                "AAAFAAAABQCAAEUAAEANAAAACQCAAB8AAAAAAAAAAAAAAAIBAgEGAAAAAAAAAAAAAAAAAAAAAAAAAAEAAAABAAACAAAABAAAAA" +
                "UAQAANAAAACQCAAB8AAAAB/gAAAAAAAAAKAAAAAAAAAAEBAgAAAAAAAAAAAAAAAAAAAAAAAAABAQAAAAAAAAAAAAAAAAAAAAAA"
        )
        val globals = JsePlatform.sandboxGlobals()
        assertEquals(36, globals.load(oldChunk.inputStream(), "@legacy-loop.luac", "b", globals).call().checkint())
        val legacySource = "local n=0; for i=1,3 do try n=n+i finally n=n+10 end end; return n"
        val legacyOutput = ByteArrayOutputStream()
        DumpState.dump(globals.load(legacySource, "@legacy-loop.lua").checkclosure().c, legacyOutput, true)
        assertArrayEquals(oldChunk, legacyOutput.toByteArray())
        val values = globals.load("""
            local cleaned = 0
            local function oldReturn()
                try
                    return nil, 42
                finally
                    cleaned = cleaned + 1
                end
            end
            local a, b = oldReturn()
            return a == nil, b, cleaned
        """.trimIndent(), "@old-return.lua").invoke()
        assertEquals(true, values.arg(1).checkboolean())
        assertEquals(42, values.arg(2).checkint())
        assertEquals(1, values.arg(3).checkint())
    }
}
