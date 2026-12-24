package com.nekolaska.ide

import com.nekolaska.editor.NativeCompletion
import com.nekolaska.editor.NativeCompletionCatalog
import com.nekolaska.language.TaskApi
import com.nekolaska.ui.LuaUi
import java.lang.reflect.Modifier
import org.junit.Assert.*
import org.junit.Test

class HostHintsTest {
    @Test fun workerHintsRequireALiteralKeyAndTheHostTaskNamespace() {
        val engine = NativeCompletion()
        fun query(code: String) = ("--!nelua\n" + code).let {
            engine.query("", "main.lua", it, it.length - 1)?.rows.orEmpty()
        }
        val hint = query("local job = Task.request('worker', )").single()
        assertEquals("module", hint.active)
        assertTrue("jobs/add.lua" in hint.detail)
        assertEquals("...", query("local job = Task.request('other', )").single().active)
        assertFalse(query("local Task={}\nlocal job = Task.request('worker', )").any { it.active == "module" })
        assertEquals("callback", query("xTask(work, )").single().active)
        assertFalse(query("local xTask = print\nxTask(work, )").any { "Task.background" in it.detail })
    }

    @Test fun drawingAndColorRolesAreDiscoverable() {
        for ((prefix, keyword) in mapOf("ui.draw" to "canvas", "ui.themeC" to "primaryContainer")) {
            val text = "--!nelua\nlocal result = $prefix"
            val rows = NativeCompletion().query("", "main.lua", text, text.length)!!.rows
            assertTrue(prefix, rows.any { keyword in it.detail })
        }
    }

    @Test fun loadlayoutDescribesTheOutputTableAndAuthorization() {
        val engine = NativeCompletion()
        val source = "--!nelua\nlocal root = ui.loadl"
        val row = engine.query("", "main.lua", source, source.length)!!.rows
            .single { it.label == "loadlayout(layout, views)" }
        assertTrue("experimentalSyncUi" in row.detail && "trustedJava" in row.detail)
        val call = source + "ayout(layout, )"
        assertEquals("views", engine.query("", "main.lua", call, call.length - 1)!!.rows.single().active)
    }

    @Test fun inflateIsDiscoverableWithItsLayoutArgument() {
        val engine = NativeCompletion()
        val source = "--!nelua\nlocal views = ui.inf"
        val row = engine.query("", "main.lua", source, source.length)!!.rows
            .single { it.label == "inflate(layout)" }
        assertTrue(row.detail.contains("ID"))
        val call = source + "late()"
        assertEquals("layout", engine.query("", "main.lua", call, call.length - 1)!!.rows.single().active)
    }

    @Test fun viewCommandsAndPopupAgreeOnNamesAndArity() {
        // post and close belong to the Java host's dispatcher and lifetime management.
        val commands = LuaUi::class.java.declaredMethods.filter {
            Modifier.isPublic(it.modifiers) && !it.isSynthetic && it.name !in setOf("post", "close")
        }.map { it.name to it.parameterCount }.toSet()
        val hints = NativeCompletionCatalog.signatures.getValue("ui").map { (member, label) ->
            val params = label.substringAfter('(').substringBeforeLast(')')
            member to if (params.isBlank()) 0 else params.split(", ").size
        }.toSet()
        assertEquals(commands, hints)
    }

    @Test fun acceptingACallCanImmediatelyShowItsFirstParameter() {
        val engine = NativeCompletion()
        for (item in TaskApi.entries) {
            if (item.signature.endsWith("()") || item == TaskApi.COMPAT) continue
            val source = "--!nelua\n${item.namespace}.${item.member}()"
            val rows = engine.query("", "main.lua", source, source.length - 1)?.rows
            if (item.nativeOnly) {
                assertFalse(source, rows.orEmpty().any { it.label == item.signature })
                continue
            }
            assertEquals(source, 1, rows?.singleOrNull { it.label == item.signature }?.index)
        }
    }
}
