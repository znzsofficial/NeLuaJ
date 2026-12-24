package com.nekolaska.ui;

import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;
import static org.junit.Assert.*;

public class ScreenOptionsTest {
    @Test public void defaultsAndExplicitOptions() {
        var g = LuaPlatform.bareGlobals();
        try {
            var layout = g.execute("return {'Column'}").arg1().checktable();
            var explicit = g.execute("return {layout={}, title='Page', back=false, toolbar=false}");
            g.runGuarded(() -> {
                assertEquals(new ScreenOptions(layout, "App", true, true), ScreenOptions.read(layout, "App", true));
                var options = ScreenOptions.read(explicit, "App", true);
                assertEquals("Page", options.title());
                assertFalse(options.back());
                assertFalse(options.toolbar());
            });
        } finally { g.close(); }
    }

    @Test public void malformedOptionsFailBeforeInstallingContent() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (String source : new String[]{"{layout={}, toobar=true}", "{layout={}, back=1}", "{layout={}}, 'extra'"}) {
                var args = g.execute("return " + source);
                g.runGuarded(() -> assertThrows(LuaError.class, () -> ScreenOptions.read(args, "", false)));
            }
        } finally { g.close(); }
    }
}
