package com.nekolaska.ui;

import org.junit.Test;

import static org.junit.Assert.*;

public class ListRowsTest {
    private final ListRows rows = new ListRows();

    private void add(String... labels) {
        for (String label : labels) rows.add(new ListRows.Row(null, label, "", "", false));
    }

    private void keyed(String key, String label) {
        rows.add(new ListRows.Row(key, label, null, null, false));
    }

    @Test public void staleClicksAndUnloadedPageSlotsAreNotSelected() {
        keyed("a", "A");
        keyed("b", "B");
        rows.replace(1, null);
        long a = rows.id(0);
        assertTrue(rows.selectable(0, a));
        keyed("b", "B");
        keyed("a", "A");
        rows.replace(0, null);
        assertFalse(rows.selectable(0, a));
        assertFalse(rows.selectable(-1, a));
        assertTrue(rows.selectable(1, a));
        rows.begin(4, 2, 1);
        add("first", "second");
        rows.commit(0, null);
        assertTrue(rows.selectable(0, rows.id(0)));
        assertFalse(rows.selectable(2, rows.id(2)));
    }

    @Test public void uniqueKeysFollowEditsAndReorderingEvenForCollidingHashes() {
        assertEquals("Aa".hashCode(), "BB".hashCode());
        keyed("Aa", "same");
        keyed("BB", "same");
        rows.replace(1, null);
        long a = rows.id(0), b = rows.id(1);
        assertNotEquals(a, b);
        var first = rows.anchor(1, -37);
        keyed("BB", "changed");
        add("Aa");
        keyed("Aa", "changed");
        assertEquals(2, rows.count()); // staging is invisible
        var after = rows.replace(0, first);
        assertEquals(new ListRows.Anchor(b, 0, -37), after);
        assertEquals(a, rows.id(2));
        assertNotEquals(a, rows.id(1));
        assertEquals("", rows.item(0).badge());
        assertEquals("changed", rows.item(2).title());
        keyed("Aa", "new");
        keyed("BB", "new");
        assertEquals(new ListRows.Anchor(b, 1, -37), rows.replace(0, after));
    }

    @Test public void duplicateIdentitiesOnEitherSideNeverStealAStableId() {
        keyed("a", "one");
        keyed("a", "two");
        keyed("b", "three");
        rows.replace(1, null);
        long oldFirst = rows.id(0), oldSecond = rows.id(1), oldThird = rows.id(2);
        var old = rows.anchor(1, -15);
        keyed("b", "three");
        keyed("b", "three");
        keyed("a", "two");
        var next = rows.replace(0, old);
        assertEquals(1, next.position());
        assertEquals(-15, next.top());
        assertNotEquals(rows.id(0), rows.id(1));
        for (int i = 0; i < rows.count(); i++) {
            assertNotEquals(oldFirst, rows.id(i));
            assertNotEquals(oldSecond, rows.id(i));
            assertNotEquals(oldThird, rows.id(i));
        }
    }

    @Test public void legacyRowsMatchByUniqueFullContentAndAnExplicitJumpWins() {
        add("a", "same", "same", "last");
        rows.replace(1, null);
        var last = rows.anchor(3, -8);
        long a = rows.id(0), duplicate = rows.id(1);
        add("last", "a", "same");
        var restored = rows.replace(0, last);
        assertEquals(new ListRows.Anchor(last.id(), 0, -8), restored);
        assertEquals(a, rows.id(1));
        assertNotEquals(duplicate, rows.id(2));
        add("a", "last", "other");
        var explicit = rows.replace(3, restored);
        assertEquals(new ListRows.Anchor(rows.id(2), 2, 0), explicit);
        rows.add(new ListRows.Row(null, "a", "new detail", "", false));
        var clamped = rows.replace(0, explicit);
        assertEquals(new ListRows.Anchor(rows.id(0), 0, 0), clamped);
        assertNotEquals(a, rows.id(0));
    }

    @Test public void emptyThenRepopulatedDoesNotReuseThePreviousAnchor() {
        add("old");
        var previous = rows.replace(1, null);
        assertNull(rows.replace(0, previous));
        assertEquals(0, rows.count());
        assertNull(rows.item(0));
        assertNull(rows.anchor(0, -1));
        add("old");
        var next = rows.replace(0, null);
        assertNotEquals(previous.id(), next.id());
        assertEquals(0, next.position());
    }

    @Test public void pageCommitKeepsPlaceholderIdentityAndRetriesOnlyTheOutstandingOffset() {
        rows.begin(11, 4, 7);
        assertEquals(0, rows.count());
        assertEquals(-1, rows.request(4, 7));
        add("4", "5", "6", "7");
        var initial = rows.commit(4, null);
        assertEquals(6, initial.position());
        assertEquals(11, rows.count());
        var visible = rows.anchor(4, -11);
        var placeholder = rows.anchor(8, -18);
        assertNull(rows.item(8));
        assertEquals(0, rows.request(4, 7));
        assertEquals(-1, rows.request(8, 10));
        add("partial");
        assertThrows(IllegalArgumentException.class, () -> rows.commit(0, visible));
        assertEquals(-1, rows.request(4, 7));
        add("0", "1", "2", "3");
        assertEquals(visible, rows.commit(0, visible));
        assertEquals(8, rows.request(4, 7));
        add("8", "9", "10");
        assertEquals(placeholder, rows.commit(8, placeholder));
        assertEquals("8", rows.item(8).title());
        assertEquals(placeholder.id(), rows.id(8));
        assertEquals(-1, rows.request(4, 7));
    }

    @Test public void evictedPagesKeepIdsWhileNewPageSessionsGetFreshIds() {
        rows.begin(20, 1, 1);
        add("first");
        long original = rows.commit(0, null).id();
        for (int i = 1; i <= 12; i++) {
            assertEquals(i, rows.request(i - 1, i - 1));
            add("next");
            rows.commit(i, null);
        }
        assertNull(rows.item(0));
        assertEquals(original, rows.id(0));
        assertEquals(0, rows.request(0, 0));
        add("reloaded");
        rows.commit(0, null);
        assertEquals(original, rows.id(0));
        rows.begin(20, 1, 1);
        add("reloaded");
        assertNotEquals(original, rows.commit(0, null).id());
        add("small list");
        rows.replace(0, null);
        assertEquals(-1, rows.request(0, 0));
        assertThrows(IllegalArgumentException.class, () -> rows.commit(1, null));
        assertEquals("small list", rows.item(0).title());
    }

    @Test public void maximumTotalUsesConstantSpaceAndSafeLastPageArithmetic() {
        int last = Integer.MAX_VALUE - 1;
        rows.begin(Integer.MAX_VALUE, 2, Integer.MAX_VALUE);
        add("last");
        var anchor = rows.commit(last, null);
        assertEquals(last, anchor.position());
        assertEquals(last - 2, rows.request(last, Integer.MAX_VALUE));
        add("a", "b");
        assertEquals(anchor, rows.commit(last - 2, anchor));
        assertEquals(-1, rows.request(last, Integer.MAX_VALUE));
        assertEquals(-1, rows.request(-1, 0));
        rows.begin(1, 1, 1);
        add("first");
        assertTrue(rows.commit(0, null).id() > anchor.id());
    }
}
