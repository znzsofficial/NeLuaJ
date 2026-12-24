package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.LuaLexer
import com.nekolaska.layout.ResourceArchive
import com.nekolaska.layout.LayoutSpec
import com.nekolaska.language.RunSnapshot
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NeLuaProjectTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun drawViewChecksTheSameDraftAndOwnerAsTheBuild() {
        val main = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        val source = "--@preview-view demo.MeterView extends android.view.View onDraw(android.graphics.Canvas)\nreturn 1"
        fun check(body: String, owner: Boolean) = NeLuaProject.snapshot(temp.root, main, body,
            direct = true, overlays = mapOf(config to """{"appName":"Demo","packageName":"demo.test",
                "trustedJava":true,"experimentalSyncUi":$owner,"jvmModules":[]}"""))
        assertEquals(1, check(source, false).sourceIssue?.line)
        assertEquals(1, check(source.replace("onDraw", "onClick"), true).sourceIssue?.line)
        val valid = check(source, true)
        assertEquals(valid.report, source, valid.sources["main.lua"])
    }

    @Test fun allOpenDraftsReachChecksAndTheDirectPhoneArchiveWithoutPublishing() {
        val main = temp.newFile("main.lua")
        val other = temp.newFile("other.lua").apply { writeText("return broken") }
        val saved = temp.newFile("saved.lua").apply { writeText("return true") }
        val config = temp.newFile("nelua.json").apply { writeText("invalid") }
        val table = temp.newFolder("res", "values").resolve("strings.json").apply { writeText("{}") }
        val asset = temp.newFolder("assets").resolve("label.txt").apply { writeText("disk") }
        val active = "return require('other')"
        val drafts = linkedMapOf(main to active, other to "--!nelua\nreturn res.string.label",
            config to """{"appName":"Demo","packageName":"org.demo","jvmModules":["other.lua"]}""",
            table to """{"label":"未保存"}""", asset to "draft")
        for (check in listOf(false, true)) {
            val snapshot = NeLuaProject.snapshot(temp.root, main, active, includeAdvice = check,
                direct = true, checkJvmModules = true, overlays = drafts)
            assertEquals(snapshot.report, setOf(saved), snapshot.versions.keys)
            val out = java.io.ByteArrayOutputStream()
            RunSnapshot.write(out, snapshot.sources, snapshot.assets)
            val files = RunSnapshot.read(out.toByteArray().inputStream())
            assertEquals(active, files.getValue("main.lua").decodeToString())
            assertEquals(drafts[other], files.getValue("other.lua").decodeToString())
            assertEquals(drafts[config], files.getValue("nelua.json").decodeToString())
            assertEquals("draft", files.getValue("assets/label.txt").decodeToString())
            val catalog = ResourceArchive.read(files.getValue("assets/nelua.values").inputStream())
            assertEquals("未保存", catalog.resolve("@string/label", "en", false))
        }
        assertEquals("invalid", config.readText())
        assertEquals("disk", asset.readText())
        assertEquals("return broken", other.readText())
        val changed = NeLuaProject.snapshot(temp.root, main, active, direct = true, overlays = drafts) {
            other.writeText("return 2")
        }
        assertTrue(changed.sources.isEmpty() && "已改变" in changed.report)
    }

    @Test fun siblingErrorsAndExportChecksUseLiveTextWithoutDiskNavigationTokens() {
        val main = temp.newFile("main.lua")
        val other = temp.newFile("other.lua").apply { writeText("local M={} function M.old() end return M") }
        val config = temp.newFile("nelua.json").apply { writeText("""{"appName":"Demo","packageName":"org.demo"}""") }
        val code = "local m=require('other')\nm.old()\nm.new()"
        val draft = "-- 🙂\r\nreturn missing"
        val failed = NeLuaProject.snapshot(temp.root, main, code, direct = true, overlays = mapOf(other to draft))
        val issue = requireNotNull(failed.sourceIssue)
        assertEquals(other, issue.file)
        assertEquals(draft.indexOf("missing"), issue.offset)
        assertNull(issue.version)
        val invalid = NeLuaProject.snapshot(temp.root, main, code, overlays = mapOf(config to "{\n\"name\":}"))
        assertEquals(2, requireNotNull(invalid.configIssue).line)
        assertNull(requireNotNull(invalid.configIssue).version)
        val report = requireNotNull(ProjectCompletion.scanCalls(temp.root.path, main.path, code,
            mapOf(other to "local M={} function M.new() end return M")))
        // A NeLua signature list alone cannot prove the absence of other members.
        assertTrue(report.findings.isEmpty())
        val prefix = "local m=require('other')\nm.n"
        val drafts = mapOf(other to "return {new=function() end}")
        val hint = requireNotNull(ProjectCompletion.complete(temp.root.path, main.path, prefix, prefix.length, drafts))
        assertEquals("new", hint.items.rows.single().label)
        assertTrue(hint.valid(temp.root, main, drafts))
        assertFalse(hint.valid(temp.root, main))
    }

    @Test fun draftInputsCannotBypassInventoryOrSharedBudgets() {
        val root = temp.newFolder("project")
        val main = root.resolve("main.lua").apply { writeText("return 1") }
        val other = root.resolve("other.lua").apply { writeText("return 2") }
        val ignored = root.resolve("build").apply { mkdir() }.resolve("old.lua").apply { writeText("return 1") }
        val files = (1..16).associate { root.resolve("file$it.lua").apply { writeText("return 1") } to "return 2" }
        NeLuaProject.snapshot(root, main, "return 1", overlays = files - files.keys.last())
        for (bad in listOf(files, mapOf(main to "return 0"), mapOf(ignored to "return 1"),
            mapOf(other to "x".repeat(LuaLexer.MAX_BYTES + 1)), mapOf(other to "--\u0000"),
            mapOf(root.resolve("missing.lua") to "return 1"), mapOf(temp.newFile("outside.lua") to "return 1"))) {
            assertThrows(IllegalArgumentException::class.java) {
                NeLuaProject.snapshot(root, main, "return 1", overlays = bad)
            }
        }
    }

    @Test fun directSnapshotsCheckFrozenPathsEvenWithoutAdvice() {
        val main = temp.newFile("main.lua").apply { writeText("return 1") }
        val text = "{\"appName\":\"🙂\",\"packageName\":\"org.demo\",\r\n" +
            "\"jvmModules\":[\"main.lua\",\r\n \"lib/step.lua\"]}"
        val config = temp.newFile("nelua.json").apply { writeText(text) }
        val run = NeLuaProject.snapshot(temp.root, main, main.readText(), direct = true)
        assertTrue(run.sources.isEmpty())
        val checked = NeLuaProject.snapshot(temp.root, main, main.readText(), includeAdvice = true, direct = true)
        val missing = requireNotNull(checked.configIssue)
        assertEquals(missing.offset, requireNotNull(run.configIssue).offset)
        assertNotNull(missing.version)
        assertEquals(3, missing.line)
        assertEquals(text.indexOf("\"lib/step.lua\""), missing.offset)
        val draft = text.replace("step.lua", "new.lua")
        val pack = NeLuaProject.snapshot(temp.root, config, draft, direct = true, checkJvmModules = true)
        assertTrue(pack.sources.isEmpty())
        assertNull(requireNotNull(pack.configIssue).version)
        assertTrue("lib/new.lua" in pack.report)
        val stale = NeLuaProject.snapshot(temp.root, config, draft, direct = true, checkJvmModules = true) {
            temp.newFolder("lib").resolve("new.lua").writeText("return 2")
        }
        assertNull(stale.configIssue)
        assertTrue(stale.report, "已改变" in stale.report)
        val fixed = NeLuaProject.snapshot(temp.root, config, draft, direct = true, checkJvmModules = true)
        assertTrue(fixed.report, "lib/new.lua" in fixed.sources)
    }

    @Test fun configBufferControlsIdentityAndDiagnosticsWithoutTouchingDisk() {
        val root = temp.root
        val main = temp.newFile("main.lua").apply { writeText("return function() end") }
        val config = temp.newFile("nelua.json").apply { writeText("{broken") }
        val header = "{\"appName\":\"Demo😀\",\"packageName\":\"org.example.demo\","
        val text = "$header\r\n\"pages\":{\r\n\"detail\":\"main\"}}"
        val snapshot = NeLuaProject.snapshot(root, config, text)
        assertTrue(snapshot.report, "main.lua" in snapshot.sources)
        assertArrayEquals(text.toByteArray(), snapshot.assets["nelua.json"])
        assertEquals(setOf(main), snapshot.versions.keys)
        assertEquals("{broken", config.readText())
        val invalid = text.replace("\"main\"", "\"missing\"")
        val issue = requireNotNull(NeLuaProject.snapshot(root, config, invalid).configIssue)
        assertNull(issue.version)
        assertEquals(3, issue.line)
        assertEquals(invalid.indexOf("\"detail\""), issue.offset)
        val syntax = requireNotNull(NeLuaProject.snapshot(root, config, "{\n\"appName\": }").configIssue)
        assertEquals(2, syntax.line)
        assertNull(syntax.version)
        val stale = NeLuaProject.snapshot(root, config, invalid) { main.writeText("return 1") }
        assertNull(stale.configIssue)
        assertTrue("已改变" in stale.report)
    }

    @Test fun editingAResourceTableUsesTheSameBytesInPreviewAndPhoneArchive() {
        val root = temp.root
        temp.newFile("main.lua").writeText("--!nelua\nreturn res.string.title")
        val values = temp.newFolder("res", "values")
        val file = values.resolve("strings.json").apply { writeText("""{"title":"disk"}""") }
        val text = """{"title":"未保存😀"}"""
        values.resolve("preview.tmp").writeText("{}")
        val snapshot = NeLuaProject.snapshot(root, file, text)
        assertTrue(snapshot.report, "main.lua" in snapshot.sources)
        assertFalse(file in snapshot.versions)
        val archive = ResourceArchive.read(snapshot.assets.getValue("assets/nelua.values").inputStream())
        for (catalog in listOf(archive, ProjectResources.load(root, file, text)))
            assertEquals("未保存😀", catalog.resolve("@string/title", "en", false))
        assertEquals("disk", ProjectResources.load(root).resolve("@string/title", "en", false))
        assertThrows(IllegalArgumentException::class.java) { NeLuaProject.snapshot(root, file, "invalid") }
        assertThrows(IllegalArgumentException::class.java) { ProjectResources.load(root, file, "invalid") }
    }

    @Test fun ignoresPrivatePathsWithoutDiscardingTheCurrentTextAsset() {
        val root = temp.root
        temp.newFile("main.lua").writeText("return function() end")
        temp.newFolder("build").resolve("old.lua").writeText("return absent")
        temp.newFolder(".git").resolve("config.lua").writeText("return absent")
        val assets = temp.newFolder("assets")
        val note = assets.resolve("message.txt").apply { writeText("saved") }
        val hidden = assets.resolve(".private.txt").apply { writeText("private") }
        assets.resolve("signing.P12").writeText("private")
        assets.resolve("local.properties").writeText("private")
        assets.resolve("notes.tmp").writeText("tmp")
        val image = assets.resolve("logo.png").apply { writeBytes(byteArrayOf(0, -1, 2)) }
        val snapshot = NeLuaProject.snapshot(root, note, "编写中😀")
        assertEquals(setOf("main.lua"), snapshot.sources.keys)
        assertEquals(setOf("assets/logo.png", "assets/message.txt"), snapshot.assets.keys)
        assertArrayEquals(image.readBytes(), snapshot.assets["assets/logo.png"])
        assertArrayEquals("编写中😀".toByteArray(), snapshot.assets["assets/message.txt"])
        assertTrue("排除" in snapshot.report)
        assertFalse(note in snapshot.versions)
        assertEquals("saved", note.readText())
        for (file in listOf(hidden, image, root.resolve("build/old.lua"))) {
            assertThrows(IllegalArgumentException::class.java) { NeLuaProject.snapshot(root, file, "replacement") }
        }
        for (text in listOf("bad\u0000", "\ud800", "\u001bLua")) {
            assertThrows(IllegalArgumentException::class.java) { NeLuaProject.snapshot(root, note, text) }
        }
    }

    @Test fun protectedImagesAreUnavailableInTablesDirectPreviewAndConfiguration() {
        val root = temp.root
        val file = temp.newFile("main.lua").apply { writeText("return 1") }
        val path = "assets/cache/icon.png"
        temp.newFolder("assets", "cache").resolve("icon.png").writeText("ignored")
        val table = temp.newFolder("res", "values").resolve("images.json")
        table.writeText("""{"logo":"$path"}""")
        assertThrows(IllegalArgumentException::class.java) { ProjectResources.load(root) }
        assertThrows(IllegalArgumentException::class.java) { NeLuaLayoutPreview.image(root, path) }
        assertTrue("缺少图片" in NeLuaProject.check(root.path, file.path, file.readText()))
        val config = temp.newFile("nelua.json")
        val json = """{"appName":"Demo","packageName":"org.example.demo","icon":"$path"}"""
        config.writeText(json)
        assertNull(NeLuaConfig.read(root.path)?.icon)
        val failure = NeLuaProject.snapshot(root, config, json)
        assertTrue(failure.sources.isEmpty())
        assertTrue("icon" in requireNotNull(failure.configIssue).message)
    }

    @Test fun aReadmeMayRunTheDiskProjectButNotHideUnauthorisedInputs() {
        val root = temp.newFolder("project")
        val main = root.resolve("main.lua").apply { writeText("return function() end") }
        val readme = root.resolve("README.md").apply { writeText("notes") }
        val snapshot = NeLuaProject.snapshot(root, readme, "return undefined")
        assertTrue(snapshot.report, "main.lua" in snapshot.sources && "不参与构建" in snapshot.report)
        assertTrue(snapshot.assets.isEmpty())
        assertNotNull(snapshot.versions[main])
        val changed = NeLuaProject.snapshot(root, readme, "") { main.writeText("return 3") }
        assertTrue(changed.sources.isEmpty())
        for (bad in listOf(temp.newFile("other.md"), root.resolve("missing.lua"),
            root.resolve("folder/../README.md"), root.resolve("missing.md"))) {
            assertThrows(IllegalArgumentException::class.java) { NeLuaProject.snapshot(root, bad, "return 1") }
        }
    }

    @Test fun aMissingImportPointsToTheOriginalRequireExpression() {
        val main = temp.newFile("main.lua")
        val code = "-- 😀\nreturn require('missing')"
        val issue = requireNotNull(NeLuaProject.snapshot(temp.root, main, code).sourceIssue)
        assertEquals(code.indexOf("require"), issue.offset)
        assertEquals(2, issue.line)
        assertNull(issue.version)
    }

    @Test fun directPreflightBudgetsTheOriginalTextEvenWhenExpansionWouldOverflow() {
        val file = temp.newFile("main.lua")
        val source = "local n = 0 n += 1 return n --".padEnd(LuaLexer.MAX_BYTES, 'x')
        val compatibility = NeLuaProject.snapshot(temp.root, file, source)
        assertTrue(compatibility.report, compatibility.sources.isEmpty() && "LIMIT" in compatibility.report)
        val direct = NeLuaProject.snapshot(temp.root, file, source, direct = true)
        assertEquals(direct.report, source, direct.sources["main.lua"])
        val stale = NeLuaProject.snapshot(temp.root, file, source, direct = true) { temp.newFile("new.lua") }
        assertTrue(stale.report, stale.sources.isEmpty() && "已改变" in stale.report)
    }

    @Test fun applicationIssuesUseLiveBufferOrVerifiedModule() {
        val main = temp.newFile("main.lua").apply { writeText("return 1") }
        val source = "-- 😀\r\nreturn missing"
        val snapshot = NeLuaProject.snapshot(temp.root, main, source)
        val local = requireNotNull(snapshot.sourceIssue)
        assertEquals(main, local.file)
        assertNull(local.version)
        assertEquals(2, local.line)
        assertEquals(source.indexOf("missing"), local.offset)
        assertTrue(snapshot.report, "main.lua:2" in snapshot.report && "missing" in snapshot.report)
        val other = temp.newFile("other.lua").apply { writeText(source) }
        val result = NeLuaProject.snapshot(temp.root, main, "return require('other')")
        val remote = requireNotNull(result.sourceIssue)
        assertEquals(other, remote.file)
        assertEquals(LuaDefinitions.read(other, LuaLexer.MAX_BYTES)?.version, remote.version)
        assertNotNull(remote.version)
        assertEquals(local.offset, remote.offset)
        val stale = NeLuaProject.snapshot(temp.root, main, "return 1") { other.writeText("return 2") }
        assertNull(stale.sourceIssue)
    }

    @Test fun valuesReachPhoneAndPreviewWithSameUnitsAndFallback() {
        val main = temp.newFile("main.lua")
        val root = temp.root
        val values = temp.newFolder("res", "values")
        val title = values.resolve("strings.json").apply { writeText("""{"title":"Default"}""") }
        temp.newFolder("res", "values-zh").resolve("strings.json").writeText("""{"title":"标题"}""")
        values.resolve("dimens.json").writeText("""{"title":"18sp","gap":"8dp"}""")
        val code = "--!nelua\nreturn res.string.title"
        val snapshot = NeLuaProject.snapshot(root, main, code)
        assertTrue(snapshot.report, snapshot.sources.isNotEmpty())
        val out = java.io.ByteArrayOutputStream()
        RunSnapshot.write(out, snapshot.sources, snapshot.assets)
        val bytes = RunSnapshot.read(out.toByteArray().inputStream()).getValue("assets/nelua.values")
        val catalog = ResourceArchive.read(bytes.inputStream())
        assertEquals(ProjectResources.references(root), catalog.references())
        val tree = NeLuaLayoutPreview.read("""--!nelua
return {"Text", text="@string/title", textSize="@dimen/title", padding="@dimen/gap"}""")
        for (table in listOf(catalog, ProjectResources.load(root))) {
            val resources = LayoutSpec.Resources(table, "zh-HK", true)
            val node = LayoutSpec.parse(tree, resources)
            assertEquals("标题", node.get("text"))
            assertEquals(18, node.get("textSize"))
            assertEquals(8, node.get("padding"))
            for (key in listOf("@string/title", "@dimen/title", "@dimen/missing"))
                assertThrows(IllegalArgumentException::class.java) {
                    LayoutSpec.parse(tree + ("padding" to key), resources)
                }
        }
        assertTrue("已改变" in NeLuaProject.inspect(root, main, code) { title.writeText("{}") })
    }

    @Test fun staticLayoutRejectsMissingAndInvalidNightResources() {
        val main = temp.newFile("main.lua")
        val root = temp.root
        val layout = temp.newFolder("res", "layout").resolve("main.lua")
        layout.writeText("--!nelua\nreturn {'Text',textSize='@dimen/title'}")
        fun report() = NeLuaProject.check(root.path, main.path, "return 1")
        assertTrue(report(), "res/layout/main.lua:2" in report() && "未找到资源" in report())
        root.resolve("res/values").apply { mkdir() }.resolve("dimens.json").writeText("""{"title":"18sp"}""")
        root.resolve("res/values-night").apply { mkdir() }.resolve("dimens.json").writeText("""{"title":"200sp"}""")
        assertTrue(report(), "范围" in report())
    }

    @Test fun missingImageAndReservedPathFailBeforePackaging() {
        val main = temp.newFile("main.lua")
        val values = temp.newFolder("res", "values")
        values.resolve("images.json").writeText("""{"logo":"assets/logo.png"}""")
        fun report() = NeLuaProject.check(temp.root.path, main.path, "return 1")
        assertTrue(report(), "缺少图片" in report())
        temp.newFolder("assets").resolve("nelua.values").writeText("reserved")
        assertTrue(report(), "保留" in report())
    }

    @Test fun defaultLayoutIsPreviewableAndIncludedInPhoneSnapshot() {
        val files = java.io.File("../../ide/content/src/main/assets/templates/nelua/files")
        temp.newFile("nelua.json").writeText(files.resolve("nelua.json.tpl").readText()
            .replace("{{appNameJson}}", "\"Counter\"")
            .replace("{{packageNameLua}}", "\"org.example.counter\""))
        val code = files.resolve("main.lua.tpl").readText()
        val main = temp.newFile("main.lua").apply { writeText(code) }
        val layout = temp.newFolder("res", "layout").resolve("main.lua")
        val text = files.resolve("layout.lua.tpl").readText().replace("{{appNameLua}}", "\"测试 😀\"")
        layout.writeText(text)
        val tree = com.nekolaska.layout.LayoutSpec.parse(NeLuaLayoutPreview.read(text))
        assertEquals("测试 😀", tree.children.first().get("text"))
        val snapshot = NeLuaProject.snapshot(temp.root, main, code, direct = true)
        assertEquals(snapshot.report, setOf("main.lua", "res/layout/main.lua"), snapshot.sources.keys)
    }

    @Test fun moduleContractsUseUnsavedCallerOrCalleeAndNeverBlockPacking() {
        val main = temp.newFile("main.lua")
        val api = temp.newFolder("user").resolve("init.lua")
        val code = "--!nelua\nlocal u=require('user')\nreturn function()\nlocal id: String = u.load(false)\nreturn id end"
        val lib = "--!nelua\nlocal function load(flag: Int): Int return flag end\nreturn {load=load}"
        main.writeText("return function() end")
        api.writeText(lib)
        val report = NeLuaProject.inspect(temp.root, main, code)
        assertTrue(report, "main.lua:4 · user.load" in report && "boolean" in report && "返回 integer" in report)
        val pack = NeLuaProject.snapshot(temp.root, main, code)
        assertTrue(pack.report, pack.sources.size == 2 && "user.load" !in pack.report)
        main.writeText(code)
        val fixed = lib.replace("flag: Int): Int return flag", "flag: Boolean): String return 'ok'")
        assertFalse("user.load" in NeLuaProject.inspect(temp.root, api, fixed))
        assertEquals(lib, api.readText())
        assertTrue("已改变" in NeLuaProject.inspect(temp.root, main, code) { api.writeText(fixed) })
    }
    private val source = "--!nelua\nlocal u: table? = require('user')\nreturn u?.name ?? 'guest'"

    @Test fun projectAdviceUsesUnsavedTextWithoutAffectingPackaging() {
        val main = temp.newFile("main.lua")
        val code = "--!nelua\nlocal username='test'\nreturn function() return usernmae end"
        val report = NeLuaProject.inspect(temp.root, main, code)
        assertTrue(report, "main.lua:3" in report && "username" in report && "usernmae" in report)
        assertTrue(NeLuaProject.snapshot(temp.root, main, code).sources.isEmpty())
        val valid = "--!nelua\nlocal function f(a) return a end\nreturn function() return f() end"
        assertTrue("实际传入" in NeLuaProject.inspect(temp.root, main, valid))
        val snapshot = NeLuaProject.snapshot(temp.root, main, valid)
        assertTrue(snapshot.report, "main.lua" in snapshot.sources && "实际传入" !in snapshot.report)
    }

    @Test fun dependenciesInDefaultsUseOriginalModuleAndLine() {
        val main = temp.newFile("main.lua")
        val code = "--!nelua\nlocal f = (x = require('settings')) => x\nreturn () => f()"
        val report = NeLuaProject.inspect(temp.root, main, code)
        assertTrue(report, "main.lua:2：缺少模块 settings" in report)
        temp.newFile("settings.lua").writeText("return {}")
        val result = NeLuaProject.snapshot(temp.root, main, code)
        assertTrue(result.report, "main.lua" in result.sources)
    }

    @Test fun nativeDialectIsAlwaysEnabledAndKeepsLineNumbers() {
        assertTrue(EditorDialect.usesNeLua("return 1"))
        assertTrue(EditorDialect.usesNeLua("\uFEFF--!nelua\r\n"))
        val preview = NeLuaSource.preview(source)
        assertNull(preview.error)
        assertEquals(3, preview.code!!.lines().size)
        assertTrue(preview.code!!.startsWith("--!nelua"))
        assertEquals(LuaSyntax.Status.OK, LuaSyntax.check(preview.code!!).status)
    }

    @Test fun checksUnsavedBufferAndNestedImportsWithoutExecutingOrOverwriting() {
        val root = temp.root
        val current = temp.newFile("main.lua").apply { writeText("return require('disk')") }
        assertTrue(NeLuaProject.check(root.path, current.path, source).contains("main.lua:2：缺少模块 user"))
        val user = temp.newFolder("user").resolve("init.lua")
        user.writeText("local function f(require) return require('shadow') end return {}")
        val report = NeLuaProject.check(root.path, current.path, source)
        assertTrue(report, report.contains("未发现"))
        assertEquals("return require('disk')", current.readText())
        user.writeText("return function() return require(key) end")
        assertTrue(NeLuaProject.check(root.path, current.path, source).contains("静态模块名"))
        assertTrue(NeLuaProject.inspect(root, current, source) { user.writeText("return {}") }.contains("已改变"))
        assertTrue(NeLuaProject.inspect(root, current, source) { temp.newFile("user.lua") }.contains("已改变"))
        assertTrue(NeLuaProject.check(root.path, current.path, source).contains("重复模块"))
    }
}
