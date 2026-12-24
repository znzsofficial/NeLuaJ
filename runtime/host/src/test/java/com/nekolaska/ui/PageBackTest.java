package com.nekolaska.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class PageBackTest {
    private int calls, defaults, removals;
    private PageBack current;
    private final Runnable fallback = () -> defaults++;
    private final PageBack.Host host = callback -> {
        current = callback;
        return () -> removals++;
    };

    @Test public void firstBackRestoresListThenDefaultsOnceEvenWithReentry() {
        PageBack back = new PageBack(host, () -> true, () -> {
            current.dispatch(fallback);
            return ++calls == 1;
        });
        back.dispatch(fallback);
        assertEquals(0, defaults);
        back.dispatch(() -> { defaults++; current.dispatch(fallback); });
        assertEquals(2, calls);
        assertEquals(1, defaults);
    }

    @Test public void pausedRegistrationCannotReachReplacementOrDefault() {
        PageBack old = new PageBack(host, () -> true, () -> ++calls > 0);
        old.close();
        old.close();
        new PageBack(host, () -> true, () -> { calls++; return false; });
        old.dispatch(fallback);
        assertEquals(0, calls);
        assertEquals(0, defaults);
        assertEquals(1, removals);
        current.dispatch(fallback);
        assertEquals(1, defaults);
    }

    @Test public void finishingOrDetachingDuringLuaSuppressesDefault() {
        boolean[] alive = {true};
        new PageBack(host, () -> alive[0], () -> { calls++; return alive[0] = false; });
        current.dispatch(fallback);
        current.dispatch(fallback);
        assertEquals(1, calls);
        new PageBack(host, () -> true, () -> { current.close(); return false; });
        current.dispatch(fallback);
        assertEquals(0, defaults);
    }
}
