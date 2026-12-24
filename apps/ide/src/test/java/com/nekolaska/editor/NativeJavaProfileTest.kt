// The fixture lives under an allowed AndroidX prefix. No Android stubs or
// project class loader are needed to exercise constructor and chain visibility.
package androidx.core.nelua.fixture

import com.nekolaska.editor.AndroidApiIndex
import com.nekolaska.editor.EditorChecks
import com.nekolaska.editor.NativeCompletion
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PairingProbe(@Suppress("UNUSED_PARAMETER") label: String) {
    fun path(): File = error("completion must never invoke Java")
}

class NativeJavaProfileTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val current by lazy { root.resolve("main.lua").apply { writeText("-- saved") } }
    private val config get() = root.resolve("nelua.json")
    private val engine = NativeCompletion(listOf("java.io.File", "androidx.activity.ComponentActivity"))
    private val header = "--!nelua\n"

    @Test fun nativeWidgetArgumentFiltersByProfileAndKind() {
        config.writeText(settings("androidx", true))
        val prefix = "ui.nativeView('page', 'ok', '"
        assertNull(query(prefix + "MaterialBut|')"))
        assertNotNull(query(prefix + "AppCompatBut|')"))
        assertNull(query(prefix + "LinearLayoutMan|')"))
        val draft = mapOf(config to settings("material", true))
        val result = query(prefix + "MaterialBut|')", draft)!!
        assertTrue(result.rows.any { it.label.endsWith(".MaterialButton") })
        assertFalse(result.validate())
        assertNull(query("local ui = {}\n" + prefix + "MaterialBut|')", draft))
    }

    private fun settings(runtime: String, trusted: Boolean = false) =
        """{"appName":"Test","packageName":"org.example.demo","runtime":"$runtime","trustedJava":$trusted}"""

    private fun query(source: String, drafts: Map<File, String> = emptyMap()) =
        engine.query(root.path, current.path, header + source.replace("|", ""), header.length + source.indexOf('|'),
            overlays = drafts)

    @Test fun selectedProfileExtendsThePlatformIndexWithoutLeakingIdeDependencies() {
        val recycler = "import 'RecyclerV|'"
        val material = "java.bind('com.google.android.material.button.MaterialBut|')"
        val platform = query("import 'java.io.F|'")!!
        assertTrue(platform.rows.single().detail.contains("需启用 trustedJava"))
        assertTrue(platform.validate())
        assertNull(query(recycler))
        assertNull(query(material))
        config.writeText(settings("androidx"))
        assertFalse(platform.validate())
        assertEquals("androidx.recyclerview.widget.RecyclerView", query(recycler)!!.rows.single().label)
        assertNull(query(material))
        assertNull(query("import 'ComponentAct|'"))
        val draft = mapOf(config to settings("material", trusted = true))
        val classes = query(material, draft)!!
        assertTrue(classes.rows.any { it.label == "com.google.android.material.button.MaterialButton" })
        assertTrue(classes.rows.all { "material" in it.detail && "需启用" !in it.detail })
        assertNotNull(query(recycler, draft))
        assertTrue(classes.validate(draft))
        assertFalse(classes.validate())
        config.writeText(draft.getValue(config))
        assertFalse(classes.validate()) // an identical disk value is not the same draft
        val saved = query(material)!!
        assertTrue(saved.validate())
        config.writeText(settings("lite"))
        assertFalse(saved.validate())
        assertNull(query(material))
    }

    @Test fun staleOrMalformedDraftCannotBorrowTheDiskProfileOrClaimAuthorization() {
        config.writeText(settings("material", trusted = true))
        val drafts = mapOf(config to "{")
        assertNull(query("import 'MaterialBu|'", drafts))
        for (code in listOf("import 'java.io.F|'", "java.bi|", "java.bind(|)")) {
            val disabled = query(code, drafts)!!
            assertTrue(disabled.rows.all { "需启用 trustedJava" in it.detail })
            assertTrue(disabled.validate(drafts))
            assertFalse(disabled.validate())
            assertTrue(query(code)!!.rows.all { "需启用" !in it.detail })
        }
    }

    @Test fun localTypeAndCallWarningsFollowTheReceiverProfile() {
        config.writeText(settings("lite", true))
        val android = mapOf(config to settings("androidx", true))
        val origin = "local Probe = java.bind('androidx.core.nelua.fixture.PairingProbe')\nlocal obj = Probe('a')\n"
        val code = origin + "local location = obj.path()\nreturn locat|"
        val result = requireNotNull(query(code, android))
        assertEquals("java.io.File", result.rows.single { it.label == "location" }.valueType)
        assertTrue(result.validate(android))
        assertFalse(result.validate())
        assertNull(query(code)?.rows?.singleOrNull { it.label == "location" }?.valueType)

        val bad = header + origin + "return obj.path(false)"
        fun warnings(drafts: Map<File, String>) = EditorChecks.project(root, current, bad, drafts + (current to bad))
        assertTrue(warnings(android).any { "path" in it.message })
        assertTrue(warnings(emptyMap()).isEmpty())
        assertTrue(warnings(android).any { "path" in it.message })
    }

    @Test fun projectBrowserRequiresBothTheSnapshotAndTheRequestedProfile() {
        config.writeText(settings("lite"))
        val entry = AndroidApiIndex.Entry(PairingProbe::class.java.name, RuntimeProfile.ANDROIDX)
        val lite = engine.api.forProject(root, current, emptyMap())
        val drafts = mapOf(config to settings("androidx"))
        val android = engine.api.forProject(root, current, drafts)
        assertTrue(android.signatures(entry, null, "path").isNotEmpty())
        assertTrue(android.signatures(entry, RuntimeProfile.LITE, "path").isEmpty())
        assertTrue(lite.signatures(entry, RuntimeProfile.ANDROIDX, "path").isEmpty())
        assertTrue(lite.signatures(entry, null, "path").isEmpty())
        assertFalse(android.validate(entry, emptyMap()))
    }

    @Test fun cachedConstructorsAndReturnedPlatformClassesStillRequireTheOriginalProfile() {
        config.writeText(settings("lite"))
        val android = mapOf(config to settings("androidx"))
        val origin = "local Probe = java.bind('androidx.core.nelua.fixture.PairingProbe')\n"
        for (tail in listOf("local obj=Probe(|)", "local obj=Probe('a')\nreturn obj.pa|",
            "local obj=Probe('a')\nreturn obj.path().getNa|")) {
            val suggestions = requireNotNull(query(origin + tail, android)) { tail }
            assertTrue(suggestions.needsValidation)
            assertTrue(suggestions.rows.all { "需启用 trustedJava" in it.detail })
            assertTrue(suggestions.validate(android))
            assertFalse(suggestions.validate())
            assertNull(tail, query(origin + tail))
        }
    }
}
