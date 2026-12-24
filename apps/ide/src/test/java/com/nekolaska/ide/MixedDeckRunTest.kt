package com.nekolaska.ide

import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.language.RunSnapshot
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MixedDeckRunTest {
    @get:Rule val temp = TemporaryFolder()
    private val deck = "java/cards/Deck.java"
    private val csv = "libs/commons-csv-1.10.0.jar"
    private val circle = "libs/circleimageview-3.1.0.aar"
    private val cache by lazy { temp.newFolder("cache") }
    private val root by lazy {
        val location = System.getProperty("neluaDeckLibs")
        assumeNotNull(location)
        val sample = File("../../samples/lua-cards/mixed").canonicalFile
        val project = temp.newFolder("deck").canonicalFile
        // Match prepare-deck.ps1, keeping both the sample and dependency directory read-only.
        for ((source, target) in mapOf(
            "phone/nelua.json" to "nelua.json", "deck/main.lua" to "main.lua",
            "phone/java/cards/Card.java" to "java/cards/Card.java",
            "variants/reference/Flip.java" to "java/cards/Flip.java", "deck/$deck" to deck,
            "../src/main/data/cards.tsv" to "res/raw/cards.txt"
        )) sample.resolve(source).copyTo(project.resolve(target))
        for (path in listOf(csv, circle)) File(location, path.substringAfter('/')).copyTo(project.resolve(path))
        project
    }
    private val javaFile get() = root.resolve(deck)
    private val main get() = root.resolve("main.lua")

    private fun <T> withPlan(draft: String, pack: Boolean = false, block: (NeLuaRun.Plan) -> T): T {
        val plan = NeLuaRun.prepareDirect(cache.path, root.path, main.path, main.readText(), pack,
            mapOf(javaFile to draft))
        try {
            assertNull(plan.error)
            assertTrue(plan.containsJava)
            return block(plan)
        } finally { plan.discard() }
    }

    private fun NeLuaRun.Plan.entries() = requireNotNull(file).inputStream().use(RunSnapshot::read)

    @Test fun consecutiveCallbackErrorsAndFixedRunAndPackUseTheirOwnDrafts() {
        val saved = javaFile.readBytes()
        val fixed = saved.decodeToString().replace("学习中", "复习中")
        assertNotEquals(saved.decodeToString(), fixed)
        val first = fixed.replace("Collections.rotate", "Collections.rotatX")
        val second = fixed.replace("deck.rows.size()", "deck.rows.sizX()")

        // Replay compiler messages against the exact snapshot sent by the editor.
        fun locate(text: String, token: String) = withPlan(text) { plan ->
            assertEquals(text, plan.entries().getValue(deck).decodeToString())
            val offset = text.indexOf(token)
            require(offset >= 0)
            val line = text.take(offset).count { it == '\n' } + 1
            val column = offset - text.lastIndexOf('\n', offset)
            val hit = requireNotNull(plan.locate("$deck:$line:$column: undefined method $token"))
            assertEquals(javaFile.path, hit.path)
            assertEquals(offset, diagnosticOffset(text, hit.line, hit.column))
            assertTrue(locationMatches(hit, text, true, ""))
            assertArrayEquals(saved, javaFile.readBytes())
            hit
        }
        val old = locate(first, "rotatX")
        val current = locate(second, "sizX")
        assertNotEquals(old.line, current.line)
        assertFalse(locationMatches(old, second, true, ""))
        assertFalse(locationMatches(current, fixed, true, ""))
        val run = withPlan(fixed) { it.entries() }
        assertEquals(fixed, run.getValue(deck).decodeToString())
        for (path in listOf(csv, circle, "res/raw/cards.txt", "java/cards/Flip.java", "java/cards/Card.java"))
            assertArrayEquals(path, root.resolve(path).readBytes(), run[path])
        val pack = withPlan(fixed, pack = true) { it.entries() }
        assertEquals(run.keys, pack.keys)
        for ((path, bytes) in run) assertArrayEquals(path, bytes, pack[path])
        assertArrayEquals(saved, javaFile.readBytes())
    }

    @Test fun deletingCsvBetweenRunsDropsItsTypesAndBytesWithoutChangingThePendingRun() {
        val draft = javaFile.readText().replace("学习中", "复习中")
        val jar = root.resolve(csv)
        val bytes = jar.readBytes()
        fun types(): Set<String> {
            val snapshot = NeLuaProject.snapshot(root, main, main.readText(), direct = true, includeAdvice = true,
                overlays = mapOf(javaFile to draft))
            assertEquals(snapshot.report, draft, snapshot.sources[deck])
            return requireNotNull(snapshot.dependencies).libraryNames
        }
        val csvType = "org.apache.commons.csv.CSVFormat"
        assertTrue(csvType in types())
        withPlan(draft) { pending ->
            assertEquals(setOf(csv, circle), pending.libraries.keys)
            assertTrue(jar.delete())
            val remaining = types()
            assertFalse(csvType in remaining)
            assertTrue("de.hdodenhof.circleimageview.CircleImageView" in remaining)
            withPlan(draft) { retry ->
                assertEquals(setOf(circle), retry.libraries.keys)
                val files = retry.entries()
                assertFalse(csv in files)
                assertArrayEquals(root.resolve(circle).readBytes(), files[circle])
                assertEquals(draft, files.getValue(deck).decodeToString())
            }
            assertArrayEquals(bytes, pending.entries()[csv])
        }
        jar.writeBytes(bytes)
        assertTrue(csvType in types())
        withPlan(draft) { assertArrayEquals(bytes, it.entries()[csv]) }
    }
}
