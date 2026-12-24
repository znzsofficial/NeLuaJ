package com.nekolaska.ui;

import org.junit.Test;
import java.util.ArrayList;
import static org.junit.Assert.*;

public class PageMenuTest {
    private final ArrayList<String> events = new ArrayList<>();
    private boolean active;
    private final PageMenu<String, Integer> menu = new PageMenu<>(() -> active, events::add,
            item -> { events.add("item " + item); return item == 42; });

    @Test public void toolbarIsCreatedOnceAndNeverAlsoDispatchedThroughActivity() {
        active = true;
        menu.resume(() -> "bar", () -> fail("unexpected Activity menu"));
        assertFalse(menu.createActivityMenu("window"));
        assertFalse(menu.selectActivityItem(42));
        assertTrue(menu.selectToolbarItem(42));
        active = false;
        assertFalse(menu.selectToolbarItem(42));
        active = true;
        menu.resume(() -> "bar", () -> fail("unexpected Activity menu"));
        assertFalse(menu.selectToolbarItem(7));
        assertEquals(java.util.List.of("bar", "item 42", "item 7"), events);
    }

    @Test public void activityMenuRetriesMissedCreationAndAllowsFrameworkRebuilds() {
        assertFalse(menu.createActivityMenu("loading"));
        assertFalse(menu.selectActivityItem(42));
        active = true;
        menu.resume(null, () -> events.add("invalidate"));
        assertTrue(menu.createActivityMenu("first"));
        assertTrue(menu.createActivityMenu("rebuilt"));
        assertFalse(menu.selectToolbarItem(42));
        assertTrue(menu.selectActivityItem(42));
        active = false;
        assertFalse(menu.createActivityMenu("paused"));
        active = true;
        menu.resume(null, () -> events.add("retry"));
        menu.resume(null, () -> fail("unchanged menu"));
        assertEquals(java.util.List.of("invalidate", "first", "rebuilt", "item 42", "retry"), events);
    }

    @Test public void noRegistrationLeavesBothRoutesAlone() {
        active = true;
        assertFalse(menu.createActivityMenu("old app"));
        assertFalse(menu.selectActivityItem(42));
        assertFalse(menu.selectToolbarItem(42));
        assertTrue(events.isEmpty());
    }
}
