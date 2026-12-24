package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Compile shipped sources in isolation, never load an Android project or call a chunk. */
class LuaAstCorpusTest {
    private val root = File("src/main/assets")

    @Test fun editorModulesAndChecklistTemplate() {
        for (file in listOf("mods/editor/EditorCompletion.lua", "mods/editor/EditorSession.lua",
                "mods/editor/DefinitionNavigation.lua", "activities/main/SymbolBar.lua",
                "templates/list/files/app/tasks.lua.tpl")) {
            val source = root.resolve(file).readText().replace("{{packageNameLua}}", "'demo'")
            assertEquals(file, LuaSyntax.Status.OK, LuaSyntax.check(source).status)
            val tokens = LuaBufferTokens.read(source)
            val snapshot = checkNotNull(LuaAstSnapshot.read(tokens)) { file }
            assertEquals(file, tokens.size, snapshot.tree.stop)
            var count = 0
            assertTrue(file, snapshot.visitNames { i, id, _ ->
                assertTrue(i in tokens.indices)
                assertTrue(id == -1 || id in tokens.indices)
                count++
            })
            assertTrue(file, count > 0)
        }
    }

    @Test fun shippedSourceCoverage() {
        var accepted = 0
        val skipped = mutableListOf<String>()
        val differences = mutableListOf<String>()
        var compared = 0
        val missing = mutableListOf<String>()
        Files.walk(root.toPath()).use { files ->
            files.filter { it.toString().endsWith(".lua") && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                .forEach { path ->
                    val file = root.toPath().relativize(path).toString()
                    if (Files.size(path) > LuaSyntax.MAX_BYTES) {
                        skipped.add("$file:bytes")
                        return@forEach
                    }
                    val source = path.toFile().readText()
                    val status = LuaSyntax.check(source).status
                    if (status != LuaSyntax.Status.OK) {
                        skipped.add("$file:$status")
                        return@forEach
                    }
                    val tokens = runCatching { LayoutSource.sourceTokens(source) }.getOrNull()
                    if (tokens == null) {
                        missing.add("$file:lexer")
                        return@forEach
                    }
                    if (tokens.size > LuaBufferTokens.MAX_TOKENS) {
                        skipped.add("$file:${tokens.size} tokens")
                        return@forEach
                    }
                    val snapshot = LuaAstSnapshot.read(tokens)
                    if (snapshot == null) {
                        val tail = LuaAstParser.recover(tokens)?.statements?.lastOrNull()
                        val line = if (tail != null) tokens[tail.start].line else -1
                        missing.add("$file:$line")
                        return@forEach
                    }
                    accepted++
                    val ast = mutableMapOf<Int, Int>()
                    assertTrue(file, snapshot.visitNames { i, id, _ -> if (id >= 0) ast[i] = id })
                    val lexical = mutableMapOf<Int, Int>()
                    try {
                        LuaScopes(tokens) { i, id, _ -> if (id >= 0) lexical[i] = id }
                    } catch (_: IllegalStateException) {
                        // Some valid inputs exceed the former lexical reader's subset.
                        return@forEach
                    }
                    compared++
                    val conflict = (ast.keys + lexical.keys).firstOrNull { ast[it] != lexical[it] }
                    if (conflict != null) differences.add("$file:${tokens[conflict].line}")
                }
        }
        println("AST corpus accepted=$accepted skipped=$skipped unsupported=$missing")
        println("Local identities compared=$compared differences=$differences")
        assertTrue(accepted > 0)
        assertTrue(missing.toString(), missing.isEmpty())
        assertTrue(differences.toString(), differences.isEmpty())
    }
}
