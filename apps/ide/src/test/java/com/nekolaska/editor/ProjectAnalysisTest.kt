package com.nekolaska.editor

import com.nekolaska.language.TaskApi
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectAnalysisTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun literalRequestAdviceTracksConfigDraftsWithoutFlaggingLocalsOrDynamicKeys() {
        val main = temp.newFile("main.lua")
        temp.newFile("detail.lua").writeText("return function() end")
        val config = temp.newFile("nelua.json")
        val base = """{"appName":"Demo","packageName":"org.demo"}"""
        config.writeText(base)
        val source = """
            return function(key)
                page.open("detail", 1)
                http.get("index")
                http.cancel(key)
                local http = {}
                http.get("private")
            end
        """.trimIndent()
        fun advice(json: String) = NeLuaProject.snapshot(temp.root, main, source, includeAdvice = true,
            direct = true, overlays = mapOf(config to json)).report
        val missing = advice(base)
        assertTrue(missing, "未声明「detail」" in missing && "未声明「index」" in missing)
        assertFalse(missing, "未声明「private」" in missing || "未声明「key」" in missing)
        val corrected = advice(base.dropLast(1) +
            ""","pages":{"detail":"detail"},"endpoints":{"index":"https://www.lua.org/ftp/"}}""")
        assertFalse(corrected, "未声明「" in corrected)
    }

    @Test fun referenceSelectionRequiresTheOriginalCallerAndExactDraft() {
        val root = temp.root
        val main = temp.newFile("main.lua")
        val other = temp.newFolder("pages").resolve("main.lua")
        val api = temp.newFile("tasks.lua")
        val caller = "local tasks = require('tasks')\ntasks.load()"
        val export = "local M={} function M.load() end return M"
        other.writeText(caller)
        val drafts = mapOf(main to caller, api to export, other to "-- other\n$caller")
        val result = requireNotNull(LuaReferences.find(root, main, caller, caller.indexOf("load"), drafts))
        val hit = result.hits.single { it.file == other }
        assertEquals(drafts.getValue(other).indexOf("load"), hit.offset)
        assertTrue(LuaReferences.confirm(root, main, result, hit, drafts))
        assertFalse(LuaReferences.confirm(root, other, result, hit, drafts))
        for (file in drafts.keys) {
            val moved = drafts + (file to "-- moved\n${drafts.getValue(file)}")
            assertFalse(file.path, LuaReferences.confirm(root, main, result, hit, moved))
        }
        val local = "local key = 1\nreturn key"
        val active = mapOf(main to local)
        val refs = requireNotNull(LuaReferences.find(root, main, local, local.lastIndexOf("key"), active))
        assertTrue(LuaReferences.confirm(root, main, refs, refs.hits.first(), active))
        assertFalse(LuaReferences.confirm(root, main, refs, refs.hits.first(), emptyMap()))
    }

    @Test fun pageArgumentsRejectStaleCallerAndChangedConfigEvenWithTheSameKey() {
        val main = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        val text = "--!nelua\npage.open('de', {})"
        val json = """{"appName":"Demo","packageName":"org.demo","pages":{"detail":"pages.detail"}}"""
        config.writeText(json)
        val drafts = mapOf(main to text, config to json)
        val engine = NativeCompletion()
        fun query(now: Map<File, String>) = engine.query(temp.root.path, main.path, text, text.indexOf("de'") + 2,
            overlays = now)
        val result = requireNotNull(query(drafts))
        assertEquals("detail", result.rows.single().label)
        assertTrue(result.validate(drafts))
        assertFalse(result.validate(drafts - config))
        assertFalse(result.validate(drafts + (config to json.replace("pages.detail", "pages.other"))))
        val stale = drafts + (main to "-- moved\n$text")
        assertNull(query(stale))
        assertFalse(result.validate(stale))
    }

    @Test fun changingTheOnlyOpenFileDuringVerificationInvalidatesCheckAndLaunch() {
        val main = temp.newFile("main.lua")
        for (advice in listOf(true, false)) {
            main.writeText("return 1")
            val stale = NeLuaProject.snapshot(temp.root, main, "return 2", includeAdvice = advice, direct = true) {
                main.writeText("return 3")
            }
            assertTrue(stale.report, "已改变" in stale.report && stale.sources.isEmpty())
            assertNull(stale.sourceIssue)
        }
    }

    @Test fun runAndPackLocateBothMainFilesFromTheFrozenInputs() {
        val root = temp.newFolder("project")
        val main = root.resolve("main.lua").apply { writeText("return 0") }
        val sibling = root.resolve("pages").apply { mkdir() }.resolve("main.lua").apply { writeText("return 1") }
        val active = "return require('pages.main')"
        val page = "-- draft\nreturn 2"
        for (pack in listOf(false, true)) {
            val drafts = mutableMapOf(sibling to page)
            val plan = NeLuaRun.prepareDirect(temp.root.path, root.path, main.path, active, pack, drafts)
            try {
                assertNull(plan.error)
                drafts.clear()
                assertEquals(NeLuaRun.fingerprint(active), plan.locate("main.lua:1: failed")?.draft)
                assertEquals(NeLuaRun.fingerprint(page), plan.locate("pages/main.lua:2: failed")?.draft)
                assertNull(plan.locate("main.lua:2: failed"))
            } finally { plan.discard() }
        }
        assertEquals("return 0", main.readText())
        assertEquals("return 1", sibling.readText())
    }

    @Test fun launchOverloadsFollowTheProjectDraftAndKeepCallbackArguments() {
        val main = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        config.writeText("""{"appName":"Demo","packageName":"org.demo"}""")
        val sync = mapOf(config to """{"appName":"Demo","packageName":"org.demo","trustedJava":true,"experimentalSyncUi":true}""")
        val engine = NativeCompletion()
        fun query(body: String, drafts: Map<File, String> = emptyMap()): NativeCompletion.Result? {
            val code = "--!nelua\n$body"
            return engine.query(temp.root.path, main.path, code, code.length, overlays = drafts)
        }
        val callback = "launch(request, callback)"
        val normal = query("Task.la")!!
        assertEquals(listOf("launch(task)", callback), normal.rows.map { it.label })
        assertFalse(normal.validate(sync))
        val experimental = query("Task.la", sync)!!
        assertEquals(callback, experimental.rows.single().label)
        assertTrue(experimental.validate(sync))
        assertFalse(experimental.validate())
        assertEquals("request", query("Task.launch(", sync)!!.rows.single().active)
        for (drafts in listOf(emptyMap(), sync)) {
            val row = query("Task.launch(Task.request('key', 1), ", drafts)!!.rows.single()
            assertEquals(callback, row.label)
            assertEquals("callback", row.active)
            assertTrue(row.detail, row.detail.startsWith(TaskApi.LAUNCH_CALLBACK.detail))
            assertFalse(row.selectable)
            assertNull(query("local Task = {}; Task.launch(req, ", drafts))
        }
        val source = "--!nelua\nreturn function() Task.launch(Task.delay(1), function(value) print(value) end) end"
        for (direct in listOf(true, false)) {
            val facts = ProjectAnalysis().read(temp.root, "main.lua", source, advice = true, direct = direct)
            assertEquals(LuaLocalLowering.Status.OK, facts.checked.status)
            assertFalse(facts.warnings.any { "任务创建" in it })
        }
    }

    private val loaded = "--!nelua\nlocal layout = require('res.layout.main')\nreturn function()\n" +
        "local views = {}; local root = ui.loadlayout(layout, views)\n"

    @Test fun nativeConstructorsSuggestListenerTablesAndPairedPropertiesOnlyForTheOwnerPage() {
        val main = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        config.writeText("""{"appName":"Demo","packageName":"org.demo","trustedJava":true}""")
        val sync = mapOf(config to """{"appName":"Demo","packageName":"org.demo","trustedJava":true,"experimentalSyncUi":true}""")
        val engine = NativeCompletion()
        val code = "import \"android.widget.SeekBar\"\nlocal slider = SeekBar(activity)\n"
        fun query(tail: String, drafts: Map<File, String> = sync): NativeCompletion.Result? {
            val text = code + tail
            return engine.query(temp.root.path, main.path, text, text.length, overlays = drafts)
        }
        val initial = query("slider.")!!.rows
        assertTrue(initial.any { it.label == "onClick" })
        assertFalse(initial.any { it.label == "onSeekBarChange" })
        val listener = query("slider.onSeek")!!
        val row = listener.rows.single { it.label == "onSeekBarChange" }
        assertTrue("OnSeekBarChangeListener" in row.detail && "表" in row.detail)
        assertTrue(listener.validate(sync))
        assertFalse(listener.validate())
        assertTrue(query("slider.prog")!!.rows.any { it.label == "progress" && "getProgress" in it.detail })
        assertTrue(query("slider.setOnSeek")!!.rows.any { it.label.startsWith("setOnSeekBarChangeListener(") })
        for (other in listOf(query("slider.onSeek", emptyMap()), query("slider:onSeek"),
            query("local slider = {}\nslider.onSeek"), query("SeekBar.onSeek")))
            assertFalse(other?.rows.orEmpty().any { it.label == "onSeekBarChange" })
    }

    @Test fun nativePageAliasesFollowConfigAndDoNotLeakIntoLocalBindings() {
        val main = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        config.writeText("""{"appName":"Demo","packageName":"org.demo"}""")
        val sync = mapOf(config to """{"appName":"Demo","packageName":"org.demo","trustedJava":true,"experimentalSyncUi":true}""")
        temp.newFolder("res", "layout").resolve("main.lua").writeText(
            "--!nelua\nreturn {'Column', {'Button', id='save'}, {'Image', id='photo'}}")
        val engine = NativeCompletion()
        fun query(body: String, enabled: Boolean = true): NativeCompletion.Result? {
            val code = "--!nelua\n$body"
            return engine.query(temp.root.path, main.path, code, code.length, overlays = if (enabled) sync else emptyMap())
        }
        val prelude = "local layout = require('res.layout.main'); local views = {}; "
        val setup = prelude + "local root = loadlayout(layout, views)\n"
        val signature = "loadlayout(layout, views)"
        assertEquals(signature, query("local root = loadl")!!.rows.single().label)
        assertEquals("views", query(prelude + "loadlayout(layout, ")!!.rows.single().active)
        assertTrue(query("activity.setContentV")!!.rows.any { it.label == "setContentView(View)" })
        assertTrue(query("activity.setContentView(")!!.rows.any { it.active == "View" })
        assertTrue(query("act")!!.rows.any { it.label == "activity" && it.valueType == "android.app.Activity" })
        for (body in listOf("activity.setContentV", "loadl", setup + "views.sa"))
            assertNull(body, query(body, false))
        for (body in listOf("local activity = {}; activity.setContentV", "local loadlayout = f; loadlayout(layout, ",
            "local loadlayout = f; " + setup + "views.sa", "loadlayout = f; " + setup + "views.sa"))
            assertNull(body, query(body))
        for (call in listOf("local root = loadlayout(layout, views)", "loadlayout(layout, views)",
            "activity.setContentView(loadlayout(layout, views))", "local root = ui.loadlayout(layout, views)")) {
            val result = query(prelude + call + "\nviews.save.text = 'ok'\nviews.save.")!!
            val fields = result.rows.filter { it.kind == "field" }.map { it.label }
            assertTrue(call, fields.containsAll(listOf("text", "enabled", "onClick", "onLongClick")))
            assertTrue("async" in result.rows.single { it.label == "onClick" }.detail)
            assertTrue("同步" in result.rows.single { it.label == "onLongClick" }.detail)
            assertTrue(result.validate(sync))
            assertFalse(result.validate())
        }
        assertFalse(query(setup + "views.photo.")!!.rows.any { it.label == "text" })
        val body = "--!nelua\n" + setup + "views.missing.enabled = false"
        fun report(drafts: Map<File, String>) = NeLuaProject.snapshot(temp.root, main, body,
            includeAdvice = true, direct = true, overlays = drafts).report
        assertTrue("没有控件 ID missing" in report(sync))
        assertFalse("没有控件 ID missing" in report(emptyMap()))
    }

    @Test fun loadlayoutRechecksIdsWithoutApplyingHandleRestrictionsToJavaViews() {
        val main = temp.newFile("main.lua")
        val layout = temp.newFolder("res", "layout").resolve("main.lua")
        layout.writeText("--!nelua\nreturn {'Input', id='name'}")
        val page = loaded + "views.name.setHint('ok')\nreturn views.name\nend"
        fun report(source: String, id: String) = NeLuaProject.snapshot(temp.root, main,
            source, includeAdvice = true, direct = true,
            overlays = mapOf(layout to layout.readText().replace("name", id))).report
        assertFalse("不支持 setHint" in report(page, "name"))
        val renamed = report(page, "other")
        for (line in 5..6) assertTrue(renamed, "main.lua:$line：res.layout.main 中没有控件 ID name" in renamed)
        for (invalid in listOf(page.replace("local root", "local ui = {}; local root"),
            page.replace("{}", "{name = 1}"), page.replace("views.name.setHint", "local views = {}; views.name.setHint"),
            page.replace("local root", "escape(views); local root"), page.replace("views.name.setHint", "views = {}; views.name.setHint")))
            assertFalse(invalid, "没有控件 ID" in report(invalid, "other"))
    }

    @Test fun loadlayoutOffersJavaTypesMethodsAndSignaturesFromTheLayoutDraft() {
        val main = temp.newFile("main.lua")
        val layout = temp.newFolder("res", "layout").resolve("main.lua")
        layout.writeText("--!nelua\nreturn {'Image', id='old'}")
        val drafts = mapOf(layout to "--!nelua\nreturn {'Column', id='page', {'Input', id='name'}}")
        val engine = NativeCompletion()
        fun query(body: String, prefix: String = loaded) = (prefix + body).let {
            engine.query(temp.root.path, main.path, it, it.length, overlays = drafts)
        }
        val ids = query("views.")!!
        assertEquals(mapOf("page" to "android.widget.LinearLayout", "name" to "android.widget.EditText"),
            ids.rows.associate { it.label to it.valueType })
        assertTrue(ids.validate(drafts))
        assertFalse(ids.validate())
        assertTrue(query("views.name.setHi")!!.rows.any { it.label == "setHint(CharSequence)" })
        assertTrue(query("views.name.setHint(")!!.rows.any { it.active == "CharSequence" && !it.selectable })
        assertTrue(query("root.fullSc")!!.rows.any { it.label == "fullScroll(int)" && "ScrollView" in it.detail })
        for (prefix in listOf(loaded + "local views = {}; ", loaded + "views.name = other; ",
            loaded.replace("local root", "local ui = {}; local root"),
            loaded.replace("local root", "if ok then local root") + "end\n"))
            assertNull(prefix, query("views.", prefix))
    }

    @Test fun runtimeWarningsFollowConfigDraftWithoutReparsingCaller() {
        val main = temp.newFile("main.lua")
        val file = temp.newFile("nelua.json")
        val cls = "com.google.android.material.button.MaterialButton"
        val source = """--!nelua
            import "androidx.core.view.ViewCompat"
            return function()
                ui.nativeView("page", "ok", "$cls")
            end"""
        fun config(profile: String, trusted: Boolean) =
            """{"appName":"Edit","packageName":"com.example.edit","versionCode":1,"versionName":"1","runtime":"$profile","trustedJava":$trusted}"""
        file.writeText(config("lite", false))
        fun check(profile: String, trusted: Boolean) = NeLuaProject.snapshot(temp.root, main, source,
            includeAdvice = true, direct = true, overlays = mapOf(file to config(profile, trusted))).report
        val lite = check("lite", true)
        assertTrue(lite, "androidx Runtime" in lite && "main.lua:4：$cls" in lite)
        assertTrue("material Runtime" in check("androidx", true))
        assertTrue("trustedJava" in check("material", false))
        assertFalse(cls in check("material", true))
        assertEquals(config("lite", false), file.readText())
    }

    @Test fun layoutChangesRelinkOnlyProvenViewCalls() {
        val main = temp.newFile("main.lua")
        val layout = temp.newFolder("res", "layout").resolve("main.lua")
        val page = """--!nelua
            local layout = require("res.layout.main")
            return function()
                local views = ui.inflate(layout)
                views.name.setText("ok")
            end"""
        val text = "--!nelua\nreturn {'Input', id='name'}"
        layout.writeText(text)
        fun check(draft: String, caller: String = page) = NeLuaProject.snapshot(temp.root, main,
            caller, includeAdvice = true, direct = true, overlays = mapOf(layout to draft)).report
        assertFalse("不支持 setText" in check(text))
        val renamed = check(text.replace("name", "username"))
        assertTrue(renamed, "main.lua:5：res.layout.main 中没有控件 ID name" in renamed)
        val image = check(text.replace("Input", "Image"))
        assertTrue(image, "Image 控件 name 不支持 setText" in image)
        assertFalse("没有控件 ID" in check("--!nelua\nlocal k='name' return {'Input', id=k}"))
        assertFalse("没有控件 ID" in check(text.replace("name", "other"),
            page.replace("views.name", "local views = other()\nviews.name")))
        assertEquals(text, layout.readText())
    }

    @Test fun exactTextNotHashAndNoCrossWorkspaceOrLoweringReuse() {
        val cache = ProjectAnalysis()
        val a = "return require('Aa')"
        val b = "return require('BB')"
        assertEquals(a.hashCode(), b.hashCode())
        fun facts(text: String, root: File = temp.root, advice: Boolean = false, direct: Boolean = true) =
            cache.read(root, "main.lua", text, advice, direct)
        val first = facts(a)
        assertSame(first, facts(String(a.toCharArray())))
        assertEquals("BB", facts(b).imports!!.single().module)
        val plain = facts(a)
        assertNotSame(first, plain)
        val rich = facts(a, advice = true)
        assertNotSame(plain, rich)
        assertSame(rich, facts(a))
        assertNotNull(facts(a, direct = false).checked.code)
        assertNotSame(rich, facts(a, temp.newFolder()))
    }

    @Test fun editsRelinkCachedCallersAndStillVerifyEveryDiskVersion() {
        val root = temp.root
        val main = temp.newFile("main.lua")
        val api = temp.newFolder("user").resolve("init.lua")
        val caller = "--!nelua\nlocal u=require('user')\nreturn function()\nlocal id: String = u.load(false)\nreturn id end"
        val lib = "--!nelua\nlocal function load(flag: Int): Int return flag end\nreturn {load=load}"
        val fixed = lib.replace("flag: Int): Int return flag", "flag: Boolean): String return 'ok'")
        api.writeText(lib)
        fun snapshot(advice: Boolean, overlays: Map<File, String> = emptyMap()) =
            NeLuaProject.snapshot(root, main, caller, includeAdvice = advice, direct = true, overlays = overlays)
        val original = snapshot(true)
        assertTrue(original.report, "user.load" in original.report)
        assertFalse("user.load" in snapshot(false).report)
        val draft = snapshot(true, mapOf(api to fixed))
        assertFalse(draft.report, "user.load" in draft.report)
        assertFalse(api in draft.versions)
        assertEquals(lib, api.readText())
        assertEquals(original.report, snapshot(true).report)
        val changed = NeLuaProject.snapshot(root, main, caller, includeAdvice = true, direct = true) {
            api.writeText(fixed)
        }
        assertTrue(changed.report, "已改变" in changed.report)
        assertTrue(api.delete())
        assertNotNull(snapshot(false).sourceIssue)
    }

    @Test fun concurrentDraftsShareNoBindingsOrImports() {
        val cache = ProjectAnalysis()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = (0 until 40).map { i ->
                Callable {
                    val module = "lib" + (i % 4)
                    val source = "--!nelua\nreturn require('$module')"
                    val facts = cache.read(temp.root, "main.lua", source, i % 3 == 0, true)
                    assertEquals(module, facts.imports!!.single().module)
                    if (i % 3 == 0) assertNotNull(facts.contracts)
                }
            }
            pool.invokeAll(jobs).forEach { it.get() }
        } finally { pool.shutdownNow() }
    }

    @Test fun repeatedChecksRelinkOnlyChangedInputsAndStreamAllVersions() {
        val main = temp.newFile("main.lua")
        val api = temp.newFile("api.lua").apply { writeText("--!nelua\nreturn {value=1}") }
        val layout = temp.newFolder("res", "layout").resolve("page.lua").apply { writeText("return {'Input', id='name'}") }
        val asset = temp.newFolder("assets").resolve("data.bin").apply { writeBytes(ByteArray(65539) { it.toByte() }) }
        val page = "--!nelua\nlocal api=require('api')\nlocal layout=require('res.layout.page')\nreturn function() local views=ui.inflate(layout) views.name.setText('ok') end"
        fun check(drafts: Map<File, String>, vararg changed: String): String {
            val stats = NeLuaProject.CheckStats()
            val result = NeLuaProject.snapshot(temp.root, main, page, true, true, overlays = drafts, stats = stats)
            assertTrue(result.report, result.sources.isNotEmpty())
            assertEquals(changed.toSet(), stats.analyzed.toSet())
            assertEquals(2, stats.inventories)
            assertEquals(4, stats.verified)
            return result.report
        }
        check(emptyMap(), "main.lua", "api.lua", "res/layout/page.lua")
        check(emptyMap())
        val edit = mapOf(api to "--!nelua\nreturn {value=2}")
        check(edit, "api.lua")
        assertTrue("name" in check(edit + (layout to "return {'Input', id='other'}"), "res/layout/page.lua"))
        check(emptyMap(), "api.lua", "res/layout/page.lua")
        val stale = NeLuaProject.snapshot(temp.root, main, page, true, true) {
            asset.writeBytes(asset.readBytes().also { it[it.lastIndex]++ })
        }
        assertTrue(stale.report, "已改变" in stale.report)
    }

    @Test fun fullDeckAndLongSourceStillCheckLaterJavaClasses() {
        val root = temp.root.canonicalFile
        val main = temp.newFile("main.lua").canonicalFile
        val dir = temp.newFolder("java", "demo").canonicalFile
        val drafts = linkedMapOf<File, String>()
        val code = buildString {
            for (i in 1..6) {
                val file = dir.resolve("Api$i.java").apply { writeText("") }
                drafts[file] = "package demo; public class Api$i { public static int lookup(int x){return 1;} }"
                append("import 'demo.Api$i' as A$i\n")
            }
            append("local data = {" + "1,".repeat(4200) + "}\n")
            for (i in 1..5) append("A$i.lookup(1)\n")
            append("return A6.lookup(false)")
        }
        temp.newFile("nelua.json").writeText("""{"appName":"Test","packageName":"org.example","trustedJava":true}""")
        while (drafts.size < com.nekolaska.io.EditorDocuments.MAX_OPEN - 1)
            drafts[temp.newFile("s${drafts.size}.lua").canonicalFile] = "return 1"
        val modern = com.nekolaska.language.NeLuaSource.analyze(code)
        assertTrue(modern.issues.toString(), requireNotNull(modern.parsed).tokens.size > 8192)
        assertTrue(EditorChecks.project(root, main, code, drafts, modern).any { "lookup" in it.message })
        val snapshot = NeLuaProject.snapshot(root, main, code, true, true, overlays = drafts)
        assertTrue(snapshot.report, "lookup" in snapshot.report && snapshot.sources.isNotEmpty())
        assertTrue(LuaDefinitions.consistent(main, code, snapshot.inputs))
        assertFalse(LuaDefinitions.consistent(main, "different", snapshot.inputs))
        assertFalse(LuaDefinitions.consistent(root.resolve("other.lua"), code, snapshot.inputs))
    }

    @Test fun liveAndFrozenShareCallsAcrossMissingClassDraftAndUndo() {
        val root = temp.root.canonicalFile
        val file = temp.newFile("main.lua").canonicalFile
        val code = "import 'demo.Api' as A\nreturn A.lookup(false)"
        val modern = com.nekolaska.language.NeLuaSource.analyze(code)
        val java = temp.newFolder("java", "demo").canonicalFile.resolve("Api.java")
        val api = "package demo; public class Api { public static int lookup(int x){return 1;} }"
        val fixed = api.replace("int x", "boolean x")
        fun live(text: String? = null) = EditorChecks.project(root, file, code,
            if (text == null) emptyMap() else mapOf(java to text), modern)
        fun frozen(text: String) = EditorChecks.frozen(code, modern, EditorChecks.Project(root, mapOf(file to code)),
            file.name, AnalysisInputs(null, mapOf("java/demo/Api.java" to text), null), AnalysisInputs.Dependencies())
        assertTrue(live().isEmpty())
        java.writeText(api)
        val first = frozen(api).single { "lookup" in it.message }
        assertSame(first, live().single())
        assertTrue(live(fixed).isEmpty())
        val undo = live().single()
        assertNotSame(first, undo)
        assertSame(undo, frozen(api.replace("return 1", "return 2")).single { "lookup" in it.message })
    }

    @Test fun frozenResourcesCompareOnlyTheObservedDeclarations() {
        fun inputs(field: String = "title", value: String = "hello", pkg: String = "org.demo",
                   extra: Set<ProjectR.Symbol> = emptySet()): AnalysisInputs {
            val config = com.nekolaska.config.ProjectConfig.parse("""{"appName":"Test","packageName":"$pkg"}""")
            val xml = """<resources><string name="$field">$value</string><color name="accent">#fff</color></resources>"""
            return AnalysisInputs(config, emptyMap(), null, mapOf("res/values/app.xml" to xml.encodeToByteArray()), extra)
        }
        val original = inputs()
        val used = AnalysisInputs.Dependencies()
        val members = ProjectJavaMembers(temp.root.path, temp.root.resolve("main.lua").path, emptyMap(),
            lazyOf(ProjectJavaHints.frozen(original.config)), frozen = original, dependencies = used)
        val owner = "org.demo.R"
        assertTrue(members.read(owner).any { it.name == "string" })
        assertTrue(members.resourceGroup(owner))
        assertEquals("title", members.read("$owner\$string").single().name)
        assertTrue(used.matches(inputs(value = "updated")))
        assertTrue(used.matches(inputs(extra = setOf(ProjectR.Symbol("color", "other")))))
        assertFalse(used.matches(inputs(extra = setOf(ProjectR.Symbol("string", "other")))))
        assertFalse(used.matches(inputs(field = "renamed")))
        assertFalse(used.matches(inputs(pkg = "org.changed")))
        assertTrue(used.matches(inputs()))
    }

    @Test fun lateAndOverBudgetCallsCannotReplaceNewerWarnings() {
        val cache = EditorChecks.CallCache()
        val file = temp.newFile("main.lua")
        fun result(id: String) = EditorChecks.Calls(id, AnalysisInputs.Dependencies(), emptyList())
        val current = result("current")
        cache.publish(file, null, current)
        cache.publish(file, null, result("late"))
        val large = result("large")
        repeat(129) { large.used.visibility["demo.Type$it"] = true }
        cache.publish(file, current, large)
        assertSame(current, cache.read(file))
    }

    @Test fun changedInputsOnlyInvalidateObservedDeclarationsAndVisibility() {
        val cache = ProjectAnalysis()
        val context = EditorChecks.Project(temp.root, emptyMap())
        val sources = mapOf("api.lua" to "import 'demo.Api' as A\nreturn A.lookup(false)",
            "lib.lua" to "import 'demo.IndexedApi' as B\nreturn B.lookup(false)",
            "ui.lua" to "import 'androidx.core.view.ViewCompat' as V\nreturn V.isAttachedToWindow()",
            "pure.lua" to "return 1", "math.lua" to "import 'java.lang.Math' as M\nreturn M.max(1,2)")
        val api = "package demo; public class Api { public static int lookup(int x){return 1;} }"
        val name = "demo.IndexedApi"
        val bytes = requireNotNull(javaClass.getResourceAsStream("/demo/IndexedApi.class")).use { it.readBytes() }
        val index = com.nekolaska.config.LibraryIndex.read(mapOf(name to bytes))
        fun check(text: String, library: Boolean, runtime: String) : Map<String, ProjectAnalysis.Facts> {
            val config = com.nekolaska.config.ProjectConfig.parse("""{"appName":"Test","packageName":"org.example","runtime":"$runtime","trustedJava":true}""")
            val inputs = AnalysisInputs(config, mapOf("java/demo/Api.java" to text), if (library) index else null)
            return sources.mapValues { (path, code) -> cache.read(temp.root, path, code, true, true, context, inputs) }
        }
        var previous = check(api, false, "lite")
        fun changed(next: Map<String, ProjectAnalysis.Facts>, vararg paths: String) {
            assertEquals(paths.toSet(), sources.keys.filter { previous[it] !== next[it] }.toSet())
            previous = next
        }
        assertTrue(previous.getValue("api.lua").warnings.any { "lookup" in it })
        changed(check(api.replace("return 1", "return 2"), false, "lite"))
        val fixed = api.replace("int x", "boolean x")
        changed(check(fixed, false, "lite"), "api.lua")
        assertFalse(previous.getValue("api.lua").warnings.any { "lookup" in it })
        changed(check(fixed, true, "lite"), "lib.lua")
        changed(check(fixed, true, "androidx"), "ui.lua")
        changed(check(fixed, false, "androidx"), "lib.lua")
    }

    @Test fun projectChecksAlsoTrackJavaDraftsOutsideTheActiveLuaFile() {
        val main = temp.newFile("main.lua")
        temp.newFile("nelua.json").writeText("""{"appName":"Test","packageName":"org.example","trustedJava":true}""")
        temp.newFile("caller.lua").writeText("import 'demo.Api' as A\nreturn A.lookup(false)")
        val java = temp.newFolder("java", "demo").resolve("Api.java")
        val source = "package demo; public class Api { public static int lookup(int x){return 1;} }"
        java.writeText(source)
        fun report(text: String) = NeLuaProject.snapshot(temp.root, main, "return require('caller')", includeAdvice = true,
            direct = true, overlays = mapOf(java to text)).report
        assertTrue("lookup" in report(source))
        assertFalse("lookup" in report(source.replace("int x", "boolean x")))
        assertTrue("lookup" in report(source))
    }

    @Test fun projectSizedFilesAreRetainedAndFailuresAndOldestEntriesAreEvicted() {
        val cache = ProjectAnalysis()
        fun read(name: String, value: String = "return 1") = cache.read(temp.root, name, value, false, true)
        val first = read("main.lua")
        repeat(com.nekolaska.language.ApplicationModules.MAX_MODULES) { read("m$it.lua") }
        assertNotSame(first, read("main.lua"))
        val large = "return 1 --" + " ".repeat(32 * 1024)
        assertSame(read("large.lua", large), read("large.lua", large))
        for (source in listOf("local a =", "return 1 --" + " ".repeat(128 * 1024)))
            assertNotSame(read("other.lua", source), read("other.lua", source))
    }
}
