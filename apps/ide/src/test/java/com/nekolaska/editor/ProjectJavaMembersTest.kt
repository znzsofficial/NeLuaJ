package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectJavaMembersTest {
    @get:Rule val temp = TemporaryFolder()
    private val main by lazy { temp.newFile("main.lua").canonicalFile }
    private val api by lazy {
        temp.newFolder("java", "demo").canonicalFile.resolve("Greeting.java").apply {
            writeText("""
                package demo;
                public class Greeting {
                    public static int CODE;
                    private static int HIDDEN;
                    public static String hello(String name, int count) { return name; }
                    public Greeting(int code) {}
                    public String message;
                    public void setTitle(String name) {}
                    public static Greeting create() { return new Greeting(0); }
                }
            """.trimIndent())
        }
    }
    private val engine = NativeCompletion()
    private val header = "import \"demo.Greeting\" as G\n"

    @Test fun flipCandidateAndSnapshotFollowListenerDrafts() {
        val sample = File("../../samples/lua-cards/mixed").canonicalFile
        val root = sample.resolve("phone")
        val entry = root.resolve("main.lua")
        val source = entry.readText()
        val prefix = source.substringBefore("Flip.bind(") + "Flip.bi"
        val file = root.resolve("java/cards/Flip.java")
        val variants = listOf("lambda", "reference", "default").map { sample.resolve("variants/$it/Flip.java") }
        for (variant in listOf(file) + variants) {
            val draft = variant.readText()
            val overlays = mapOf(file to draft)
            val rows = engine.query(root.path, entry.path, prefix, prefix.length, overlays = overlays)?.rows.orEmpty()
            assertTrue("$variant: $rows", rows.any { it.label.startsWith("bind(") })
            val snapshot = NeLuaProject.snapshot(root, entry, source, direct = true, overlays = overlays)
            assertEquals(snapshot.report, draft, snapshot.sources["java/cards/Flip.java"])
            assertEquals(root.resolve("java/cards/Card.java").readText(), snapshot.sources["java/cards/Card.java"])
        }
    }

    @Test fun explicitContainerResultsFollowJavaDrafts() {
        val source = "package demo; public class Greeting { public static java.util.List<java.io.File> files() {return null;} public static java.util.Map<java.lang.String,java.io.File> byName; }"
        api.writeText(source)
        fun has(body: String, draft: String = source): Boolean {
            val text = header + body
            return engine.query(temp.root.canonicalPath, main.path, text, text.length, overlays = mapOf(api to draft))
                ?.rows.orEmpty().any { it.label == "getParentFile()" }
        }
        val body = "local files=G.files()\nreturn files.get(0).getPa"
        assertTrue(has(body))
        assertTrue(has("return G.byName.get('key').getPa"))
        assertFalse(has(body, source.replace("java.io.File", "java.lang.String")))
        assertFalse(has(body, source.replace("<java.io.File>", "<?>")))
    }

    @Test fun definitionUsesUniqueOverloadAndDraftOffsets() {
        val draft = api.readText().replace("public String message;", """
            // 🐾 lookup(int id) message
            public String message;
            public static Greeting lookup(int id) { return new Greeting(id); }
            public static java.io.File lookup(java.lang.String name) { return null; }
        """.trimIndent())
        val drafts = mapOf(api to draft)
        fun find(body: String, name: String): JavaDefinition? {
            val text = header + body
            return engine.api.definition(temp.root.canonicalFile, SourceSnapshot(main.path, 1, text),
                text.lastIndexOf(name) + 1, drafts)
        }
        val direct = requireNotNull(find("return G.lookup(1)", "lookup"))
        assertEquals(api.path, direct.source?.path)
        assertEquals(draft.lastIndexOf("lookup(int"), direct.source?.offset)
        assertTrue(direct.validate(drafts))
        assertFalse(direct.validate(mapOf(api to "\n$draft")))
        assertEquals(draft.indexOf("lookup(java"), find("return G.lookup('x')", "lookup")?.source?.offset)
        assertEquals(draft.indexOf("message;"), find("return G.lookup(1).message", "message")?.source?.offset)
        assertEquals(draft.indexOf("Greeting(int"), find("return G(1)", "G")?.source?.offset)
        val ambiguous = requireNotNull(find("return function(x) return G.lookup(x) end", "lookup"))
        assertNull(ambiguous.source)
        assertEquals("demo.Greeting", ambiguous.owner)
        assertNull(find("local G={} return G.lookup(1)", "lookup"))
        assertNull(find("return G.lookup(", "lookup"))
    }

    @Test fun inspectedChainsAndCandidatesFollowTheSameDraft() {
        val draft = api.readText().replace("public String message;", """
            public String message;
            public static Greeting lookup(int id) { return new Greeting(id); }
            public static java.io.File lookup(java.lang.String name) { return null; }
            public Greeting getProfile() { return this; }
        """.trimIndent())
        val changed = draft.replace("Greeting getProfile", "java.io.File getProfile")
        val body = "local user=G.lookup(1)\nlocal profile=user.getProfile()\nreturn "
        val text = header + body + "profile"
        fun inspect(source: String) = requireNotNull(engine.query(temp.root.canonicalPath, main.path, text,
            text.length, inspect = true, overlays = mapOf(api to source)))
        val first = inspect(draft)
        assertEquals("demo.Greeting", first.rows.single().valueType)
        assertTrue(first.needsValidation)
        assertFalse(first.validate(mapOf(api to changed)))
        assertEquals("java.io.File", inspect(changed).rows.single().valueType)
        for ((source, type) in listOf(draft to "demo.Greeting", changed to "java.io.File")) {
            val drafts = mapOf(api to source)
            assertEquals(type, query(body + "pro", drafts)!!.rows.single { it.label == "profile" }.valueType)
            val members = query(body + "profile.", drafts)!!.rows
            assertEquals(source == draft, members.any { it.label == "message" })
            assertEquals(source == changed, members.any { it.label == "getParentFile()" })
        }
    }

    @Test fun diagnosticsRespectUnsavedJavaSignatures() {
        val source = header + "return G.hello('ok', false)"
        val root = temp.root.canonicalFile
        val text = api.readText()
        fun checkCode(draft: String) = EditorChecks.project(root, main, source, mapOf(api to draft, main to source))
        assertEquals("false", checkCode(text).single().text)
        assertTrue(checkCode(text.replace("int count", "boolean count")).isEmpty())
    }

    private fun query(code: String, drafts: Map<File, String> = emptyMap()): NativeCompletion.Result? {
        assertTrue(api.isFile)
        val text = header + code
        return engine.query(temp.root.canonicalPath, main.path, text, text.length, overlays = drafts)
    }

    @Test fun staticInstanceAndFactoryChainsUseOnlyVisibleDeclarations() {
        val rows = requireNotNull(query("return G.")).rows.map { it.label }
        assertTrue("CODE" in rows && "hello(String, int)" in rows)
        assertFalse("message" in rows || "HIDDEN" in rows)
        for (creation in listOf("G(1)", "G.create()")) {
            val members = requireNotNull(query("local g=$creation\nreturn g.")).rows.map { it.label }
            assertTrue(creation, "message" in members && "setTitle(String)" in members)
            assertFalse("CODE" in members)
        }
        assertFalse(query("local G={}\nreturn G.he")?.rows.orEmpty().any { it.label.startsWith("hello(") })
    }

    @Test fun signaturesTrackActiveArguments() {
        val method = requireNotNull(query("return G.hello('x', ")).rows.first()
        assertEquals(2, method.index)
        assertEquals("int", method.active)
        val constructor = requireNotNull(query("return G(")).rows.first()
        assertEquals("Greeting(int)", constructor.label)
        assertEquals("int", constructor.active)
    }

    @Test fun instanceVoidReturnsReceiverAndOverloadsFollowDraft() {
        val draft = api.readText().replace("public String message;", """
            public String message;
            public Greeting lookup(int id) { return this; }
            public java.io.File lookup(java.lang.String name) { return null; }
        """.trimIndent())
        fun message(call: String, text: String = draft) = query("local g=G(1)\nreturn g:$call.me",
            mapOf(api to text))?.rows.orEmpty().any { it.label == "message" }
        assertTrue(message("setTitle('name')"))
        assertTrue(message("lookup(1)"))
        assertFalse(message("lookup(unknown)"))
        assertFalse(message("lookup(nil)"))
        assertFalse(message("lookup(1)", draft.replace("Greeting lookup", "java.io.File lookup")))
    }

    @Test fun varargsCheckIndividualSlotsAndWholeArray() {
        val draft = api.readText().replace("public String message;", """
            public static void ints(int... values) {}
            public static void bytes(byte... values) {}
            public static void boxed(java.lang.Integer value) {}
            public static void flag(boolean value) {}
        """.trimIndent())
        fun findings(call: String): List<String> {
            val code = header + "return G.$call"
            return EditorChecks.project(temp.root.canonicalFile, main, code,
                mapOf(api to draft, main to code)).map { it.text }
        }
        for (call in listOf("ints()", "ints(nil)", "ints({1,2})", "ints(1,get())", "bytes('abc')", "flag(nil)"))
            assertTrue(call, findings(call).isEmpty())
        assertEquals(listOf("false"), findings("ints(1,false)"))
        assertEquals(listOf("nil"), findings("ints(1,nil)"))
        assertEquals(listOf("nil"), findings("boxed(nil)"))
        assertEquals(listOf("256"), findings("bytes(1,256)"))
    }

    @Test fun draftAndDiskSignaturesNeverShareAnUnversionedCache() {
        val disk = requireNotNull(query("return G.he"))
        assertTrue(disk.needsValidation && disk.validate())
        val overlays = mapOf(api to api.readText().replace("hello(", "help("))
        assertFalse(disk.validate(overlays))
        val changed = requireNotNull(query("return G.he", overlays))
        assertEquals("help(String, int)", changed.rows.single().label)
        assertTrue(changed.validate(overlays))
        assertFalse(changed.validate())
        api.writeText("package wrong; public class Greeting {public static int hello;}")
        assertFalse(disk.validate())
        assertFalse(query("return G.he")?.rows.orEmpty().any { it.label.startsWith("hello") })
    }
}
