package com.nekolaska.editor

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryCompletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val main by lazy { temp.newFile("main.lua").canonicalFile }
    private val engine = NativeCompletion()
    private val header = "import 'demo.IndexedApi' as Api\n"
    private val libs by lazy { temp.newFolder("libs") }
    private val jar by lazy {
        val names = listOf("IndexedApi", "IndexedApi\$Person", "IndexedApi\$User")
        zip(names.associate {
            val path = "demo/$it.class"
            path to requireNotNull(javaClass.getResourceAsStream("/$path")).use { stream -> stream.readBytes() }
        })
    }

    private fun zip(files: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            for ((name, data) in files) {
                out.putNextEntry(ZipEntry(name))
                out.write(data)
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun query(text: String) = engine.query(root.path, main.path, text, text.length)
    private fun members(code: String) = query(header + code)?.rows.orEmpty().map { it.label }

    @Test fun deckUsesSourceJarAndAarWithoutLoadingTheirClasses() {
        val location = System.getProperty("neluaDeckLibs")
        org.junit.Assume.assumeNotNull(location)
        val dir = java.io.File(location)
        for (name in listOf("commons-csv-1.10.0.jar", "circleimageview-3.1.0.aar")) {
            dir.resolve(name).copyTo(libs.resolve(name))
        }
        val sample = java.io.File("../../samples/lua-cards/mixed")
        sample.resolve("phone/nelua.json").copyTo(root.resolve("nelua.json"))
        sample.resolve("deck/java/cards/Deck.java").copyTo(root.resolve("java/cards/Deck.java"))
        fun check(body: String, member: String) {
            val labels = query(body)?.rows.orEmpty().map { it.label }
            assertTrue("$body: $labels", labels.any { it.startsWith("$member(") })
        }
        check(sample.resolve("deck/main.lua").readText().substringBefore("Deck.bind(") + "Deck.bi", "bind")
        check("import 'org.apache.commons.csv.CSVFormat'\nreturn CSVFormat.TDF.getDel", "getDelimiterString")
        check("import 'de.hdodenhof.circleimageview.CircleImageView'\nreturn CircleImageView(activity).setBor", "setBorderWidth")
        assertTrue(libs.resolve("commons-csv-1.10.0.jar").delete())
        val missing = query("import 'org.apache.commons.csv.CSVFormat'\nreturn CSVFormat.TDF.getDel")
        assertFalse(missing?.rows.orEmpty().any { it.label.startsWith("getDelimiterString(") })
    }

    @Test fun definitionOpensNestedLibrarySignaturesWithoutImportCandidates() {
        libs.resolve("api.jar").writeBytes(jar)
        val text = header + "return Api.lookup(1).update('x', 2)"
        val hit = requireNotNull(engine.api.definition(root, SourceSnapshot(main.path, 1, text),
            text.indexOf("update"), emptyMap()))
        assertNull(hit.source)
        assertEquals("demo.IndexedApi\$User", hit.owner)
        val browser = engine.api.forProject(root, main, emptyMap())
        assertTrue(browser.classes(hit.owner, null).isEmpty())
        val entry = requireNotNull(browser.definitionEntry(hit.owner, null))
        assertTrue(browser.signatures(entry, null, hit.member).any { "update(String, int)" in it })
        assertTrue(hit.validate(emptyMap()))
    }

    @Test fun sameRevisionSharesRealParseAndIsolatesMemberRecovery() {
        libs.resolve("api.jar").writeBytes(jar)
        val body = header + "-- 🐾\r\nlocal t={id=1}\nreturn Api.lookup(t.id)."
        for (text in listOf(body + "sc", body, body.replace("local t", "return function() local t"))) {
            val parses = mutableListOf<Boolean>()
            val doc = SourceSnapshot(main.path, 42, text) { parses.add(it) }
            val result = engine.query(root.path, main.path, text, text.length, snapshot = doc)
            val score = requireNotNull(result?.rows?.singleOrNull { it.label == "score" })
            assertEquals(text.length, score.replacement?.end)
            val highlight = ModernHighlight(doc)
            highlight.scan { false }
            EditorChecks.inspect(text, highlight.analysis, EditorChecks.Project(root, emptyMap()), main.path)
            assertSame(doc.analysis, highlight.analysis)
            assertEquals(text.endsWith('.'), doc.analysis.issues.isNotEmpty())
            assertEquals(1, parses.count { !it })
            assertEquals(if (text.endsWith('.')) 1 else 0, parses.count { it })
        }
    }

    @Test fun revisionSlotRejectsReopenedDocumentsAndUndo() {
        val slot = SourceSnapshot.Slot()
        val owner = Any()
        fun capture(doc: Any, version: Long) = slot.capture(doc, version, main.path, "return 1")
        val first = capture(owner, 1)
        assertSame(first, capture(owner, 1))
        val undo = capture(owner, 3)
        assertNotSame(first, undo)
        assertNotSame(undo, capture(Any(), 3))
    }

    @Test fun lookupUsesTheSameArchiveForCompletionLiveAndProjectAdvice() {
        temp.newFile("nelua.json").writeText("""{"appName":"Test","packageName":"org.example","trustedJava":true}""")
        libs.resolve("api.jar").writeBytes(jar)
        val context = EditorChecks.Project(root, emptyMap())
        val api = engine.api.forProject(root, main, emptyMap())
        val entry = api.classes("IndexedApi", null).single()
        assertEquals(2, api.signatures(entry, null, "lookup").size)
        for ((arg, expected) in listOf("1" to "score", "'name'" to "owner", "t.id" to "score",
                "unknown" to null, "false" to null, "1" to "score")) {
            val body = "return function(unknown) local t={id=1}\nreturn Api.lookup($arg)"
            val rows = members("$body.")
            assertEquals(arg, listOfNotNull(expected), rows.filter { it == "score" || it == "owner" })
            val text = header + body + "\nend"
            val live = EditorChecks.inspect(text, ModernHighlight(text).analysis, context, main.path)
                .filter { "Java 重载" in it.message }
            assertEquals(arg, if (arg == "false") 1 else 0, live.size)
            val snapshot = NeLuaProject.snapshot(root, main, text, includeAdvice = true, direct = true)
            assertTrue(snapshot.report, snapshot.sources.isNotEmpty())
            assertEquals(snapshot.report, live.size, snapshot.report.lines().count { "Java 重载" in it })
            live.forEach { assertTrue(snapshot.report, "main.lua:3：${it.message}" in snapshot.report) }
        }
    }

    @Test fun aarAttributesUseScopedNamespaceAndRejectStaleSelections() {
        val file = temp.newFolder("res", "layout").resolve("main.xml").apply { writeText("<View/>") }
        val aar = libs.resolve("ui.aar")
        val attrs = """
            <resources>
              <attr name="badgeEnabled" format="boolean"/>
              <declare-styleable name="IndexedApi">
                <attr name="badgeEnabled"/>
                <attr name="badgeWidth" format="dimension"/>
              </declare-styleable>
              <declare-styleable name="Other"><attr name="badgeOther" format="color"/></declare-styleable>
            </resources>
        """
        aar.writeBytes(zip(mapOf("AndroidManifest.xml" to "<manifest package='demo'/>".toByteArray(),
            "classes.jar" to jar, "res/values/attrs.xml" to attrs.toByteArray())))
        val open = """<FrameLayout xmlns:x="http://schemas.android.com/apk/res-auto">"""
        fun lookup(text: String, caret: Int = text.length) =
            engine.query(root.path, file.path, text, caret, revision = 7)
        val prefix = "$open<demo.IndexedApi x:badge"
        val text = "$prefix x:badgeEnabled='true'/>"
        val result = requireNotNull(lookup(text, prefix.length))
        val row = result.rows.single()
        assertEquals("x:badgeWidth", row.label)
        assertTrue("dimension" in row.detail)
        assertTrue(result.validate())
        val edit = requireNotNull(result.replacementPlan(row, file.path, text, prefix.length, 7))
        assertEquals("x:badgeWidth=\"\"", edit.text)
        assertEquals(edit.start + edit.text.length - 1, edit.caret)
        val assigned = "$prefix='true'/>"
        val existing = requireNotNull(lookup(assigned, prefix.length))
        val enabled = existing.rows.single { it.label == "x:badgeEnabled" }
        assertTrue("boolean" in enabled.detail)
        assertTrue(existing.validate())
        assertEquals("x:badgeEnabled", existing.replacementPlan(enabled, file.path, assigned, prefix.length, 7)?.text)
        for (bad in listOf("$open<!-- <demo.IndexedApi x:badge", "$open<demo.IndexedApi text='x:badge",
                "$open<demo.IndexedApi xmlns:x='other' x:badge", "$open<other.IndexedApi x:badge",
                "<demo.IndexedApi x:badge", "$open</FrameLayout><demo.IndexedApi x:badge"))
            assertNull(bad, lookup(bad))
        assertTrue(aar.delete())
        assertFalse(result.validate())
        assertNull(lookup(prefix))
    }

    @Test fun membersSignaturesAndChainsUseOnlyIndexedPublicDeclarations() {
        assertTrue(members("return Api.").isEmpty())
        libs.resolve("api.jar").writeBytes(jar)
        val statics = members("return Api.")
        assertTrue("VERSION" in statics && "create(String, int)" in statics && "create(String...)" in statics)
        assertFalse("SECRET" in statics || "owner" in statics)
        for (code in listOf("local a=Api('k',2)\nreturn a.owner.", "return Api.current.",
            "local u=Api.create('x', 2)\nreturn u.self().", "return Api.create('one','two','three').")) {
            val names = members(code)
            assertTrue(code, "score" in names && "inheritedName" in names && "update(String, int)" in names)
            assertFalse("password" in names || "VERSION" in names)
        }
        val constructor = requireNotNull(query(header + "return Api('x', ")).rows.first()
        assertEquals("IndexedApi(String, int)", constructor.label)
        assertEquals("int", constructor.active)
        val method = requireNotNull(query(header + "return Api.current.update('x', ")).rows.first()
        assertEquals(2, method.index)
        assertEquals("int", method.active)
        assertTrue("score" in members("return Api.lookup(1)."))
        assertTrue("owner" in members("return Api.lookup('name')."))
        assertFalse("score" in members("return Api.lookup('name')."))
        assertFalse("score" in members("return Api.lookup(unknown)."))
        assertTrue("score" in members("local t={id=1}\nreturn Api.lookup(t.id)."))
        val variable = requireNotNull(query(header + "local user=Api.lookup(1)\nus"))
        assertEquals("demo.IndexedApi\$User", variable.rows.single { it.label == "user" }.valueType)
        assertTrue(variable.needsValidation)
        assertFalse("VERSION" in members("local Api={}\nreturn Api."))
    }

    @Test fun apiBrowserUsesStaticAarSignaturesAndRechecksTheViewedArchiveBeforeInsertion() {
        temp.newFile("nelua.json").writeText("""{"appName":"Test","packageName":"org.example"}""")
        val file = libs.resolve("api.aar").apply {
            writeBytes(zip(mapOf("AndroidManifest.xml" to "<manifest/>".toByteArray(), "classes.jar" to jar)))
        }
        val api = engine.api.forProject(root, main, emptyMap())
        val entry = api.classes("Indexeda", null).single()
        assertEquals("demo.IndexedApi", entry.name)
        assertTrue("本地依赖" in entry.label(null))
        assertTrue(engine.api.classes("IndexedApi", null).isEmpty())
        assertEquals(listOf("静态  create(String...) : User", "静态  create(String, int) : User"),
            api.signatures(entry, null, "create"))
        assertEquals(listOf("静态  create(String...) : User"), api.signatures(entry, null, "String..."))
        assertTrue(api.validate(entry))
        val config = root.resolve("nelua.json")
        val material = config.readText().dropLast(1) + ""","runtime":"material"}"""
        assertFalse(api.validate(entry, mapOf(config to material)))
        assertTrue(api.signatures(entry, null, "SECRET").isEmpty())
        assertTrue(api.signatures(entry, null, "构造").contains("构造  IndexedApi(String, int)"))
        val plan = JavaImportPlan.find(api, root.path, main.path, "", 0, 0, emptyMap(), entry)
        assertEquals("import \"demo.IndexedApi\"\n", plan.insertion(entry.name, emptyMap()))
        assertTrue(file.delete())
        assertNull(plan.insertion(entry.name, emptyMap()))
    }

    @Test fun aarClassImportsAndMembersRejectStaleArchives() {
        temp.newFile("nelua.json").writeText("""{"appName":"Test","packageName":"org.example"}""")
        val file = libs.resolve("api.aar").apply {
            writeBytes(zip(mapOf("AndroidManifest.xml" to "<manifest/>".toByteArray(), "classes.jar" to jar)))
        }
        val imports = requireNotNull(query("import IndexedA"))
        val row = imports.rows.single { it.label == "demo.IndexedApi" }
        assertTrue("本地依赖" in row.detail)
        assertTrue(imports.validate())
        val code = "return IndexedApi('demo', 1)"
        val plan = JavaImportPlan.find(engine.api, root.path, main.path, code, 9, 9, emptyMap())
        assertEquals("import \"demo.IndexedApi\"\n", plan.insertion("demo.IndexedApi", emptyMap()))
        val member = requireNotNull(query(header + "return Api.VE"))
        assertTrue(member.validate())
        assertTrue(file.delete())
        assertFalse(member.validate())
        assertFalse(imports.validate())
        assertNull(plan.insertion("demo.IndexedApi", emptyMap()))
        assertFalse("VERSION" in members("return Api."))
    }

    @Test fun duplicateProjectClassIsNeverGuessed() {
        libs.resolve("api.jar").writeBytes(jar)
        val before = requireNotNull(query(header + "return Api.VE"))
        temp.newFolder("java", "demo").resolve("IndexedApi.java")
            .writeText("package demo; public class IndexedApi { public static int OTHER; }")
        assertFalse(before.validate())
        assertFalse(members("return Api.").any { it in setOf("VERSION", "OTHER") })
        assertFalse(query("import IndexedA")?.rows.orEmpty().any { it.label == "demo.IndexedApi" })
    }

    @Test fun indexedLayoutFieldsAndCallbacksAreBoundToTheLibraryAndLayoutVersion() {
        val config = temp.newFile("nelua.json")
        val sync = """{"appName":"Demo","packageName":"org.demo","trustedJava":true,"experimentalSyncUi":true}"""
        config.writeText(sync)
        val layout = temp.newFolder("res", "layout").resolve("main.lua").canonicalFile
        val imports = "import 'demo.IndexedMeter' as Meter\n" +
            "import 'demo.IndexedMeter\$NoContext' as NotAWidget\n"
        layout.writeText(imports + "return {Meter, id='gauge', threshold=12}")
        fun complete(body: String): NativeCompletion.Result? {
            val text = imports + "return {$body}"
            return engine.query(root.path, layout.path, text.replace("|", ""), text.indexOf('|'))
        }
        fun has(body: String, key: String) = complete(body)?.rows.orEmpty().any { it.label == key }
        // The import itself remains a valid lexical name even if the class is unavailable.
        fun widget(body: String, alias: String) = complete(body)?.rows.orEmpty().any {
            it.label == alias && it.kind == "class"
        }
        assertFalse(widget("Me|", "Meter"))
        val bytes = zip(listOf("MeterBase", "IndexedMeter", "IndexedMeter\$OnLimitListener",
            "IndexedMeter\$OnPairListener", "IndexedMeter\$NoContext").associate {
            val path = "demo/$it.class"
            path to requireNotNull(javaClass.getResourceAsStream("/$path")).use { stream -> stream.readBytes() }
        })
        val file = libs.resolve("meter.aar").apply {
            writeBytes(zip(mapOf("AndroidManifest.xml" to "<manifest/>".toByteArray(), "classes.jar" to bytes)))
        }
        assertTrue(widget("Me|", "Meter"))
        assertFalse(widget("Not|", "NotAWidget"))
        assertTrue(has("Meter, thre|", "threshold"))
        assertTrue(has("Meter, al|", "alpha"))
        assertTrue(has("Meter, onCl|", "onClick"))
        assertFalse(has("Meter, onPa|", "onPair"))
        val limit = requireNotNull(complete("Meter, onLi|"))
        assertTrue(limit.rows.single { it.label == "onLimit" }.replacement!!.text.contains("return false"))
        assertTrue(limit.validate())
        val page = "local views=screen.show(require('res.layout.main'))\nviews."
        assertEquals("demo.IndexedMeter", query(page + "ga")!!.rows.single { it.label == "gauge" }.valueType)
        val own = requireNotNull(query(page + "gauge.setRan"))
        assertTrue(own.rows.any { it.label == "setRange(int, int)" })
        assertTrue(query(page + "gauge.setAl")!!.rows.any { it.label == "setAlpha(float)" })
        assertTrue(own.validate())
        assertFalse(own.validate(mapOf(layout to layout.readText().replace("gauge", "other"))))
        assertFalse(limit.validate(mapOf(config to sync.replace("experimentalSyncUi", "off"))))
        assertTrue(file.delete())
        assertFalse(limit.validate())
        assertFalse(own.validate())
        assertFalse(has("Meter, thre|", "threshold"))
    }
}
