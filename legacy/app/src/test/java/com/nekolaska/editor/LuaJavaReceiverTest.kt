package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.editor.LuaJavaReceiver.Target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LuaJavaReceiverTest {
    private val fileClass = Target("java.io.File", true)
    private val fileObject = Target("java.io.File", false)
    private val activity = Target("com.androlua.LuaActivity", false)

    private fun receiver(code: String): Target? {
        val tokens = LayoutSource.sourceTokens(code)
        val index = tokens.indexOfFirst { it.text == "__member" } - 2
        check(index >= 0)
        return LuaJavaReceiver(tokens, LuaScopes(tokens)).resolve(index)
    }

    private fun reject(vararg samples: String) {
        for (code in samples) assertNull(code, receiver(code))
    }

    @Test fun importsResolveByBindingIncludingAliasesAndLists() {
        assertEquals(fileClass, receiver("import 'java.io.File'; File.__member"))
        assertEquals(fileClass, receiver("import F 'java.io.File'; F.__member"))
        assertEquals(fileClass, receiver("import 'java.io.Reader', 'java.io.File'; File.__member"))
        assertEquals(Target("android.os.Build\$VERSION", true),
            receiver("import V 'android.os.Build\$VERSION'; V.__member"))
        reject("import 'java.io.*'; File.__member", "import F 'java.io.File'; File.__member",
            "import 'java.io.File'; import 'other.File'; File.__member",
            "import F 'java.io.File'; import F 'other.File'; F.__member")
    }

    @Test fun explicitBindClassSupportsLiteralCallsAndTheLocalBridgeAlias() {
        for (expr in listOf("luajava.bindClass('java.io.File')", "bindClass 'java.io.File'",
                "luajava.bindClass 'java.io.File'")) {
            assertEquals(expr, fileClass, receiver("local F = $expr; F.__member"))
        }
        assertEquals(fileClass, receiver("local bindClass = luajava.bindClass\n" +
            "local F = bindClass 'java.io.File'\nF.__member"))
        reject("local F = bindClass(name); F.__member",
            "local F = bindClass('java.io.' .. name); F.__member",
            "local F = bindClass('java.io.File', other); F.__member",
            "local F = bindClass('File'); F.__member",
            "local F = luajava.bindClass('java.io.File') or fake; F.__member")
    }

    @Test fun constructorAndNewInstanceReturnObjectsOnlyForDirectCalls() {
        val head = "import F 'java.io.File'; "
        for (expr in listOf("F(pathFor(a, b))", "luajava.newInstance('java.io.File', pathFor(a, b))")) {
            assertEquals(expr, fileObject, receiver(head + "local f = $expr\nf:__member()"))
            assertEquals(expr, fileObject, receiver(head + "$expr.__member"))
        }
        reject(head + "local f = F(path).parent; f.__member",
            head + "local f = F(path) and other; f.__member",
            head + "local f = F.create(path); f.__member",
            head + "obj.F(path).__member", head + "(F).__member",
            head + "local f = luajava.newInstance(prefix .. 'File', path); f.__member")
    }

    @Test fun localShadowsDoNotEscapeButCapturedWritesInvalidateTheBinding() {
        val head = "import F 'java.io.File'; "
        assertEquals(fileObject, receiver(head + "local f = F('a'); " +
            "do local f = {}; f = fake end; function show() return f.__member end"))
        reject(head + "local function show(F) return F.__member end",
            head + "do local F = {}; F.__member end", head + "obj.F.__member",
            head + "F = replacement; F.__member", head + "local f = F(path); f.__member; " +
                "function reset() f = nil end", head + "local f = F(path); f, x = other(); f.__member")
    }

    @Test fun followWholeJavaExpressionsThroughFactoriesAliasesAndAssignments() {
        val header = "import F 'java.io.File'; local f=F('x'); "
        for (suffix in listOf(
            "local p=F('x').getAbsoluteFile(); local copy=p; copy.__member",
            "local function parent() return f.getParentFile() end; parent().__member",
            "local p; p=f.getAbsoluteFile(); p.__member",
            "local function forward(x) return x end; forward(f.getParentFile()).__member"
        )) assertEquals(suffix, fileObject, receiver(header + suffix))
        assertEquals(Target("java.io.PrintStream", false), receiver(
            "import S 'java.lang.System'; local function stream() return S.out end; stream().__member"))
        reject(header + "local p=fake or f.getParentFile(); p.__member",
            header + "local function parent() return f and f.getParentFile() end; parent().__member",
            header + "local function parent(f) return f.getParentFile() end; parent({}).__member",
            header + "local p=f.getName(); local copy=p; copy.__member",
            header + "local p=f.getParentFile(); p=nil; local copy=p; copy.__member")
    }

    @Test fun activityAndBridgeGlobalsRequireAnUnmodifiedEnvironment() {
        assertEquals(activity, receiver("activity.__member"))
        assertEquals(activity, receiver("this:__member()"))
        reject("function f(activity) activity.__member end", "local this = {}; this.__member",
            "activity = other; activity.__member", "obj.activity.__member",
            "local _ENV = env; this.__member", "_G[key] = other; activity.__member",
            "local luajava = other; local F = luajava.bindClass('java.io.File'); F.__member",
            "local bindClass = fake; local F = bindClass 'java.io.File'; F.__member",
            "luajava.bindClass = fake; local F = luajava.bindClass('java.io.File'); F.__member",
            "luajava[key] = other; luajava.newInstance('java.io.File').__member")
    }
}
