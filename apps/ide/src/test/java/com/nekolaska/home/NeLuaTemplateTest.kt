package com.nekolaska.home

import com.nekolaska.config.ProjectConfig
import com.nekolaska.editor.NeLuaLayoutPreview
import com.nekolaska.editor.NeLuaProject
import com.nekolaska.layout.LayoutSpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class NeLuaTemplateTest {
    @get:Rule val temp = TemporaryFolder()
    private val assets = File("../../ide/content/src/main/assets/templates/nelua")
    private fun asset(path: String) = assets.resolve(path).readText()

    @Test fun nativeTemplateHonorsCancellationBeforePublishing() {
        val directory = com.nekolaska.io.AuthorizedProjectDirectory(temp.root.path)
        var cancelled = false
        val failure = runCatching {
            NeLuaTemplate.create(directory, "cancelled", "Counter", "org.demo", { cancelled }) {
                cancelled = true
                asset(it)
            }
        }.exceptionOrNull()
        assertTrue(failure is java.util.concurrent.CancellationException)
        assertTrue(temp.root.list()!!.isEmpty())
    }

    @Test fun sameFilesAsTheBundledTemplateRenderAndPassApplicationSnapshot() {
        val requested = linkedSetOf<String>()
        val label = "计数😀 \"{{appNameLua}}\" & [a_b] #5 $1"
        val folder = NeLuaTemplate.create(temp.root, "示例", label, "org.demo.counter") {
            assertTrue(requested.add(it))
            asset(it)
        }
        // Only read the manifest as data. Its file list is the desktop renderer's contract.
        val pair = Regex("""\{\s*source\s*=\s*"([^"]+)"\s*,\s*path\s*=\s*"([^"]+)"\s*\}""")
        val manifest = File("../../tests/fixtures/legacy-templates/nelua/manifest.lua").readText()
        val expected = pair.findAll(manifest).associate {
            "files/" + it.groupValues[1] to it.groupValues[2]
        }
        assertEquals(expected.keys, requested)
        val actual = folder.walkTopDown().filter { it.isFile }.map { it.relativeTo(folder).invariantSeparatorsPath }
        assertEquals(expected.values.toSet(), actual.toSet())
        assertFalse(folder.resolve("init.lua").exists())
        val config = ProjectConfig.parse(folder.resolve("nelua.json").readBytes())
        assertEquals(label, config.appName)
        assertEquals("org.demo.counter", config.packageName)
        assertEquals(1L, config.versionCode)
        val spec = LayoutSpec.parse(NeLuaLayoutPreview.read(folder.resolve("res/layout/main.lua").readText()))
        assertEquals(label, spec.children.first().get("text"))
        val heading = folder.resolve("README.md").readLines().first()
        assertTrue(heading, heading.contains("""\{\{appNameLua\}\}"""))
        assertTrue(heading, heading.endsWith("""&amp; \[a\_b\] \#5 $1"""))
        val main = folder.resolve("main.lua")
        val snapshot = NeLuaProject.snapshot(folder, main, main.readText(), direct = true)
        assertEquals(snapshot.report, setOf("main.lua", "res/layout/main.lua"), snapshot.sources.keys)
        assertArrayEquals(folder.resolve("nelua.json").readBytes(), snapshot.assets["nelua.json"])
    }

    @Test fun unsafeNamesAndConflictingPackagesCannotCreateFolders() {
        fun reject(folder: String = "demo", label: String = "Counter", id: String = "org.demo") {
            assertThrows(IllegalArgumentException::class.java) {
                NeLuaTemplate.create(temp.root, folder, label, id, ::asset)
            }
        }
        for (name in listOf("..", "a/b", "NUL", "name.", " name", "a\\b", "a\n", "字".repeat(61))) {
            reject(folder = name)
            reject(label = name)
        }
        reject(folder = ".neluaj-stage-demo")
        reject(label = "x".repeat(101))
        for (pkg in listOf("single", "org.public.app", "com.nekolaska.Builder", "com.nekolaska.builder.next",
                "com.nekolaska.nelua.runner",
                "github.znzsofficial.neluaj", "github.znzsofficial.neluaj.next", "org.5bad", "org..test",
                "org." + "t".repeat(123))) reject(id = pkg)
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun missingOrMalformedAssetsFailBeforePublication() {
        for (text in listOf("", "{{missing}}", "unterminated {{", "no required title", "{{appNameLua}}")) {
            assertThrows(IllegalArgumentException::class.java) {
                NeLuaTemplate.create(temp.root, "demo", "Counter", "org.demo") {
                    if (it == "files/README.md.tpl") text else asset(it)
                }
            }
        }
        assertThrows(IOException::class.java) {
            NeLuaTemplate.create(temp.root, "demo", "Counter", "org.demo") {
                if (it == "files/layout.lua.tpl") throw IOException("missing asset")
                asset(it)
            }
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun aDirectoryCreatedDuringRenderingIsNeverReplaced() {
        val folder = temp.root.resolve("demo")
        assertThrows(IllegalArgumentException::class.java) {
            NeLuaTemplate.create(temp.root, folder.name, "Counter", "org.demo") {
                if (it == "files/layout.lua.tpl") {
                    assertTrue(folder.mkdir())
                    folder.resolve("main.lua").writeText("original")
                }
                asset(it)
            }
        }
        assertEquals("original", folder.resolve("main.lua").readText())
        assertEquals(listOf("main.lua"), folder.list()!!.toList())
        assertEquals(listOf("demo"), temp.root.list()!!.toList())
    }
}
