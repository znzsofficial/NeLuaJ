package com.nekolaska.editor

import com.nekolaska.io.FileMutationEngine
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class EditorTextToolsTest {
    private val tools = EditorTextTools
    private fun String.apply(edit: EditorTextTools.Edit) = replaceRange(edit.start, edit.end, edit.replacement)

    @Test fun luaChoosesTheFirstSafeDelimiterAndOnlyUnwrapsACompleteSingleBlock() {
        for (sample in listOf("--[[one]] --[[two]]", "x]", "x]=]", "x]]]=]x]==", "--[[a]]x]]", "😀\r\ntext")) {
            val forward = requireNotNull(tools.comment(sample, 0, sample.length, "lua"))
            val wrapped = sample.apply(forward)
            val eq = wrapped.substring(3, wrapped.indexOf('[', 3))
            val closing = "]" + eq + "]"
            assertEquals(wrapped.length - closing.length, wrapped.indexOf(closing, 4 + eq.length))
            val back = requireNotNull(tools.comment(wrapped, forward.active, forward.anchor, "lua"))
            assertEquals(sample, wrapped.apply(back))
            assertEquals(sample.length, back.anchor)
            assertEquals(0, back.active)
        }
        assertEquals("x", tools.comment("--[==[x]==]", 0, 0, "lua")?.replacement)
        assertEquals("", tools.comment("--[[]]", 0, 0, "lua")?.replacement)
    }

    @Test fun currentLinePreservesBomCrLfAndFinalSeparator() {
        val text = "\ufeffone\r\ntwo\r\n\r\n"
        val first = requireNotNull(tools.comment(text, 0, 0, "lua"))
        assertEquals("\ufeff--[[one]]\r\ntwo\r\n\r\n", text.apply(first))
        assertEquals(1, first.anchor)
        val second = requireNotNull(tools.comment(text, 8, 8, "c"))
        assertEquals("\ufeffone\r\n/*two*/\r\n\r\n", text.apply(second))
        assertNull(tools.comment(text, text.length - 2, text.length - 2, "lua"))
        assertNull(tools.comment("", 0, 0, "lua"))
    }

    @Test fun markupAndCRejectNestedOrCrossBoundaryCommentDelimiters() {
        for ((style, wrapper) in listOf("c" to "/*😀*/", "xml" to "<!--😀-->")) {
            val added = requireNotNull(tools.comment("😀", 2, 0, style))
            assertEquals(wrapper, added.replacement)
            assertEquals(wrapper.length, added.anchor)
            assertEquals(0, added.active)
            assertEquals("😀", tools.comment(wrapper, 0, wrapper.length, style)?.replacement)
        }
        for (bad in listOf("/*", "*/", "x/", "/*a*//*b*/", "/*nested /*x*/ */"))
            assertNull(tools.comment(bad, 0, bad.length, "c"))
        for (bad in listOf("a--b", "trailing-", "<!--a--><!--b-->"))
            assertNull(tools.comment(bad, 0, bad.length, "xml"))
        assertNull(tools.comment("a", 0, 0, ""))
    }

    @Test fun literalNavigationWrapsBothWaysAndSkipsTheSelectedHit() {
        val text = "😀 CAFÉ ____ café"
        val first = EditorTextTools.Hit(3, 7, 1, 2)
        val last = EditorTextTools.Hit(13, 17, 2, 2)
        assertEquals(first, tools.find(text, 0, 0, "café"))
        assertEquals(last, tools.find(text, first.end, first.start, "café"))
        assertEquals(first, tools.find(text, last.start, last.end, "café"))
        assertEquals(last, tools.find(text, first.start, first.end, "café", forward = false))
        assertEquals(first, tools.find(text, last.start, last.end, "café", forward = false))
        assertEquals(first, tools.find(text, 5, 5, "café", forward = false))
        assertEquals(last, tools.find(text, 5, 5, "café"))
        assertEquals(last.copy(index = 1, count = 1), tools.find(text, 0, 0, "café", matchCase = true))
        assertNull(tools.find(text, 0, 0, ".+"))
    }

    @Test fun wholeWordRejectsCombiningMarksLettersAndJoinsButKeepsValidOverlaps() {
        val text = "𐐀é 中é é_ é\u0301 é\u200c é\u200d É 😀é"
        val first = requireNotNull(tools.find(text, 0, 0, "é", wholeWord = true))
        assertEquals(text.indexOf('É'), first.start)
        assertEquals(2, first.count)
        val only = tools.find(text, 0, 0, "é", matchCase = true, wholeWord = true)
        assertEquals(EditorTextTools.Hit(text.length - 1, text.length, 1, 1), only)
        val overlap = "ba-a-a"
        val edit = requireNotNull(tools.replace(overlap, 0, 0, "a-a", "", all = true, wholeWord = true))
        assertEquals("ba-", overlap.apply(edit))
        assertEquals(1, edit.count)
    }

    @Test fun logicalNewlinesMapBackToTheExactOriginalUtf16Range() {
        val text = "x\r\n🍊\r\nz\n🍊\n"
        val first = tools.find(text, 0, 0, "\n🍊\n")
        assertEquals(EditorTextTools.Hit(1, 7, 1, 2), first)
        assertEquals(EditorTextTools.Hit(8, 12, 2, 2), tools.find(text, 7, 1, "\r\n🍊\r\n"))
        val edit = requireNotNull(tools.replace(text, 0, text.length, "\n", "", all = true))
        assertEquals("x🍊z🍊", text.apply(edit))
        assertEquals(6, edit.active)
        val joined = requireNotNull(tools.replace("x\rY\nz", 2, 3, "Y", ""))
        assertEquals(3, joined.active)
    }

    @Test fun singleReplaceNeverUsesAnUnselectedOrPartialMatch() {
        val text = "😀 ABC / abc"
        assertNull(tools.replace(text, 0, 0, "abc", "x"))
        assertNull(tools.replace(text, 3, 5, "abc", "x"))
        assertNull(tools.replace(text, 3, 6, "abc", "x", matchCase = true))
        assertNull(tools.replace("aaaa", 1, 3, "aa", "b", wholeWord = true))
        assertEquals("aba", "aaaa".apply(requireNotNull(tools.replace("aaaa", 1, 3, "aa", "b"))))
        val edit = requireNotNull(tools.replace(text, 6, 3, "abc", "🍊"))
        assertEquals("😀 🍊 / abc", text.apply(edit))
        assertEquals(5, edit.anchor)
        assertEquals(5, edit.active)
        assertEquals(1, edit.count)
    }

    @Test fun bulkReplacementIsOneMinimalSpanAndTreatsDollarAndBackslashLiterally() {
        val text = "BEGIN aaaaa END"
        val edit = requireNotNull(tools.replace(text, 0, 5, "aa", "$\\", all = true))
        assertEquals(EditorTextTools.Edit(6, 10, "$\\$\\", 5, 5, 2), edit)
        assertEquals("BEGIN $\\$\\a END", text.apply(edit))
        val emoji = "A🙂A🙂A!"
        val reduced = requireNotNull(tools.replace(emoji, 0, emoji.length, "🙂", "Z", all = true))
        assertEquals("ZAZ", reduced.replacement)
        assertEquals(6, reduced.active)
    }

    @Test fun utf8BudgetUsesRealMatchesAllowsExactBoundaryAndStopsExpansion() {
        val limit = FileMutationEngine.editorSaveLimitBytes()
        val text = "KK" + ".".repeat(limit - 4)
        val edit = requireNotNull(tools.replace(text, 0, 0, "k", "é", all = true))
        assertEquals(limit, text.apply(edit).toByteArray().size)
        assertThrows(IllegalArgumentException::class.java) { tools.replace(text, 0, 0, "k", "猫", all = true) }
        assertThrows(IllegalArgumentException::class.java) { tools.comment(text, 0, 1, "lua") }
        assertThrows(IllegalArgumentException::class.java) {
            tools.replace("a".repeat(50000), 0, 0, "a", "x".repeat(50000), all = true)
        }
    }

    @Test fun badBoundariesUnpairedSurrogatesAndEmptyQueriesAreRejected() {
        for (i in listOf(-1, 1, 3, 5)) {
            assertThrows(IllegalArgumentException::class.java) { tools.find("😀\r\n", i, i, "x") }
            assertThrows(IllegalArgumentException::class.java) { tools.comment("😀\r\n", 0, i, "lua") }
        }
        assertThrows(IllegalArgumentException::class.java) { tools.find("", 0, 0, "") }
        assertThrows(IllegalArgumentException::class.java) { tools.find("x", 0, 0, "\ud800") }
        assertThrows(IllegalArgumentException::class.java) { tools.replace("x", 0, 1, "", "y") }
        for (bad in listOf("\udc00", "\u0000", "\u001bLua", "\ufeff\u001bLua"))
            assertThrows(IllegalArgumentException::class.java) { tools.replace("x", 0, 1, "x", bad) }
    }

    @Test fun repeatedPrefixesAndRandomizedMultilineQueriesAgreeWithSimpleTokenScan() {
        val text = "a".repeat(100000) + "b"
        val query = "a".repeat(4095) + "b"
        assertEquals(text.length - query.length, tools.find(text, 0, 0, query)?.start)
        val random = Random(7)
        val symbols = listOf("a", "A", "b", "🍊", "\r\n", "\n")
        repeat(100) {
            val tokens = List(32) { symbols.random(random) }
            val needle = List(random.nextInt(1, 5)) { symbols.random(random) }
            val source = tokens.joinToString("")
            val term = needle.joinToString("")
            val expected = StringBuilder()
            var i = 0
            var hits = 0
            while (i < tokens.size) {
                if (i + needle.size <= tokens.size && needle.indices.all { j ->
                    needle[j].removePrefix("\r").equals(tokens[i + j].removePrefix("\r"), ignoreCase = true)
                }) {
                    expected.append('!')
                    hits++
                    i += needle.size
                } else expected.append(tokens[i++])
            }
            val edit = tools.replace(source, 0, 0, term, "!", all = true)
            assertEquals(hits, edit?.count ?: 0)
            assertEquals(expected.toString(), if (edit == null) source else source.apply(edit))
        }
    }
}
