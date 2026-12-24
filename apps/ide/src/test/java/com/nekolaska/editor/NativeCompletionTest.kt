package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NativeCompletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private fun file(path: String, source: String) = root.resolve(path).apply {
        checkNotNull(parentFile).mkdirs()
        writeText(source)
    }

    private val current by lazy { file("main.lua", "-- stored") }
    private val header = "--!nelua\r\n-- 中文😀\r\n"
    private val inflated = header + "local layout = require('res.layout.main')\n" +
        "return function()\n  local views = ui.inflate(layout)\n  "
    private val layoutSource = header + "return {'Column',id='page',{'Input',id='name'},{" +
        "'Button',id='save'},{'List',id='items'}}"

    @Test fun viewMapCompletionUsesDeclaredIdsAndOnlyMethodsSupportedByTheirWidgets() {
        file("res/layout/main.lua", layoutSource)
        val ids = query(inflated + "views.|")!!.rows
        assertEquals(setOf("page", "name", "save", "items"), ids.map { it.label }.toSet())
        assertEquals("Input", ids.single { it.label == "name" }.valueType)
        assertEquals(inflated + "views.name|", edited(inflated + "views.na|"))
        assertEquals(inflated + "views.name.setText(|)", edited(inflated + "views.name.setT|"))
        assertEquals(inflated + "views.name.getText()|", edited(inflated + "views.name.getT|"))
        assertEquals(inflated + "views.name.setError|('x')\nend",
            edited(inflated + "views.name.setEr|('x')\nend"))
        assertEquals(setOf("requestFocus()", "setEnabled(enabled)"),
            query(inflated + "views.items.|")!!.rows.map { it.label }.toSet())
        val signature = query(inflated + "views.name.setOnClickListener(|)\nend")!!.rows.single()
        assertEquals("signature", signature.kind)
        assertEquals(1, signature.index)
        assertEquals("handler", signature.active)
        assertFalse(signature.selectable)
        assertEquals("getText()", query(inflated + "views.name.getText(|")!!.rows.single().label)
    }

    @Test fun layoutDraftVersionAndModuleAmbiguityInvalidateViewSuggestions() {
        val layout = file("res/layout/main.lua", layoutSource)
        val code = inflated + "views."
        val old = query(code + "|")!!
        val drafts = mapOf(layout to layoutSource.replace("'name'", "'title'"))
        val preview = engine.query(root.path, current.path, code, code.length, overlays = drafts)!!
        assertTrue(preview.rows.any { it.label == "title" })
        assertFalse(preview.rows.any { it.label == "name" })
        assertFalse(old.validate(drafts))
        assertTrue(preview.validate(drafts))
        assertFalse(preview.validate())
        layout.writeText(layoutSource + "\n-- changed")
        assertFalse(old.validate())
        file("res/layout/main/init.lua", layoutSource)
        assertFalse(preview.validate(drafts))
        assertNull(query(code + "|"))
    }

    @Test fun viewHintsRejectShadowingRebindingWritesAndDynamicLayouts() {
        val layout = file("res/layout/main.lua", layoutSource)
        for (body in listOf("views = fresh; views.|", "views.name = another; views.name.|",
            "views[key] = unknown; views.|", "do local views = {}; views.| end",
            "local other = require('res/layout/main'); other.id = 'x'; views.|",
            "-- views.|", "print('views.|')", "layout.name = 1; views.|",
            "views.name.setText('a', |)", "views.items.getText(|)")) {
            assertNull(body, query(inflated + body))
        }
        for (prefix in listOf("local ui = {}", "local require = load", "local _ENV = {}", "ui.inflate = f"))
            assertNull(prefix, query(inflated.replace("local layout", "$prefix\nlocal layout") + "views.|"))
        layout.writeText(header + "return buildLayout()")
        assertNull(query(inflated + "views.|"))
    }

    @Test fun typedLocalsFollowTheLexicalScopeAtTheCaret() {
        val body = header + "local score: Int = 1\nlocal function show(screen: String)\n" +
            "  do local scratch = 2 end\n  local score: String = 'ok'\n  return sc|\nend"
        val rows = query(body)!!.rows
        assertEquals(setOf("screen", "score"), rows.map { it.label }.toSet())
        assertEquals("String", rows.single { it.label == "score" }.valueType)
        assertEquals(body.replace("sc|", "screen|"), edited(body, "screen"))
        assertNull(query(header + "local score = sc|"))
        assertNull(query(header + "local score = 1; return 'sc|'"))
        assertNull(query(header + "local score = 1; return {sc| = 4}"))
        assertNull(query(header + "local score = 1; return sc|ore"))
        assertEquals(header + "local city = 1; return function() return city| end",
            edited(header + "local city = 1; return function() return ci| end"))
    }

    @Test fun hostCallsShareTheArgumentPopupAndRespectScope() {
        fun hint(source: String, index: Int, name: String) {
            val row = query(header + source)!!.rows.single()
            assertEquals("signature", row.kind)
            assertFalse(row.selectable)
            assertEquals(index, row.index)
            assertEquals(name, row.active)
        }
        hint("ui.text('title', |)", 2, "text")
        hint("ui.text(|", 1, "id")
        hint("ui.progress('bar', math.max(1, 2), |)", 3, "max")
        hint("Task.timeout(300, |)", 2, "request")
        hint("java.call(obj, 'method', 1, |)", 3, "...")
        hint("string.format('%s', |)", 2, "...")
        assertEquals(header + "ui.progress(|)", edited(header + "ui.prog|"))
        assertEquals(header + "table.insert(|)", edited(header + "table.ins|"))
        assertEquals(header + "print|", edited(header + "prin|"))
        for (bad in listOf("local ui = {}; ui.text(|)", "ui.text = foo; ui.text(|)",
            "obj.ui.text(|)", "ui:text(|)", "ui.text('x', true, |)", "-- ui.text(|",
            "local _ENV = {}; ui.text(|)", "local table = {}; table.ins|")) {
            assertNull(bad, query(header + bad))
        }
    }

    @Test fun projectArgumentsUseOnlyTheCurrentConfigAndForgetStaleResults() {
        val config = file("nelua.json", """{"appName":"A","packageName":"com.example.demo",
            "pages":{"detail":"pages.detail"},"endpoints":{"docs":"https://example.org/private"},
            "permissions":["android.permission.CAMERA"]}""")
        assertEquals(header + "page.open('detail|', {})", edited(header + "page.open('de|', {})"))
        assertEquals(header + "permission.request('android.permission.CAMERA|')",
            edited(header + "permission.request('android.per|')"))
        val source = header + "http.get('d|')"
        val old = query(source)!!
        assertEquals("docs", old.rows.single().label)
        assertFalse(old.rows.single().detail.contains("private"))
        val drafts = mapOf(config to config.readText().replace("docs", "draft"))
        assertFalse(old.validate(drafts))
        val fresh = engine.query(root.path, current.path, source.replace("|", ""), source.indexOf('|'),
            overlays = drafts)!!
        assertEquals("draft", fresh.rows.single().label)
        assertTrue(fresh.validate(drafts))
        assertFalse(fresh.validate())
        for (bad in listOf("local http={}; http.get('d|')", "-- http.get('d|')", "obj.http.get('d|')",
            "http.get('d|'..suffix)", "http.get('d|ocs')", "http.get(key, 'd|')")) {
            assertNull(bad, query(header + bad))
        }
        config.writeText("{}")
        assertFalse(old.validate())
    }
    private val engine = NativeCompletion(listOf("java.io.File", "java.io.FileInputStream",
        "java.util.Date", "java.sql.Date", "android.widget.Button"))

    private fun query(code: String, inspect: Boolean = false, path: File = current, revision: Long = 0L) =
        engine.query(root.path, path.path, code.replace("|", ""), code.indexOf('|'), inspect, revision)

    private fun edited(code: String, label: String? = null, path: File = current): String {
        val result = checkNotNull(query(code, path = path)) { code }
        val row = result.rows.single { label == null || it.label == label }
        assertTrue(row.selectable)
        assertEquals("insert", row.action)
        val text = code.replace("|", "")
        assertTrue(result.validate())
        val plan = checkNotNull(result.replacementPlan(row, path.path, text, code.indexOf('|')))
        val after = text.replaceRange(plan.start, plan.end, plan.text)
        return after.replaceRange(plan.caret, plan.caret, "|")
    }

    @Test fun assetPathsAreTopLevelBoundedAndNeverCollapseDuplicateSimpleNames() {
        val names = NativeCompletion.classNames(File("../../ide/content/src/main/assets/android.json").readText())
        assertTrue(names.containsAll(listOf("android.widget.Button", "java.io.File", "java.sql.Date",
            "java.util.Date", "android.view.View")))
        assertFalse("android.view.View.OnClickListener" in names)
        assertFalse(names.any { it.startsWith("androidx.") })
        assertTrue(NativeCompletion.classNames("""{"androidx":{"activity":{"ComponentActivity":{}}}}""").isEmpty())
        assertEquals(names.distinct().sorted(), names)
        for (invalid in listOf("{", """{"java":{},"java":{"File":{}}}""", """{"java":{"File":1}}""",
                " ".repeat(256 * 1024) + """{"java":{"File":{}}}""")) {
            assertTrue(NativeCompletion.classNames(invalid).isEmpty())
        }
        val rows = query(header + "import 'Da|'")!!.rows
        assertEquals(listOf("java.sql.Date", "java.util.Date"), rows.map { it.label })
        assertTrue(rows.all { it.kind == "class" })
        assertEquals(header + "java.bind(\"java.io.File\")|",
            edited(header + "java.bind(\"java.io.F\")|", "java.io.File"))
        assertEquals(header + "java.bind('java.io.File|",
            edited(header + "java.bind('java.io.F|", "java.io.File"))
    }

    @Test fun nativeBindingResolvesConstructorsStaticMembersAndSignaturesWithoutTrustingShadows() {
        val init = header + "local File=java.bind('java.io.File')\nlocal f=File('abc')\n"
        assertEquals(init + "return f.getName()|", edited(init + "return f.getNa|"))
        assertTrue(query(init + "return File.pathSep|")!!.rows.any { it.label == "pathSeparator" })
        assertNull(query(init + "return f.pathSep|"))
        val call = header + "local M=java.bind('java.lang.Math')\nM.max(3, |)"
        val result = query(call)!!
        assertTrue(result.rows.isNotEmpty())
        for (row in result.rows) {
            assertEquals("signature", row.kind)
            assertFalse(row.selectable)
            assertEquals(2, row.index)
            assertNotNull(row.active)
            assertNull(result.replacementPlan(row, current.path, call.replace("|", ""), call.indexOf('|')))
        }
        for (bad in listOf("local java={}", "local j=java", "java.bind=other", "java[key]=other",
                "local _ENV={}", "local f=java.bind")) {
            assertNull(bad, query(header + bad + "\njava.bind('java.io.F|')"))
            assertNull(bad, query(header + bad + "\nlocal F=java.bind('java.io.File')\nreturn F.pathSep|"))
        }
        for (bad in listOf("obj.java.bind", "java:bind", "other.bind")) {
            assertNull(bad, query(header + bad + "('java.io.F|')"))
        }
        for (bad in listOf("path", "'java.io.File', other", "'java.io.'..name")) {
            assertNull(bad, query(header + "local F=java.bind(" + bad + ")\nreturn F.pathSep|"))
        }
    }

    @Test fun inspectionKeepsLocalIdentityAndNeverInsertsACard() {
        val row = query("-- 😀\nlocal count=1; return co|unt", inspect = true)!!.rows.single()
        assertEquals("local", row.kind)
        assertEquals("rename", row.action)
        assertFalse(row.selectable)
        assertEquals("integer", row.valueType)
        assertEquals("R", row.role)
        val typed = query(header + "local id: Int = 1\nreturn i|d", inspect = true)!!.rows.single()
        assertEquals(3, typed.line)
        assertEquals("id", typed.label)
        assertEquals("Int", typed.valueType)
        assertFalse(typed.selectable)
        assertNull(query("local count=1; -- co|unt", inspect = true))
    }

    @Test fun taskTableLayoutAndHostNamesRespectScopesAndExistingParentheses() {
        assertEquals(header + "Task.request(|)", edited(header + "Task.req|"))
        assertEquals(header + "Task.all|()", edited(header + "Task.al|()"))
        assertEquals(header + "ui.onText(|)", edited(header + "ui.onTe|"))
        assertEquals(header + "ui.finish|()", edited(header + "ui.fini|()"))
        assertEquals(header + "local t={name='a'}; return t.name|",
            edited(header + "local t={name='a'}; return t.na|"))
        assertEquals(header + "return {'Row',gap = |}", edited(header + "return {'Row',ga|}"))
        assertEquals(header + "return|", edited(header + "retu|"))
        for (bad in listOf("local Task={}; Task.req|", "local ui={}; ui.onTe|", "obj.ui.onTe|",
            "return {'Column',gap=4,ga|}", "-- ui.onTe|", "return 'Task.req|'", "xTa|")) {
            assertNull(bad, query(header + bad))
        }
        assertNull(query("retu|", path = file("input.json", "{}")))
        assertNull(query("retu|\uDE00"))
    }

    @Test fun bufferPathCaretRevisionAndResultIdentityMustStillMatchAtInsertion() {
        val text = header + "Task.req"
        val result = query(text + "|", revision = 7)!!
        val row = result.rows.single()
        val path = current.path
        assertFalse(result.needsValidation)
        assertTrue(result.current(path, text, text.length, 7))
        assertNull(result.replacementPlan(row, path, text, text.length, 9))
        assertNull(result.replacementPlan(row, path, text, text.length - 1, 7))
        assertNull(result.replacementPlan(row, path + "2", text, text.length, 7))
        assertNull(result.replacementPlan(row, path, text + "x", text.length, 7))
        val other = query(text + "|", revision = 7)!!.rows.single()
        assertNull(result.replacementPlan(other, path, text, text.length, 7))
        assertNotNull(result.replacementPlan(row, path, text, text.length, 7))
    }

    @Test fun moduleResultRechecksProviderAndRejectsAmbiguousInit() {
        val provider = file("app/facade.lua", "return {load=function() return {name='a'} end}")
        val text = "local F=require('app.facade')\nlocal row=F.load()\nrow.na"
        val result = query(text + "|")!!
        val row = result.rows.single()
        assertEquals("module", row.kind)
        assertTrue(result.needsValidation)
        fun plan() = result.replacementPlan(row, current.path, text, text.length)
        assertNull(plan())
        assertTrue(result.validate())
        assertEquals("name", plan()?.text)
        assertNull(plan())
        val before = query(text + "|")!!
        provider.appendText("\n-- changed")
        assertFalse(before.validate())
        val updated = query(text + "|")!!
        file("app/facade/init.lua", provider.readText())
        assertFalse(updated.validate())
        assertNull(query(text + "|"))
        assertEquals("-- stored", current.readText())
    }

    @Test fun resourceClicksRecheckKeysWithoutUsingTheTypingCache() {
        val strings = file("res/values/strings.json", """{"title":"Hi"}""")
        val layout = file("res/layout/main.lua", "-- stored")
        val usage = header + "return res.string.ti|"
        val field = header + "return {'Text',text='@string/ti|'}"
        assertEquals(header + "return res.string.title|", edited(usage))
        assertEquals(header + "return {'Text',text='@string/title|'}", edited(field, path = layout))
        assertNull(query(field))
        val rows = listOf(query(usage)!!, query(field, path = layout)!!)
        strings.writeText("""{"other":"Hi"}""")
        for (result in rows) {
            assertEquals("resource", result.rows.single().kind)
            assertTrue(result.needsValidation)
            assertFalse(result.validate())
        }
    }

    @Test fun moduleContractUsesLatestDraftAndChecksItsOrigin() {
        val provider = file("app/facade.lua", "return {}")
        val body = "return {load=function() return {name='a'} end}"
        val drafts = mapOf(provider to body)
        val prefix = "local F=require('app.facade')\n"
        fun complete(text: String) = checkNotNull(engine.query(root.path, current.path, text, text.length,
            overlays = drafts))
        val direct = complete(prefix + "F.lo")
        assertEquals("load", direct.rows.single().label)
        assertTrue(direct.validate(drafts))
        assertFalse(direct.validate())
        val field = complete(prefix + "local row=F.load()\nrow.na")
        assertEquals("name", field.rows.single().label)
        assertTrue(field.validate(drafts))
        assertFalse(field.validate(mapOf(provider to "$body -- changed")))
        provider.writeText(body)
        assertFalse(field.validate())
        assertTrue(field.validate(drafts))
        file("app/facade/init.lua", body)
        assertFalse(field.validate(drafts))
    }

    @Test fun draftResourceNamesBypassTheDiskCacheAndCheckTheValueFingerprint() {
        val strings = file("res/values/strings.json", """{"title":"saved"}""")
        val text = header + "return res.string.ti"
        assertEquals("title", query(text + "|")!!.rows.single().label)
        val drafts = mapOf(strings to """{"time":"first"}""")
        val hint = engine.query(root.path, current.path, text, text.length, overlays = drafts)!!
        assertEquals("time", hint.rows.single().label)
        assertTrue(hint.validate(drafts))
        assertFalse(hint.validate(mapOf(strings to """{"time":"second"}""")))
        assertFalse(hint.validate())
        assertEquals("title", query(text + "|")!!.rows.single().label)
    }
}
