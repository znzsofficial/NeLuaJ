package com.nekolaska.home

import com.nekolaska.config.ProjectConfig
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.language.LuaLexer
import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException

class LegacyProjectCopyTest {
    @get:Rule val temp = TemporaryFolder()
    private val config = """
        app_name = '测试😀'
        package_name = 'org.demo.one'
        ver_name = '1.02'
        ver_code = '17'
        min_sdk = '26'
        user_permission = {'INTERNET'}
    """.trimIndent()

    private fun old(main: String = "return function() end", init: String = config): File =
        temp.newFolder("old").apply {
            resolve("init.lua").writeText(init)
            resolve("main.lua").writeText(main)
        }

    private fun noStage() {
        assertTrue(temp.root.list()!!.none { it.startsWith(".neluaj-stage-") })
    }

    @Test fun unresolvedOldSyntaxStillFlagsLiteralHostImportsAsTentative() {
        val source = old("import \"com.androlua.LuaDrawable\"\n-- import \"com.fake.Ignore\"\nlocal x = (")
        val report = LegacyProjectCopy.inspect(source).warnings.joinToString()
        assertTrue(report, "com.androlua.LuaDrawable" in report && "人工核对" in report)
        assertTrue(report, "ui.drawable" in report)
        assertFalse("com.fake.Ignore" in report)
    }

    @Test fun legacyRuntimeFixtureReportsLayoutEntryAndAliasedJavaDependencies() {
        val fixture = File("../../tools/runtime-audit/R0_legacy")
        val source = old(fixture.resolve("main.lua").readText(), fixture.resolve("init.lua").readText())
        val preview = LegacyProjectCopy.inspect(source)
        val report = preview.warnings.joinToString()
        for (evidence in listOf("入口函数", "布局与页面", "luajava（main.lua:2）",
                "androidx.navigation.NavController", "com.airbnb.lottie.LottieAnimationView")) {
            assertTrue(report, evidence in report)
        }
        assertFalse(report, "android.widget.TextView" in report)
        val copy = LegacyProjectCopy.create(preview)
        assertFalse(ProjectConfig.parse(copy.resolve("nelua.json").readBytes()).trustedJava)
        assertArrayEquals(fixture.resolve("main.lua").readBytes(), copy.resolve("main.lua").readBytes())
        assertFalse(source.resolve("nelua.json").exists())
    }

    @Test fun networkTemplateIdentifiesMissingModulesAndOptionalPermissionsWithoutGrantingThem() {
        val fixture = File("../../tests/fixtures/legacy-templates/network_data/files")
        val source = old(fixture.resolve("main.lua.tpl").readText(),
            config.replace("'INTERNET'", "'INTERNET','android.permission.CAMERA','WRITE_EXTERNAL_STORAGE'"))
        source.resolve("app").mkdir()
        fixture.resolve("app/request.lua.tpl").copyTo(source.resolve("app/request.lua"))
        source.resolve("app/state.lua").writeText("return {}")
        val preview = LegacyProjectCopy.inspect(source)
        val report = preview.warnings.joinToString()
        for (evidence in listOf("app.screen（main.lua:2）", "okhttp3.OkHttpClient", "init.lua:6", "android.permission.CAMERA",
                "WRITE_EXTERNAL_STORAGE", "不在可选权限清单")) assertTrue(report, evidence in report)
        assertFalse(report, "app.state" in report)
        val copy = LegacyProjectCopy.create(preview)
        assertTrue(ProjectConfig.parse(copy.resolve("nelua.json").readBytes()).permissions.isEmpty())
    }

    @Test fun nativeTopLevelShowsBothOptionsAndNeverAuthorizesTheCopy() {
        val source = old("-- old page\nactivity.setContentView(loadlayout({}))",
            config + "\ntrustedJava = true\nexperimentalSyncUi = true")
        val preview = LegacyProjectCopy.inspect(source)
        val report = preview.warnings.joinToString()
        for (term in listOf("main.lua:2", "默认协程页面", "入口函数", "ui.inflate",
                "原生同步页面", "trustedJava", "experimentalSyncUi")) assertTrue(report, term in report)
        val copy = LegacyProjectCopy.create(preview)
        val parsed = ProjectConfig.parse(copy.resolve("nelua.json").readBytes())
        assertFalse(parsed.trustedJava)
        assertFalse(parsed.experimentalSyncUi)
        for (term in listOf("复制完成", "静态扫描", "尚未编译", "待修改", "main.lua:2", "未运行", "未安装"))
            assertTrue(preview.summary, term in preview.summary)
        assertArrayEquals(source.resolve("main.lua").readBytes(), copy.resolve("main.lua").readBytes())
    }

    @Test fun entryCheckSeparatesFunctionsInvalidValuesAndUnknownResults() {
        val root = old()
        fun report(code: String): String {
            root.resolve("main.lua").writeText(code)
            return LegacyProjectCopy.inspect(root).warnings.joinToString()
        }
        for (code in listOf("return (function() end)", "local function page() end return page",
                "local page = function() end return page", "local activity, loadlayout = {}, {} return function() end")) {
            val valid = report(code)
            for (wrong in listOf("入口函数", "首个返回值", "experimentalSyncUi")) assertFalse(valid, wrong in valid)
        }
        val table = report("-- comment\nreturn ({}), function() end")
        assertTrue(table, "main.lua:2" in table && "布局表" in table)
        val scalar = report("return nil, function() end")
        assertTrue(scalar, "首项返回了常量" in scalar)
        val uncertain = report("local function page() end page = read() return page")
        assertTrue(uncertain, "首个返回值" in uncertain)
        val missing = report("local function helper() return function() end end")
        assertTrue(missing, "未见直接返回" in missing)
        val unreadable = report("return function(")
        assertTrue(unreadable, "main.lua 未能完整解析" in unreadable)
    }

    @Test fun platformJavaImportRequiresTrustReviewWithoutSuggestingNativeUiOrMissingLibraries() {
        val report = LegacyProjectCopy.inspect(old("-- old Java\nimport 'android.widget.TextView'\nreturn function() end"))
            .warnings.joinToString()
        assertTrue(report, "main.lua:2" in report && "trustedJava" in report)
        for (wrong in listOf("experimentalSyncUi", "外部 Java 依赖", "入口函数"))
            assertFalse(report, wrong in report)
    }

    @Test fun editedFileTransferProjectReportsDocumentAndAssetMigrationWithoutRewritingFiles() {
        // The historical demo2 snapshot has these same sources and two renamed scratch files.
        val fixture = File("../../tests/fixtures/legacy-templates/file_transfer/files")
        val source = old(fixture.resolve("main.lua.tpl").readText())
        for (path in listOf("app/document_io.lua.tpl", "res/string/init.lua", "res/raw/sample.json")) {
            val target = source.resolve(path.removeSuffix(".tpl"))
            target.parentFile.mkdirs()
            fixture.resolve(path).copyTo(target)
        }
        source.resolve("app/tree-renamed.lua").writeText("")
        source.resolve("res/tree-check.lua").writeText("")
        val originals = source.walkTopDown().filter { it.isFile }.associate {
            it.relativeTo(source).invariantSeparatorsPath to it.readBytes()
        }
        val preview = LegacyProjectCopy.inspect(source)
        val report = preview.warnings.joinToString()
        for (evidence in listOf("saf.pickDocument", "file.pick", "file.read", "main.lua:62",
                "saf.createDocument", "await file.save(name, text)", "二进制文件需单独迁移",
                "main.lua:77", "activity.getContentResolver",
                "Task.compat", "IO 线程", "main.lua:35", "res.raw", "asset.read", "app/document_io.lua:65",
                "res/values/strings.json", "app/tree-renamed.lua", "res/tree-check.lua"))
            assertTrue("缺少迁移提示：$evidence\n$report", evidence in report)
        assertEquals(1, preview.warnings.count { "activity.getContentResolver" in it })
        val copy = LegacyProjectCopy.create(preview)
        for ((name, bytes) in originals) {
            assertArrayEquals(name, bytes, source.resolve(name).readBytes())
            assertArrayEquals(name, bytes, copy.resolve(name).readBytes())
        }
        assertFalse(source.resolve("nelua.json").exists())
        assertFalse(copy.resolve("res/values/strings.json").exists())
        assertFalse(ProjectConfig.parse(copy.resolve("nelua.json").readBytes()).trustedJava)
    }

    @Test fun shadowedHostNamesAndChangedBindersDoNotInventDependencies() {
        val source = old("""
            -- activity, xTask and luajava.bindClass "com.fake.Ignore"
            local activity, task = {}, print
            local saf, res, xTask = {}, {}, print
            local value = res.raw
            xTask(saf.pickDocument, saf.createDocument, activity.getContentResolver)
            local t = { loadlayout = true }
            local bind = luajava.bindClass
            bind = task
            bind("com.fake.Ignore")
            return function() require(activity.module) end
        """.trimIndent(), config.replace("{'INTERNET'}", "permissions()"))
        val report = LegacyProjectCopy.inspect(source).warnings.joinToString()
        assertTrue(report, "动态 require" in report)
        assertTrue(report, "user_permission" in report)
        for (wrong in listOf("com.fake", "布局与页面", "异步与网络", "入口函数", "saf.",
                "res.raw", "Task.compat", "activity.getContentResolver"))
            assertFalse(report, wrong in report)
    }

    @Test fun previewDoesNotFollowSourceIntoAReplacementWorkspace() {
        val workspace = temp.newFolder("projects")
        val source = workspace.resolve("old")
        Files.move(old().toPath(), source.toPath())
        val preview = LegacyProjectCopy.inspect(source)
        val moved = workspace.resolveSibling("previous")
        Files.move(workspace.toPath(), moved.toPath())
        assertTrue(workspace.mkdir())
        Files.move(moved.resolve("old").toPath(), source.toPath())
        assertTrue(runCatching { LegacyProjectCopy.create(preview) }.isFailure)
        assertEquals(listOf("old"), workspace.list()!!.toList())
        assertEquals(config, source.resolve("init.lua").readText())
    }

    @Test fun copiesOnlyReviewedFilesAndPreservesBytesWhilePublishingNewConfig() {
        val source = old("-- require('init')\r\nreturn require('data')\r\n")
        val png = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0)
        source.resolve("icon.png").writeBytes(png)
        source.resolve("data").mkdir()
        source.resolve("data/init.lua").writeText("return { title = 'hello' }")
        source.resolve("assets").mkdir()
        source.resolve("assets/message.txt").writeText("original")
        source.resolve("assets/user.P12").writeText("private")
        source.resolve(".git").mkdir()
        source.resolve(".git/config").writeText("local")
        source.resolve("build").mkdir()
        source.resolve("build/test.apk").writeText("private")
        source.resolve("history").mkdir()
        source.resolve("history/private.lua").writeText("private")
        source.resolve("unsaved.tmp").writeText("in progress")
        val preview = LegacyProjectCopy.inspect(source)
        assertEquals("测试😀", preview.appName)
        assertEquals("org.demo.one", preview.packageName)
        assertEquals("1.02", preview.versionName)
        assertEquals("17", preview.versionCode)
        assertEquals(5, preview.fileCount)
        assertTrue(preview.warnings.any { "init.lua.txt" in it })
        assertTrue(preview.warnings.any { "排除 5" in it })
        val copy = LegacyProjectCopy.create(preview, appName = "Hello \"Android\"")
        assertEquals(source.parentFile.resolve("old-NeLua"), copy)
        val json = ProjectConfig.parse(copy.resolve("nelua.json").readBytes())
        assertEquals("Hello \"Android\"", json.appName)
        assertEquals("org.demo.one", json.packageName)
        assertEquals(17L, json.versionCode)
        assertEquals("1.02", json.versionName)
        assertFalse(json.trustedJava)
        assertTrue(json.permissions.isEmpty())
        assertEquals("assets/icon.png", json.icon)
        assertArrayEquals(png, copy.resolve(json.icon).readBytes())
        for (path in listOf("main.lua", "data/init.lua", "assets/message.txt", "icon.png")) {
            assertArrayEquals(source.resolve(path).readBytes(), copy.resolve(path).readBytes())
        }
        assertEquals(config, copy.resolve("init.lua.txt").readText())
        assertEquals(config, source.resolve("init.lua").readText())
        assertFalse(source.resolve("nelua.json").exists())
        assertFalse(copy.resolve("init.lua").exists())
        for (path in listOf(".git", "history", "assets/user.P12", "build", "unsaved.tmp")) {
            assertTrue(source.resolve(path).exists())
            assertFalse(copy.resolve(path).exists())
        }
        noStage()
    }

    @Test fun keepsReferencedOrUncertainInitAtItsOriginalModulePath() {
        val root = old()
        val cases = listOf("return require('init')", "return require(name)", "local r = require\nreturn r('init')",
            "return loadfile('init.lua')()", "return require('./init')", "return require('external')", "return 1 +")
        for ((index, text) in cases.withIndex()) {
            root.resolve("main.lua").writeText(text)
            val copy = LegacyProjectCopy.create(LegacyProjectCopy.inspect(root), "copy$index")
            assertEquals(text, config, copy.resolve("init.lua").readText())
        }
        root.resolve("main.lua").writeText("return 1")
        val module = "return { appname='Demo', package_name='org.demo', version_name=1.2, version_code=7 }"
        root.resolve("init.lua").writeText(module)
        val copy = LegacyProjectCopy.create(LegacyProjectCopy.inspect(root))
        assertEquals(module, copy.resolve("init.lua").readText())
        assertEquals("Demo", ProjectConfig.parse(copy.resolve("nelua.json").readBytes()).appName)
    }

    @Test fun generatedNamesNeverReplaceDirectoriesOrCaseVariants() {
        val root = old()
        val png = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 0)
        root.resolve("icon.png").writeBytes(png)
        val paths = listOf("INIT.lua.txt/note.txt", "assets/icon.png/owned.txt")
        for (path in paths) root.resolve(path).apply { parentFile!!.mkdirs(); writeText(path) }
        val preview = LegacyProjectCopy.inspect(root)
        assertTrue(preview.warnings.any { "路径已占用" in it })
        assertTrue(preview.warnings.any { "图标路径冲突" in it })
        assertEquals(preview.fileCount + 1, preview.outputCount)
        val copy = LegacyProjectCopy.create(preview)
        assertEquals(config, copy.resolve("init.lua").readText())
        assertNull(ProjectConfig.parse(copy.resolve("nelua.json").readBytes()).icon)
        for (path in paths) {
            assertEquals(path, root.resolve(path).readText())
            assertEquals(path, copy.resolve(path).readText())
        }
        assertThrows(IllegalArgumentException::class.java) { LegacyProjectCopy.create(preview, "OLD-nelua") }
        assertTrue(copy.resolve("main.lua").isFile)
        noStage()
    }

    @Test fun renamedChunksAndNewConfigurationCannotLeakIntoAMigrationCopy() {
        val root = old()
        val preview = LegacyProjectCopy.inspect(root)
        for ((name, body) in listOf("image.png" to "\uFEFF\u001bLua",
            "data.txt" to "#!/usr/bin/lua\r\n\u001bLJ", "main.lc" to "chunk")) {
            val extra = root.resolve(name).apply { writeText(body) }
            val failure = assertThrows(IllegalArgumentException::class.java) { LegacyProjectCopy.inspect(root) }
            assertTrue(failure.message.orEmpty().contains("旧字节码"))
            assertEquals(body, extra.readText())
            assertTrue(extra.delete())
        }
        val added = root.resolve("NeLua.JSON").apply { writeText("{}") }
        assertThrows(IllegalArgumentException::class.java) { LegacyProjectCopy.create(preview) }
        assertEquals("{}", added.readText())
        assertFalse(temp.root.resolve(preview.folderName).exists())
        assertEquals(config, root.resolve("init.lua").readText())
        assertTrue(added.delete())
        val retry = LegacyProjectCopy.create(LegacyProjectCopy.inspect(root))
        assertEquals(config, retry.resolve("init.lua.txt").readText())
        noStage()
    }

    @Test fun doesNotEvaluateDynamicConfigurationOrGuessPackageName() {
        val root = old(init = "app_name = 'Demo'\npackage_name = os.execute('echo no')")
        val preview = LegacyProjectCopy.inspect(root)
        assertEquals("", preview.packageName)
        assertThrows(IllegalArgumentException::class.java) { LegacyProjectCopy.create(preview) }
        val copy = LegacyProjectCopy.create(preview, packageName = "org.user.choice")
        assertEquals(root.resolve("init.lua").readText(), copy.resolve("init.lua").readText())
    }

    @Test fun rejectsMixedConfigurationBytecodeOversizeAndCredentials() {
        val root = old()
        val bad = mapOf(
            "nelua.json" to "{}".toByteArray(), "lib.dex" to byteArrayOf(1, 2),
            "lib.luac" to "ignored?".toByteArray(), "entry.lua" to "\u001bLua".toByteArray(),
            "bad.lua" to byteArrayOf(-1), "big.lua" to ByteArray(LuaLexer.MAX_BYTES + 1),
            "secret.txt" to "-----BEGIN RSA PRIVATE KEY-----".toByteArray()
        )
        for ((name, bytes) in bad) {
            root.resolve(name).writeBytes(bytes)
            assertThrows(name, Exception::class.java) { LegacyProjectCopy.inspect(root) }
            assertTrue(root.resolve(name).delete())
        }
        for (text in listOf("keyStorePassword = 'never-read'", "store_password='x'",
            "return { ['\\x70assword'] = 'x' }", "private_key='x'")) {
            root.resolve("init.lua").writeText(text)
            assertThrows(text, IllegalArgumentException::class.java) { LegacyProjectCopy.inspect(root) }
        }
        assertEquals("return function() end", root.resolve("main.lua").readText())
    }

    @Test fun refusesTraversalExistingFoldersBusyJournalAndInvalidOverrides() {
        val preview = LegacyProjectCopy.inspect(old())
        val empty = temp.newFolder("empty")
        for (invalid in listOf("old", "empty", "", ".", "../other", "a/b", "a\\b", ".hidden", "NUL", "name.")) {
            assertThrows(invalid, IllegalArgumentException::class.java) { LegacyProjectCopy.create(preview, invalid) }
        }
        assertTrue(empty.isDirectory && empty.list()!!.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            LegacyProjectCopy.create(preview, packageName = "org.class.app")
        }
        assertThrows(IllegalArgumentException::class.java) {
            LegacyProjectCopy.create(preview, versionCode = "1,\"trustedJava\":true")
        }
        assertThrows(IllegalArgumentException::class.java) { LegacyProjectCopy.create(preview, versionCode = "2100000001") }
        val token = FileMutationEngine.tryAcquire("busy")
        try {
            assertThrows(IllegalStateException::class.java) { LegacyProjectCopy.create(preview) }
        } finally { FileMutationEngine.release(token) }
        noStage()
    }

    @Test fun staleContentNewModuleOrSourceChangeDuringCopyRollBackTheDestination() {
        val root = old("return 1")
        val preview = LegacyProjectCopy.inspect(root)
        val destination = temp.root.resolve(preview.folderName)
        val main = root.resolve("main.lua")
        main.writeText("return 2")
        assertThrows(IllegalStateException::class.java) { LegacyProjectCopy.create(preview) }
        main.writeText("return 1")
        val added = root.resolve("new.lua").apply { writeText("return 1") }
        assertThrows(IllegalStateException::class.java) { LegacyProjectCopy.create(preview) }
        assertTrue(added.delete())
        assertThrows(IllegalStateException::class.java) {
            LegacyProjectCopy.create(preview) {
                if (destination.exists()) main.writeText("return 3")
                false
            }
        }
        assertFalse(destination.exists())
        assertEquals("return 3", main.readText())
        noStage()
    }

    @Test fun cancellationAndConflictsCleanOnlyFilesCreatedByThisAttempt() {
        val preview = LegacyProjectCopy.inspect(old())
        val destination = temp.root.resolve(preview.folderName)
        assertThrows(CancellationException::class.java) {
            LegacyProjectCopy.create(preview) { destination.resolve("nelua.json").exists() }
        }
        assertFalse(destination.exists())
        val foreign = destination.resolve("owned.txt")
        assertThrows(IllegalStateException::class.java) {
            LegacyProjectCopy.create(preview) {
                if (destination.exists() && !foreign.exists()) foreign.writeText("other writer")
                false
            }
        }
        assertEquals("other writer", foreign.readText())
        assertEquals(listOf("owned.txt"), destination.list()!!.toList())
        noStage()
    }

    @Test fun templatesShareTheBoundedPublisherWithoutEscapingOrShadowingFiles() {
        val files = mapOf("nelua.json" to "{}".toByteArray(), "main.lua" to "return 1".toByteArray())
        for (path in listOf("../unsafe", "C:/unsafe", "/unsafe", "dir//name", "MAIN.LUA", "assets/../test")) {
            assertThrows(path, IllegalArgumentException::class.java) {
                ProjectTree.create(temp.root, "new", files + (path to byteArrayOf(1)))
            }
        }
        assertTrue(temp.root.list()!!.isEmpty())
        val target = ProjectTree.create(temp.root, "new", files)
        assertEquals("return 1", target.resolve("main.lua").readText())
        noStage()
    }

    @Test fun refusesLinkedFilesWhenTheTestFilesystemSupportsThem() {
        val root = old()
        val elsewhere = temp.newFile("elsewhere").apply { writeText("outside") }
        val link = root.resolve("linked.lua").toPath()
        try { Files.createSymbolicLink(link, elsewhere.toPath()) }
        catch (problem: Exception) { assumeNoException(problem) }
        assertThrows(IllegalArgumentException::class.java) { LegacyProjectCopy.inspect(root) }
        assertEquals("outside", elsewhere.readText())
    }
}
