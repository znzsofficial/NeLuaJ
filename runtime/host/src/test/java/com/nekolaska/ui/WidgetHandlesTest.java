package com.nekolaska.ui;

import com.nekolaska.runtime.PageJavaContext;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaTable;
import org.luajvm.vm.LuaPlatform;
import java.util.ArrayDeque;
import static org.junit.Assert.*;

public class WidgetHandlesTest {
    public static final class Ui implements WidgetHandles.Commands {
        final WidgetHandles handles = new WidgetHandles(this);
        final ArrayDeque<Runnable> writes = new ArrayDeque<>();
        String error, focus;
        boolean enabled = true;
        Runnable click;
        public LuaTable inflate(LuaTable layout) { return handles.create(LayoutTable.parse(layout)); }
        public void text(String id, String value) { writes.add(handles.publish(id, value)); }
        public void error(String id, String value) { error = value; }
        public void focus(String id) { focus = id; }
        public void enabled(String id, boolean value) { enabled = value; }
        public void click(String id, Runnable action) { click = action; }
    }

    @Test public void queuedWritesWinOverOlderInputUntilLatestWriteIsApplied() {
        var g = LuaPlatform.bareGlobals();
        var ui = new Ui();
        try {
            g.runGuarded(() -> g.set("ui", Coercion.toLua(g, ui)));
            assertEquals("初始", g.execute("""
                views = ui.inflate({"Column", id="root", {"Input", id="name", text="初始"},
                        {"Button", id="submit"}, {"List", id="rows", height=200}})
                return views.name.getText()
                """).arg1().toJavaString());
            assertTrue(g.execute("return views.root.setText").arg1().isnil());
            assertTrue(g.execute("return views.rows.setOnClickListener").arg1().isnil());
            assertEquals("新值😀", g.execute("""
                views.name.setText("旧值")
                views.name.setText("新值😀")
                views.name.setError("invalid")
                views.name.requestFocus()
                views.submit.setEnabled(false)
                return views.name.getText()
                """).arg1().toJavaString());
            assertEquals("name", ui.focus);
            assertEquals("invalid", ui.error);
            assertFalse(ui.enabled);
            ui.writes.remove().run();
            ui.handles.input("name", "old IME");
            assertEquals("新值😀", g.execute("return views.name.getText()").arg1().toJavaString());
            ui.writes.remove().run();
            ui.handles.input("name", "typing");
            assertEquals("typing", g.execute("return views.name.getText()").arg1().toJavaString());
            g.execute("views.name.setError('')");
            assertNull(ui.error);
            g.execute("views.name.setError('error') views.name.setError(nil)");
            assertNull(ui.error);
            assertThrows(LuaError.class, () -> g.execute("views.submit.setEnabled(1)"));
            assertThrows(LuaError.class, () -> g.execute("views.name.getText(1)"));
            ui.handles.close();
            assertThrows(LuaError.class, () -> g.execute("views.name.getText()"));
        } finally { g.close(); }
    }

    @Test public void replacingAndRemovingClickListenerDetachQueuedPageEvents() {
        var g = LuaPlatform.bareGlobals();
        var ui = new Ui();
        var events = new ArrayDeque<PageJavaContext.Event>();
        var page = new PageJavaContext(getClass().getClassLoader(), events::add);
        try {
            g.runGuarded(() -> {
                page.install(g);
                g.set("ui", Coercion.toLua(g, ui));
            });
            g.execute("""
                views = ui.inflate({"Button", id="button"})
                views.button.setOnClickListener(function() end)
                """);
            ui.click.run();
            g.execute("views.button.setOnClickListener(function() end)");
            assertTrue(events.remove().detached());
            ui.click.run();
            assertFalse(events.element().detached());
            g.execute("views.button.setOnClickListener(nil)");
            assertNull(ui.click);
            assertTrue(events.remove().detached());
        } finally {
            g.runGuarded(page::close);
            g.close();
        }
    }
}
