package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class ScopeCompletionTest {
    @Test fun instanceFieldsCoexistWithPrototypeMethods() {
        val head = "local P={save=function() end}\nP.__index=P\nlocal item=setmetatable({}, P)\nitem.title='hello'\n"
        val rows = query(head + "return item.|")!!.rows
        assertTrue(rows.any { it.label == "save()" })
        assertEquals("string", rows.single { it.label == "title" }.detail)
        for (extra in listOf("item[key]=1", "mutate(item)", "item.title=nil"))
            assertFalse(query(head + extra + "\nreturn item.|")?.rows.orEmpty().any { it.label == "title" })
    }

    @Test fun listenerArgumentsFollowTheSetterAndLexicalBinding() {
        val head = "import 'android.widget.Button' as Button\nlocal b=Button(ctx)\n"
        fun has(body: String, name: String) = query(head + body)?.rows.orEmpty().any { it.label.startsWith(name) }
        assertTrue(has("b.setOnClickListener(function(v) return v.setEn| end)", "setEnabled("))
        assertTrue(has("local function tap(v) return v.setEn| end\nb.setOnClickListener(tap)", "setEnabled("))
        assertTrue(has("local tap=function(v) return v.setEn| end\nlocal events={onClick=tap}\nb.setOnClickListener(events)", "setEnabled("))
        assertFalse(has("local function tap(v) return v.setEn| end\ntap({})\nb.setOnClickListener(tap)", "setEnabled("))
        assertTrue(has("b.setOnTouchListener({onTouch=function(v,e) return e.getAct| end})", "getAction("))
        assertFalse(has("b.setOnTouchListener({other=function(v,e) return e.getAct| end})", "getAction("))
        assertFalse(has("b.setOnClickListener(function(v) local v={} return v.setEn| end)", "setEnabled("))
    }

    @Test fun objectArrayElementsKeepTheirDeclaredReceiver() {
        val head = "import 'java.io.File' as F\nlocal files=F('dir').listFiles()\n"
        for (suffix in listOf("return files[1].getPa|", "local f=files[1]\nreturn f.getPa|", "return F('dir').listFiles()[1].getPa|"))
            assertTrue(suffix, query(head + suffix)?.rows.orEmpty().any { it.label == "getParentFile()" })
        assertFalse(query(head + "local files={} return files[1].getPa|")?.rows.orEmpty().any { it.label == "getParentFile()" })
    }

    @Test fun completionUsesDeepFactoryFieldsAndSharedLocalStores() {
        val fields = (1..80).joinToString(",") { "k$it=1" }
        val factory = "local function load() return {a={b={c={d={e={$fields}}}}}} end\nlocal t=load()\n"
        val rows = query(factory + "return t.a.b.c.d.e.k8|")!!.rows
        assertEquals("integer", rows.single { it.label == "k80" }.detail)
        val head = "local user={id=1}\nlocal profile=user\nprofile.name='Ada'\n"
        assertEquals("string", query(head + "return user.na|")!!.rows.single { it.label == "name" }.detail)
        assertEquals("boolean", query(head + "user.id=false\nreturn profile.i|")!!.rows.single { it.label == "id" }.detail)
        assertFalse(query(head + "profile.id=nil\nreturn user.i|")?.rows.orEmpty().any { it.label == "id" })
    }

    @Test fun literalFieldsFollowStoresAndBranchAgreement() {
        fun rows(body: String) = query("local t={x=1,keep=true}\n$body\nreturn t.|")?.rows.orEmpty()
        val joined = rows("if flag then t.x=false else t['x']=true end")
        assertEquals("boolean", joined.single { it.label == "x" }.detail)
        assertEquals("integer", rows("t.x=false t.x=2").single { it.label == "x" }.detail)
        assertEquals("boolean", rows("t.x=false t.y=t.x t.x=1").single { it.label == "y" }.detail)
        for (body in listOf("if flag then t.x=false end", "t.x=nil", "t.x=unknown()")) {
            val fields = rows(body)
            assertFalse(body, fields.any { it.label == "x" })
            assertTrue(body, fields.any { it.label == "keep" })
        }
        assertFalse(rows("t.x=false t[k]=1").any { it.label == "x" })
    }

    @Test fun factoryFieldsShareReturnSlotsAndEscapeRulesWithChecks() {
        val head = "local function load() return true,{profile={name='ok'},save=function() end} end\n" +
            "local ok,row=load()\n"
        fun fields(extra: String) = query(head + extra + "\nreturn row.profile.|")?.rows.orEmpty()
        assertEquals("string", fields("").single { it.label == "name" }.detail)
        assertEquals(head + "return row.save|()", insert(head + "return row.sa|()", "save()"))
        assertEquals("string", fields("local alias=row").single { it.label == "name" }.detail)
        for (extra in listOf("local alias=row mutate(alias)", "row[k]=other", "mutate(row)", "local p=row.profile", "row.profile.name=1")) {
            assertFalse(extra, fields(extra).any { it.label == "name" })
        }
        val factory = "local function make(flag) if flag then return {id=1, label='x'} end return {id=2,label=false} end\nlocal row=make(flag)\n"
        val rows = query(factory + "return row.|")!!.rows
        assertEquals("integer", rows.single { it.label == "id" }.detail)
        assertFalse(rows.any { it.label == "label" })
        val changed = factory + "local alias=row\nalias.id='edited'\nlocal other=make(flag)\n"
        assertEquals("string", query(changed + "return row.|")!!.rows.single { it.label == "id" }.detail)
        assertEquals("integer", query(changed + "return other.|")!!.rows.single { it.label == "id" }.detail)
        val multi = head + "local alias=row\nalias.title='ok'\nrow.copy=alias.title\n"
        assertEquals("string", query(multi + "return alias.co|")!!.rows.single { it.label == "copy" }.detail)
    }

    @Test fun inspectionNarrowsOnlyInsideTheGuard() {
        val text = "local n: Int? = get()\nif n ~= nil then print(n) end\nreturn n"
        val parses = mutableListOf<Boolean>()
        val doc = SourceSnapshot("main.lua", 1, text) { parses.add(it) }
        fun type(at: Int) = engine.query("", doc.path, text, at, inspect = true, snapshot = doc)?.rows?.single()?.valueType
        assertEquals("Int", type(text.indexOf("print(n)") + 7))
        assertEquals("Int?", type(text.indexOf("n:")))
        assertEquals("Int?", type(text.length))
        assertEquals(listOf(false), parses)
    }

    @Test fun typedScopeRecoveryKeepsOriginalDiagnosticsAndReplacementOffsets() {
        val text = "-- 🐾\r\nlocal count: Int? = get()\nif count then\n  co"
        val parses = mutableListOf<Boolean>()
        val doc = SourceSnapshot("main.lua", 1, text) { parses.add(it) }
        val rows = engine.query("", doc.path, text, text.length, snapshot = doc)?.rows.orEmpty()
        val count = rows.single { it.label == "count" }
        assertEquals("Int", count.valueType)
        val edit = requireNotNull(count.replacement)
        assertEquals(text.length - 2, edit.start)
        assertEquals(text.length, edit.end)
        assertTrue(doc.analysis.issues.isNotEmpty())
        assertEquals(listOf(false, true), parses)
    }

    @Test fun prefixUsesTheCandidatesOwnFlowAndLexicalIdentity() {
        val head = "local count: Int? = get()\nlocal country: String? = get()\n"
        fun type(code: String, name: String = "count") =
            query(head + code)!!.rows.single { it.label == name }.valueType
        val branch = "if count ~= nil then print(co|) end"
        assertEquals("Int", type(branch))
        assertEquals("String?", type(branch, "country"))
        assertEquals("Int?", type("if count then print(count) end return co|"))
        assertEquals("Int", type("if count == nil then return end return co|"))
        assertEquals("String?", type("if count then local count: String? = get() print(co|) end"))
        assertEquals("Int", type("count = 1; print(co|); count = nil"))
        assertEquals("Int?", type("count = 1; count = nil; print(co|)"))
    }

    @Test fun showsInferredTupleTypeAtAnIncompleteStatement() {
        val code = "local function pair() return true,'hello' end\nlocal ok,title=pair()\nti|"
        assertEquals("string", query(code)!!.rows.single { it.label == "title" }.valueType)
    }

    private val engine = NativeCompletion()
    private fun query(code: String, manual: Boolean = false) =
        engine.query("", "main.lua", code.replace("|", ""), code.indexOf('|'), explicit = manual)

    private fun names(code: String, manual: Boolean = false) =
        query(code, manual)?.rows.orEmpty().filter { it.kind in setOf("variable", "function") }.map { it.label }

    private fun insert(code: String, name: String): String {
        val result = requireNotNull(query(code))
        val row = result.rows.single { it.label == name }
        val text = code.replace("|", "")
        val edit = requireNotNull(result.replacementPlan(row, "main.lua", text, code.indexOf('|')))
        return text.replaceRange(edit.start, edit.end, edit.text).replaceRange(edit.caret, edit.caret, "|")
    }

    @Test fun emptyLineFirstLetterAndNestedScope() {
        val header = "local views = {}\nlocal function show(value)\n  do local vanished = 2 end\n  "
        val tail = "\n  local veryLate = 1\nend"
        assertEquals(setOf("value", "views"), names(header + "v|" + tail).toSet())
        assertEquals(header + "views|" + tail, insert(header + "vi|" + tail, "views"))
        assertEquals(setOf("value", "views", "show"), names(header + "|" + tail, true).toSet())
        assertTrue(names(header + "|" + tail).isEmpty())
        assertTrue("value" in names(header + "v|"))
    }

    @Test fun functionCallsOnlyInStatementPosition() {
        val head = "local function refresh(title) print(title) end\nfunction reload() end\n"
        assertEquals(head + "refresh(|)", insert(head + "r|", "refresh"))
        assertEquals(head + "reload()|", insert(head + "re|", "reload"))
        assertEquals(head + "return refresh|", insert(head + "return ref|", "refresh"))
        assertEquals(head + "return\nrefresh|", insert(head + "return\nref|", "refresh"))
        assertEquals(head + "refresh|()", insert(head + "ref|()", "refresh"))
        assertTrue(names(head + "refresh(|)", true).isEmpty())
        assertEquals(head + "local reload = 2\nreload|", insert(head + "local reload = 2\nrel|", "reload"))
        val closure = "local render = function(x) print(x) end\n"
        assertEquals(closure + "render(|)", insert(closure + "ren|", "render"))
    }

    @Test fun rejectsUnrelatedSitesAndExpiredScopes() {
        val head = "local count = 1\ndo local closed = 2 end\n"
        for (site in listOf("-- co|", "local co|", "local x='co|'", "return {co| = 1}",
            "return obj.co|", "return co|unt", "cl|", "local x=[[\nco|\n]]"))
            assertTrue(site, names(head + site).isEmpty())
    }
}
