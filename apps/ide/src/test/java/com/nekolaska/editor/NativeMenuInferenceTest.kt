package com.nekolaska.editor

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativeMenuInferenceTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = NativeCompletion()
    private val file by lazy { temp.newFile("main.lua") }
    private val config by lazy { temp.newFile("nelua.json") }

    private fun has(source: String, method: String, native: Boolean = true): Boolean {
        val settings = """{"appName":"Menu","packageName":"org.demo.menu","trustedJava":true,"experimentalSyncUi":$native}"""
        return engine.query(temp.root.path, file.path, source.replace("|", ""), source.indexOf('|'),
            overlays = mapOf(config to settings))?.rows.orEmpty().any { it.label.startsWith("$method(") }
    }

    @Test fun completeHookResolvesTheOriginalParameterBinding() {
        val complete = "function onCreateOptionsMenu(actions) return actions:findItem(1) end"
        val tokens = LuaBufferTokens.read(complete)
        val scopes = LuaScopes(tokens)
        val param = tokens.indexOfFirst { it.text == "actions" }
        val use = tokens.indexOfLast { it.text == "actions" }
        assertEquals(param, scopes.binding(use))
        val analysis = com.nekolaska.language.NeLuaSource.analyze(complete)
        val catalog = JavaCatalog()
        assertTrue("Menu.findItem", catalog.members("android.view.Menu", false).any { it.name == "findItem" })
        assertEquals("android.view.Menu", LuaJavaReceiver(tokens, scopes, catalog, lazy { true }, analysis).resolve(use)?.name)
    }

    @Test fun menuTypesFollowTheDeclarationAndCurrentProjectMode() {
        val create = "function onCreateOptionsMenu(actions) return actions:findIt| end"
        val select = "function onOptionsItemSelected(choice) return choice.getItemI| end"
        assertTrue(has(create, "findItem"))
        assertTrue(has(select, "getItemId"))
        assertTrue(has("import 'android.widget.TextView' as Label\n$select", "getItemId"))
        assertFalse(has(create, "findItem", native = false))
        assertFalse(has(select, "getItemId", native = false))
        assertFalse(has(create.replace("onCreateOptionsMenu", "onOptionsItemSelected"), "findItem"))
        assertTrue(has("function onCreateOptionsMenu(m) end\n$select", "getItemId"))
        assertTrue(has("function onOptionsItemSelected(item) do local item={} end return item:getItemI| end", "getItemId"))
    }

    @Test fun unfinishedMembersKeepTheParameterAndLaterWrites() {
        for (source in listOf("function onCreateOptionsMenu(menu) menu:ad|",
                "function onCreateOptionsMenu(m) m.ad| end", "function onCreateOptionsMenu(m) m.ad|"))
            assertTrue(source, has(source, "add"))
        assertTrue(has("function onOptionsItemSelected(x) return x:getItemI|", "getItemId"))
        assertFalse(has("function onCreateOptionsMenu(m) m.ad|; m={} end", "add"))
    }

    @Test fun onlyUnshadowedFixedAritySynchronousGlobalDeclarationsQualify() {
        val name = "onOptionsItemSelected"
        val hook = "function $name(x) return x.getItemI| end"
        for (source in listOf("local $hook", "async $hook", "local $name\n$hook", "local _ENV={}\n$hook",
                "function t.$name(x) return x.getItemI| end", "function t:$name(x) return x.getItemI| end",
                "do $hook end", "local function nested() $hook end", "if ok then $hook end",
                "$name = function(x) return x.getItemI| end", hook.replace("(x)", "(x,y)"),
                hook.replace("(x)", "(x,...)"), hook.replace("(x)", "()"),
                hook.replace("return", "local x={} return"), hook.replace("return", "x={} return"),
                "$hook\n$name=nil", "$hook\nfunction $name(other) end"))
            assertFalse(source, has(source, "getItemId"))
    }
}
