package com.nekolaska.ide

import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DocumentContentsTest {
    @get:Rule val temp = TemporaryFolder()
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val docs by lazy { EditorDocuments(temp.newFolder("state").canonicalFile, root) }
    private fun file(name: String) = root.resolve(name).apply { writeText("😀\r\nbase") }

    @Test fun switchingPreservesSeparateUndoAndRedoEvenForEqualOriginals() {
        val a = file("a.lua")
        val b = file("b.lua")
        val deck = DocumentDeck(docs)
        val cache = DocumentContents()
        var first = deck.open(a)
        val left = cache.take(first)
        left.insert(1, 4, "A")
        first = deck.update(first, left.toString(), 9, 9)
        var second = deck.open(b)
        val right = cache.take(second)
        assertThrows(IllegalArgumentException::class.java) { cache.park(first, right) }
        cache.park(first, left)
        assertFalse(right.canUndo())
        right.insert(1, 4, "B")
        right.undo()
        assertTrue(right.canRedo())
        second = deck.update(second, right.toString(), 0, 0)
        first = deck.open(a)
        assertSame(left, cache.take(first))
        cache.park(second, right)
        assertFalse(left.canRedo())
        left.undo()
        assertEquals("😀\r\nbase", left.toString())
        first = deck.update(first, left.toString(), 0, 0)
        second = deck.open(b)
        assertSame(right, cache.take(second))
        cache.park(first, left)
        right.redo()
        assertEquals("😀\r\nbaseB", right.toString())
        cache.close()
        assertEquals(0, left.length)
        assertFalse(left.canRedo())
        assertTrue(right.canUndo())
        right.release()
    }

    @Test fun saveAllRetainsParkedUndoWhenTheDeckPublishedThatExactDraft() {
        val first = file("a.lua")
        val deck = DocumentDeck(docs)
        val cache = DocumentContents()
        val entry = deck.open(first)
        val content = cache.take(entry)
        content.insert(1, 4, "!")
        val dirty = deck.update(entry, content.toString(), 9, 9)
        val other = deck.open(file("b.lua"))
        cache.park(dirty, content)
        deck.saveAll(other)
        val reopened = deck.open(first)
        assertNotEquals(dirty.version, reopened.version)
        assertFalse(reopened.dirty)
        assertSame(content, cache.take(reopened))
        content.undo()
        assertEquals("😀\r\nbase", content.toString())
        assertTrue(deck.update(reopened, content.toString(), 8, 8).dirty)
        assertEquals("😀\r\nbase!", first.readText())
        content.release()
        cache.close()
    }

    @Test fun changedBaselineOrTextNeverInheritsTheOldHistory() {
        val file = file("a.lua")
        val cache = DocumentContents()
        val doc = docs.open(file)
        val entry = DocumentDeck.Entry(doc, doc.text, 0, 0)
        val old = cache.take(entry)
        old.insert(1, 4, "!")
        val edited = DocumentDeck.Entry(doc, old.toString(), 0, 0)
        cache.park(edited, old)
        file.writeText(edited.text)
        val refreshed = DocumentDeck.Entry(docs.open(file), edited.text, 0, 0)
        val fresh = cache.take(refreshed)
        assertNotSame(old, fresh)
        assertEquals(0, old.length)
        assertFalse(fresh.canUndo())
        cache.park(refreshed, fresh)
        val other = cache.take(DocumentDeck.Entry(refreshed.document, "draft", 0, 0))
        assertEquals("draft", other.toString())
        assertEquals(0, fresh.length)
        cache.park(refreshed, other)
        assertEquals(0, other.length)
        cache.close()
        assertThrows(IllegalStateException::class.java) { cache.take(entry) }
    }

    @Test fun evictedDetachedAndMutatedBuffersAreReleased() {
        val cache = DocumentContents(capacity = 1)
        val deck = DocumentDeck(docs)
        val a = deck.open(file("a.lua"))
        val first = cache.take(a)
        cache.park(a, first)
        first.insert(1, 4, "x")
        first.undo()
        val next = cache.take(a)
        assertNotSame(first, next)
        assertFalse(next.canRedo())
        cache.park(a, next)
        val b = deck.open(file("b.lua"))
        val second = cache.take(b)
        cache.park(b, second)
        assertEquals(0, next.length)
        cache.discard(a.file)
        assertEquals(b.text, second.toString())
        cache.discard(b.file)
        assertEquals(0, second.length)
        cache.close()
        cache.close()
    }

    @Test fun eightTabsKeepOnlyTheMostRecentDetachedBuffersWithinTheTextBudget() {
        val cache = DocumentContents(capacity = 3, units = 16)
        val entries = (1..8).map { index ->
            val doc = docs.open(file("$index.lua"))
            DocumentDeck.Entry(doc, doc.text, 0, 0)
        }
        val buffers = entries.map { entry -> cache.take(entry).also { cache.park(entry, it) } }
        assertTrue(buffers.take(6).all { it.length == 0 })
        assertEquals(8, buffers[6].length)
        cache.retain(setOf(entries.last().file))
        assertEquals(0, buffers[6].length)
        assertSame(buffers.last(), cache.take(entries.last()))
        cache.release(buffers.last())
        assertEquals(0, buffers.last().length)
        cache.close()
    }

    @Test fun anInterruptedInputBatchCannotBeRestoredLater() {
        val entry = DocumentDeck(docs).open(file("a.lua"))
        val cache = DocumentContents()
        val pending = cache.take(entry)
        pending.beginBatchEdit()
        cache.park(entry, pending)
        assertEquals(0, pending.length)
        val fresh = cache.take(entry)
        assertNotSame(pending, fresh)
        assertFalse(fresh.isInBatchEdit)
        cache.release(fresh)
        cache.close()
    }
}
