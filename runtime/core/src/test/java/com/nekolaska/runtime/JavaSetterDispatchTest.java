package com.nekolaska.runtime;

import org.junit.Test;
import org.luajvm.LuaStandard;
import org.luajvm.bind.Coercion;
import org.luajvm.core.LuaError;
import static org.junit.Assert.*;

public class JavaSetterDispatchTest {
    public interface Tap { void invoke(); }
    public interface Change { void start(); void stop(); }
    public static final class Widget {
        Tap tap;
        Change change;
        String label;
        public void setOnTapListener(Tap handler) { tap = handler; }
        public void setOnTapListener(String value) { label = value; }
        public void setOnChangeListener(Change handler) { change = handler; }
        public void setOnChangeListener(Object value) { fail("Not a listener"); }
        public void setOnEitherListener(Tap handler) { fail("Ambiguous"); }
        public void setOnEitherListener(Change handler) { fail("Ambiguous"); }
    }

    @Test public void shorthandFiltersNonListenersBeforeScoringAndReleasesOwnedProxies() {
        var g = LuaStandard.standardGlobals();
        var widget = new Widget();
        try (var page = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get))) {
            page.install(g);
            g.set("w", Coercion.toLua(g, widget));
            g.execute("""
                    w[''] = 42
                    assert(w[''] == 42)
                    w.setOnTapListener('explicit')
                    tapped = function() end
                    actions = {start=function() end, stop=function() end}
                    w.onTap = tapped
                    w.onChange = actions
                    """);
            var tap = widget.tap;
            var change = widget.change;
            assertNotNull(tap);
            assertNotNull(change);
            assertTrue(PageJavaContext.owns(g, g.get("actions")));
            assertThrows(LuaError.class, () -> g.execute("w.onEither = nil"));
            assertThrows(LuaError.class, () -> g.execute("w.setOnTapListener(nil)"));
            g.execute("w.onTap = nil; w.onChange = nil");
            assertEquals("explicit", widget.label);
            assertNull(widget.tap);
            assertNull(widget.change);
            assertFalse(PageJavaContext.owns(g, g.get("tapped")));
            assertFalse(PageJavaContext.owns(g, g.get("actions")));
            assertThrows(IllegalStateException.class, tap::invoke);
            assertThrows(IllegalStateException.class, change::stop);
        } finally { g.close(); }
    }
}
