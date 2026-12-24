package com.nekolaska.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class PageResultsTest {
    @Test public void cursorOnlyRestoreRejectsLateResultsAndCannotReviveAnOldOwner() {
        var original = new PageResults<Object>();
        int old = original.begin(new Object());
        var copy = new PageResults<Object>();
        assertTrue(copy.restore(original.next(), -1));
        assertFalse(copy.orphaned());
        assertFalse(copy.matches(old));
        var owner = new Object();
        int current = copy.begin(owner);
        assertEquals(old + 1, current);
        assertFalse(copy.restore(original.next(), old));
        assertThrows(IllegalStateException.class, () -> copy.take(old));
        assertSame(owner, copy.take(current));
        assertFalse(copy.restore(original.next(), old));
        assertFalse(copy.matches(old));
    }

    @Test public void cancelledChildCannotCompleteItsSuccessorOrPolluteRestoredData() {
        var routes = new PageResults<Object>();
        Object a = new Object(), b = new Object();
        int first = routes.begin(a);
        assertTrue(first > 0);
        assertEquals(-1, routes.begin(b));
        routes.cancel(a);
        int second = routes.begin(b);
        assertNotEquals(first, second);
        routes.cancel(a);
        assertFalse(routes.matches(first));
        assertTrue(routes.matches(second));
        assertSame(b, routes.take(second));
        assertFalse(routes.matches(second));
        assertFalse(routes.matches(first));
    }

    @Test public void recreationRestoresIdentityButNeverTheOldReply() {
        var original = new PageResults<Object>();
        int code = original.begin(new Object());
        var copy = new PageResults<Object>();
        copy.restore(original.next(), original.pending());
        assertEquals(-1, copy.begin(new Object()));
        assertTrue(copy.matches(code));
        assertNull(copy.take(code));
        assertFalse(copy.matches(code));
        assertNotEquals(code, copy.begin(new Object()));
    }
}
