package com.nekolaska.runtime;

import org.junit.Test;
import org.luajvm.LuaStandard;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;

import java.util.ArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class SynchronousProxyTest {
    public interface Tap { void invoke(Button view); }
    public interface Hold { boolean onLongClick(Button view); }

    public static final class Button {
        private CharSequence text;
        private boolean enabled;
        private Tap tap;
        private Hold hold;
        public CharSequence getText() { return text; }
        public void setText(CharSequence value) { text = value; }
        public void setText(int id) { text = "id=" + id; }
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean value) { enabled = value; }
        public void setOnClickListener(Tap value) { tap = value; }
        public void setOnLongClickListener(Hold value) { hold = value; }
    }

    @Test public void beanPropertiesAndEventsShareSetterConversionAndRelease() {
        var g = LuaStandard.standardGlobals();
        var button = new Button();
        try (var context = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get))) {
            context.install(g);
            g.set("view", Coercion.toLua(g, button));
            g.execute("""
                    view.text = 'hello'
                    view.enabled = true
                    assert(view.text == 'hello' and view.enabled)
                    function tapped(v) assert(v == view) v.enabled = false end
                    view.onClick = tapped
                    view.onLongClick = function(v) return v.enabled end
                    """);
            var original = button.tap;
            var hold = button.hold;
            assertTrue(PageJavaContext.owns(g, g.get("tapped")));
            assertTrue(hold.onLongClick(button));
            original.invoke(button);
            assertFalse(hold.onLongClick(button));
            g.execute("view.onClick = function(v) v.text = 42 end");
            assertFalse(PageJavaContext.owns(g, g.get("tapped")));
            assertThrows(IllegalStateException.class, () -> original.invoke(button));
            button.tap.invoke(button);
            assertEquals("id=42", button.text);
            g.execute("view.onClick = nil; view.onLongClick = nil");
            assertNull(button.tap);
            assertNull(button.hold);
            assertThrows(IllegalStateException.class, () -> hold.onLongClick(button));
        } finally { g.close(); }
    }

    public interface Events {
        default boolean feedback(Object view) { return true; }
        void click(Object view);
        boolean hold(Object view);
    }

    public static final class Controls {
        Events current;
        public void setOnChangeListener(Events handler) { current = handler; }
    }

    @Test public void multiMethodPropertySharesReplacementAndUnbindingWithExplicitSetter() {
        var g = LuaStandard.standardGlobals();
        var controls = new Controls();
        try (var page = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get))) {
            page.install(g);
            g.set("bar", Coercion.toLua(g, controls));
            g.execute("""
                    count = 0
                    actions = {click=function(v) count=count+1 end, hold=function(v) return true end}
                    bar.onChange = actions
                    """);
            var first = controls.current;
            assertNotNull(first);
            first.click(controls);
            assertEquals(1, g.get("count").toint());
            assertTrue(first.hold(controls));
            assertThrows(org.luajvm.core.LuaError.class, () -> g.execute("bar.onChange = {click=function() end}"));
            assertSame(first, controls.current);
            g.execute("bar.setOnChangeListener(actions)");
            assertThrows(IllegalStateException.class, () -> first.click(controls));
            var second = controls.current;
            assertTrue(PageJavaContext.owns(g, g.get("actions")));
            g.execute("bar.onChange = nil");
            assertNull(controls.current);
            assertFalse(PageJavaContext.owns(g, g.get("actions")));
            assertThrows(IllegalStateException.class, () -> second.hold(controls));
        } finally { g.close(); }
    }

    public record View(int id) {
        public boolean dispatch(Events events) { return events.hold(this); }
    }

    private static Events bind(PageJavaContext context, LuaValue table) {
        return (Events) context.createProxy(new Class<?>[]{Events.class}, table);
    }

    @Test public void nestedCallbacksKeepReferenceKeysAndReturnExactBooleans() {
        var g = LuaStandard.standardGlobals();
        var view = new View(42);
        var equal = new View(42);
        assertEquals(view, equal);
        try (var context = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get))) {
            context.install(g);
            context.registerDefaults(Events.class, new Events() {
                public void click(Object view) { fail(); }
                public boolean hold(Object view) { throw new AssertionError(); }
            });
            g.set("view", Coercion.toLua(g, view));
            var events = bind(context, g.execute("""
                    local keys = {[view] = true}
                    for i = 1, 32 do keys["key"..i] = i end
                    return {
                        click = function(v) nested = v.dispatch(events) end,
                        hold = function(v)
                            assert((v == view) == rawequal(v, view))
                            assert((v == view) == (keys[v] == true))
                            return v == view
                        end
                    }
                    """).arg1());
            g.set("events", Coercion.toLua(g, events));
            assertTrue(events.hold(view));
            assertFalse(events.hold(equal));
            assertTrue(events.feedback(equal));
            events.click(view);
            assertSame(LuaValue.TRUE, g.get("nested"));
            events.click(equal);
            assertSame(LuaValue.FALSE, g.get("nested"));
            assertNull(Globals.currentExecution());
        } finally { g.close(); }
    }

    @Test public void rejectsForeignThreadPageAndDetachedCallsBeforeEntering() throws Exception {
        var g = LuaStandard.standardGlobals();
        var other = LuaStandard.standardGlobals();
        var entries = new ArrayList<Thread>();
        var context = PageJavaContext.synchronous(getClass().getClassLoader(), callback -> {
            entries.add(Thread.currentThread());
            return g.withExecutionLock(callback::get);
        });
        try (context) {
            context.install(g);
            var table = g.execute("return {click=function() end, hold=function() return true end}").arg1();
            var events = bind(context, table);
            var live = bind(context, table);
            Runnable rejected = () -> {
                assertThrows(IllegalStateException.class, () -> events.click(null));
                assertThrows(IllegalStateException.class, () -> events.hold(null));
            };
            other.runGuarded(rejected);
            var task = new FutureTask<>(rejected, null);
            new Thread(task).start();
            task.get(3, TimeUnit.SECONDS);
            assertTrue(entries.isEmpty());
            assertTrue(context.releaseProxy(events));
            rejected.run();
            assertTrue(live.hold(null));
            context.close();
            assertThrows(IllegalStateException.class, () -> live.click(null));
            assertThrows(IllegalStateException.class, () -> live.hold(null));
            assertEquals(1, entries.size());
        } finally { other.close(); g.close(); }
    }

    private static final class Async extends LuaFunction implements PageJavaContext.AsyncHandler {
        @Override public Varargs call(Varargs args) { throw new AssertionError(); }
    }

    public static final class Canvas {}
    public interface Borrowed extends PageJavaContext.SynchronousCallback { void draw(View view, Canvas canvas); }

    @Test public void eventSupportDoesNotLetBorrowedArgumentsEscapeSynchronousCallbacks() {
        var g = LuaStandard.standardGlobals();
        try (var context = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get), null, event -> fail())) {
            context.install(g);
            assertTrue(context.acceptsFunction(Runnable.class, new Async()));
            assertFalse(context.acceptsFunction(Borrowed.class, new Async()));
            assertThrows(IllegalArgumentException.class, () -> context.createProxy(new Class<?>[]{Borrowed.class}, new Async()));
            var table = g.execute("return {draw=function(v, c) end}").arg1();
            var painter = (Borrowed) context.createProxy(new Class<?>[]{Borrowed.class}, table);
            table.set("draw", new Async());
            assertThrows(IllegalArgumentException.class, () -> painter.draw(new View(1), new Canvas()));
        } finally { g.close(); }
    }

    @Test public void borrowedDrawRunsInlineWithoutYieldAndDetachesOnClose() {
        var g = LuaStandard.standardGlobals();
        var view = new View(42);
        var canvas = new Canvas();
        try (var context = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get), failure -> fail(), event -> fail())) {
            context.install(g);
            g.set("view", Coercion.toLua(g, view));
            g.set("canvas", Coercion.toLua(g, canvas));
            g.set("depth", new LuaFunction() {
                @Override public Varargs call(Varargs args) { return LuaValue.valueOf(g.running.nny); }
            });
            var draw = g.execute("""
                    frames = 0
                    return function(v, c)
                        assert(rawequal(v, view) and rawequal(c, canvas))
                        inside = depth()
                        frames = frames + 1
                    end
                    """).arg1();
            var painter = (Borrowed) context.createProxy(new Class<?>[]{Borrowed.class}, draw);
            int before = g.running.nny;
            painter.draw(view, canvas);
            assertEquals(1, g.get("frames").toint());
            assertTrue(g.get("inside").toint() > before);
            assertEquals(before, g.running.nny);
            assertTrue(PageJavaContext.owns(g, draw));
            context.close();
            assertFalse(PageJavaContext.owns(g, draw));
            painter.draw(view, canvas);
            assertEquals(1, g.get("frames").toint());
        } finally { g.close(); }
    }

    @Test public void queuedPageRequiresInlineDrawButStillPostsOrdinaryVoidEvents() {
        var g = LuaStandard.standardGlobals();
        var events = new ArrayList<PageJavaContext.Event>();
        try (var context = new PageJavaContext(getClass().getClassLoader(), events::add)) {
            context.install(g);
            var draw = g.execute("return function(v, c) drawn = true end").arg1();
            var painter = (Borrowed) context.createProxy(new Class<?>[]{Borrowed.class}, draw);
            var view = new View(42);
            var canvas = new Canvas();
            assertThrows(IllegalStateException.class, () -> painter.draw(view, canvas));
            assertTrue(g.get("drawn").isnil());
            g.runGuarded(() -> painter.draw(view, canvas));
            assertSame(LuaValue.TRUE, g.get("drawn"));
            assertTrue(events.isEmpty());
            var tap = (Tap) context.createProxy(new Class<?>[]{Tap.class}, draw);
            tap.invoke(new Button());
            assertEquals(1, events.size());
            assertEquals("invoke", events.get(0).method());
        } finally { g.close(); }
    }

    @Test public void strictCallbacksRejectAsyncAndInvalidBooleanResults() {
        var g = LuaStandard.standardGlobals();
        try (var context = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get))) {
            context.install(g);
            var table = g.execute("return {click=function() end, hold=function(v) return v end}").arg1();
            var events = bind(context, table);
            assertThrows(IllegalArgumentException.class, () -> events.hold(null));
            assertThrows(IllegalArgumentException.class, () -> events.hold(1));
            assertThrows(IllegalArgumentException.class, () -> events.hold("true"));
            assertFalse(events.hold(false));
            table.set("click", new Async());
            assertFalse(context.acceptsFunction(Runnable.class, new Async()));
            assertThrows(IllegalArgumentException.class, () -> bind(context, table));
            assertThrows(IllegalArgumentException.class, () -> events.click(null));
        } finally { g.close(); }
    }

    @Test public void onlyOuterUiCallbacksReportFailuresAndRecover() {
        var g = LuaStandard.standardGlobals();
        var errors = new ArrayList<Throwable>();
        try (var context = PageJavaContext.synchronous(getClass().getClassLoader(),
                callback -> g.withExecutionLock(callback::get), errors::add)) {
            context.install(g);
            var events = bind(context, g.execute("""
                    return {click=function() error('click failed') end, hold=function(v) return v end}
                    """).arg1());
            g.runGuarded(() -> assertThrows(IllegalArgumentException.class, () -> events.hold(1)));
            assertTrue(errors.isEmpty());
            assertFalse(events.hold(1));
            events.click(null);
            assertEquals(2, errors.size());
            assertTrue(errors.get(0) instanceof IllegalArgumentException);
            assertTrue(errors.get(1).getMessage().contains("click failed"));
            assertTrue(events.hold(true));
            context.close();
            events.click(null);
            assertFalse(events.hold(true));
            assertEquals(2, errors.size());
        } finally { g.close(); }
    }
}
