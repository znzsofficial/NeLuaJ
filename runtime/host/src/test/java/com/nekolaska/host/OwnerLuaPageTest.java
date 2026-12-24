package com.nekolaska.host;

import com.nekolaska.modules.ModuleBundle;
import com.nekolaska.runtime.PageJavaContext;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class OwnerLuaPageTest {
    private static ModuleBundle module(String source) throws IOException {
        return new ModuleBundle(path -> new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
                "main.lua");
    }

    @Test public void backReadsCurrentRawGlobalButOnlyDispatchesWhileResumed() throws Exception {
        var modules = module("""
                local calls = 0
                function onBackPressed(...)
                    assert(select('#', ...) == 0)
                    calls = calls + 1
                    if calls == 1 then return true, false end
                    if calls == 2 then return false, true end
                    if calls == 3 then return nil, true end
                    onBackPressed = nil
                end
                setmetatable(_ENV, {__index = function(_, key)
                    if key == 'onBackPressed' then error('unexpected lookup') end
                end})
                """);
        var page = new OwnerLuaPage(modules::install, () -> {});
        try (page) {
            assertFalse(page.hasBackHandler());
            assertFalse(page.backPressed());
            page.startModule("main");
            assertTrue(page.hasBackHandler());
            assertFalse(page.backPressed());
            page.resume();
            assertTrue(page.backPressed());
            page.pause();
            assertTrue(page.hasBackHandler());
            assertFalse(page.backPressed());
            page.resume();
            assertFalse(page.backPressed());
            assertFalse(page.backPressed());
            assertTrue(page.hasBackHandler());
            assertFalse(page.backPressed());
            assertFalse(page.hasBackHandler());
            assertFalse(page.backPressed());
        }
        assertFalse(page.hasBackHandler());
        assertFalse(page.backPressed());
    }

    @Test public void backRejectsInvalidHooksAndResultsAndRecoversAfterFailure() throws Exception {
        for (String value : new String[]{"false", "__nl_async(function() end)",
                "function() return 1 end", "function() return 'true' end"}) {
            try (var page = new OwnerLuaPage(module("onBackPressed = " + value)::install, () -> {})) {
                page.startModule("main");
                page.resume();
                assertTrue(page.hasBackHandler());
                var failure = assertThrows(IllegalArgumentException.class, page::backPressed);
                assertTrue(failure.getMessage().contains("onBackPressed"));
            }
        }
        var modules = module("""
                function onBackPressed()
                    onBackPressed = function()
                        onBackPressed = function() return true end
                        await('invalid')
                    end
                    error('back failed')
                end
                """);
        try (var page = new OwnerLuaPage(modules::install, () -> {})) {
            page.startModule("main");
            page.resume();
            assertTrue(assertThrows(LuaError.class, page::backPressed).getMessage().contains("back failed"));
            assertTrue(assertThrows(LuaError.class, page::backPressed).getMessage().contains("yield"));
            assertTrue(page.backPressed());
        }
    }

    @Test public void recursiveBackAndCloseDuringBackAreConsumed() throws Exception {
        var modules = module("""
                function onBackPressed()
                    onBackPressed = nil
                    nestedClose()
                    return false
                end
                """);
        var holder = new AtomicReference<OwnerLuaPage>();
        var released = new AtomicInteger();
        try (var page = new OwnerLuaPage(g -> {
            modules.install(g);
            g.set("nestedClose", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    assertTrue(holder.get().backPressed());
                    holder.get().close();
                    assertEquals(0, released.get());
                    return LuaValue.NONE;
                }
            });
        }, released::incrementAndGet)) {
            holder.set(page);
            page.startModule("main");
            page.resume();
            assertTrue(page.backPressed());
            assertEquals(1, released.get());
            assertFalse(page.backPressed());
        }
    }

    @Test(timeout = 5000) public void backExhaustingBudgetDisposesPage() throws Exception {
        var modules = module("function onBackPressed() while true do end end");
        try (var page = new OwnerLuaPage(modules::install, () -> {})) {
            page.startModule("main");
            page.resume();
            var failure = assertThrows(IllegalStateException.class, page::backPressed);
            assertTrue(failure.getMessage().contains("instruction limit"));
            assertFalse(page.hasBackHandler());
            assertFalse(page.backPressed());
        }
    }

    @Test public void menuUsesCurrentRawHooksAndPassesOriginalObjectsOnlyWhileResumed() throws Exception {
        var modules = module("""
                function onCreateOptionsMenu(...)
                    assert(select('#', ...) == 1)
                    menuSeen = ...
                    onCreateOptionsMenu = nil
                    local calls = 0
                    function onOptionsItemSelected(...)
                        assert(select('#', ...) == 1)
                        itemSeen = ...
                        calls = calls + 1
                        if calls == 1 then return true, false end
                        if calls == 2 then return false, true end
                        onOptionsItemSelected = nil
                        return nil, true
                    end
                    return 'ignored'
                end
                setmetatable(_ENV, {__index = function(_, key)
                    if key == 'onCreateOptionsMenu' or key == 'onOptionsItemSelected' then error(key) end
                end})
                """);
        var menu = new Object();
        var item = new Object();
        var page = new OwnerLuaPage(modules::install, () -> {});
        try (page) {
            assertFalse(page.hasMenuHandler());
            page.createOptionsMenu(menu);
            assertFalse(page.optionsItemSelected(item));
            page.startModule("main");
            assertTrue(page.hasMenuHandler());
            page.createOptionsMenu(new Object());
            page.resume();
            assertFalse(page.optionsItemSelected(item));
            page.createOptionsMenu(menu);
            assertSame(menu, page.enter(() -> Coercion.toJava(Globals.currentExecution().get("menuSeen"), Object.class)));
            page.pause();
            assertTrue(page.hasMenuHandler());
            assertFalse(page.optionsItemSelected(item));
            page.resume();
            assertTrue(page.optionsItemSelected(item));
            assertSame(item, page.enter(() -> Coercion.toJava(Globals.currentExecution().get("itemSeen"), Object.class)));
            assertFalse(page.optionsItemSelected(item));
            assertFalse(page.optionsItemSelected(item));
            assertFalse(page.hasMenuHandler());
            page.createOptionsMenu(menu);
            assertFalse(page.optionsItemSelected(item));
        }
    }

    @Test public void menuPropagatesFailuresAndAllowsSubsequentDispatch() throws Exception {
        var modules = module("""
                onCreateOptionsMenu = false
                function onResume()
                    onCreateOptionsMenu = __nl_async(function() end)
                    function onOptionsItemSelected()
                        onCreateOptionsMenu = function() error('create failed') end
                        onOptionsItemSelected = function()
                            onOptionsItemSelected = function() return true end
                            await('invalid')
                        end
                        return 1
                    end
                end
                """);
        try (var page = new OwnerLuaPage(modules::install, () -> {})) {
            page.startModule("main");
            assertTrue(page.hasMenuHandler());
            page.resume();
            assertTrue(assertThrows(IllegalArgumentException.class, () -> page.createOptionsMenu(new Object()))
                    .getMessage().contains("onCreateOptionsMenu"));
            assertTrue(assertThrows(IllegalArgumentException.class, () -> page.optionsItemSelected(new Object()))
                    .getMessage().contains("onOptionsItemSelected"));
            assertTrue(assertThrows(LuaError.class, () -> page.createOptionsMenu(new Object()))
                    .getMessage().contains("create failed"));
            assertTrue(assertThrows(LuaError.class, () -> page.optionsItemSelected(new Object()))
                    .getMessage().contains("yield"));
            assertTrue(page.optionsItemSelected(new Object()));
        }
    }

    @Test public void menuGuardsReentryConsumesCloseAndIgnoresLateEvents() throws Exception {
        var modules = module("""
                function onCreateOptionsMenu() error('recursive creation') end
                function onOptionsItemSelected()
                    onOptionsItemSelected = function() error('recursive selection') end
                    nestedClose()
                    return false
                end
                """);
        var holder = new AtomicReference<OwnerLuaPage>();
        var released = new AtomicInteger();
        try (var page = new OwnerLuaPage(g -> {
            modules.install(g);
            g.set("nestedClose", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    holder.get().createOptionsMenu(new Object());
                    assertTrue(holder.get().optionsItemSelected(new Object()));
                    holder.get().close();
                    assertEquals(0, released.get());
                    return LuaValue.NONE;
                }
            });
        }, released::incrementAndGet)) {
            holder.set(page);
            page.startModule("main");
            page.resume();
            assertTrue(page.optionsItemSelected(new Object()));
            assertEquals(1, released.get());
            assertFalse(page.hasMenuHandler());
            page.createOptionsMenu(new Object());
            assertFalse(page.optionsItemSelected(new Object()));
        }
    }

    @Test public void lifecycleRunsOncePerTransitionAndRecreationStartsFresh() throws Exception {
        var modules = module("""
                local events = 'init'
                function onResume(...) assert(select('#', ...) == 0) events = events .. 'R' end
                function onPause() events = events .. 'P' end
                function onDestroy() trace = events .. 'D' end
                return function() events = events .. 'E' end
                """);
        var trace = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            var page = new OwnerLuaPage(modules::install,
                    () -> trace.append(Globals.currentExecution().get("trace").toJavaString()));
            try (page) {
                page.startModule("main");
                page.pause();
                page.resume();
                page.resume();
                page.pause();
                page.pause();
                if (i == 0) page.resume();
            }
            page.resume();
            page.pause();
            page.close();
        }
        assertEquals("initERPRDinitERPD", trace.toString());
        assertNull(Globals.currentExecution());
    }

    @Test public void destroyAfterNestedCloseRejectsReentryAndCleansUpEvenOnError() throws Exception {
        var modules = module("""
                function onResume() closePage() returned = true end
                function onDestroy()
                    assert(returned)
                    closePage()
                    error('destroy failed')
                end
                """);
        var holder = new AtomicReference<OwnerLuaPage>();
        var calls = new AtomicInteger();
        var releases = new AtomicInteger();
        var page = new OwnerLuaPage(g -> {
            modules.install(g);
            g.set("closePage", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    calls.incrementAndGet();
                    holder.get().close();
                    assertThrows(IllegalStateException.class, () -> holder.get().enter(() -> null));
                    assertEquals(0, releases.get());
                    return LuaValue.NONE;
                }
            });
        }, releases::incrementAndGet);
        holder.set(page);
        try (page) {
            page.startModule("main");
            var failure = assertThrows(LuaError.class, page::resume);
            assertTrue(failure.getMessage(), failure.getMessage().contains("destroy failed"));
        }
        assertEquals(2, calls.get());
        assertEquals(1, releases.get());
        assertNull(Globals.currentExecution());
    }

    @Test public void invalidOrSuspendingHooksFailOnceWithoutBreakingTheNextTransition() throws Exception {
        var modules = module("""
                onResume = __nl_async(function() end)
                function onPause()
                    onResume = function() recovered = true end
                    await('invalid')
                end
                """);
        try (var page = new OwnerLuaPage(modules::install, () -> {})) {
            page.startModule("main");
            assertThrows(IllegalArgumentException.class, page::resume);
            page.resume();
            assertThrows(LuaError.class, page::pause);
            page.pause();
            page.resume();
            assertSame(LuaValue.TRUE, page.enter(() -> Globals.currentExecution().get("recovered")));
        }
    }

    @Test public void startupErrorSkipsDestroyButReleasesState() throws Exception {
        var modules = module("function onDestroy() error('should not run') end error('startup failed')");
        var cleaned = new AtomicInteger();
        try (var page = new OwnerLuaPage(modules::install, cleaned::incrementAndGet)) {
            var failure = assertThrows(LuaError.class, () -> page.startModule("main"));
            assertTrue(failure.getMessage(), failure.getMessage().contains("startup failed"));
        }
        assertEquals(1, cleaned.get());
    }

    @Test public void topLevelRunsOnceAndImportedFunctionsStayOrdinaryExports() throws Exception {
        String main = """
                runs = (runs or 0) + 1
                local helper = require('helper')
                assert(type(helper) == 'function' and helper == require('helper'))
                function verify()
                    assert(require('main') == true and runs == 1 and loads == 1)
                end
                """;
        String helper = """
                loads = (loads or 0) + 1
                return function() error('imported function was invoked') end
                """;
        var modules = new ModuleBundle(path -> new ByteArrayInputStream(
                (path.equals("main.lua") ? main : helper).getBytes(StandardCharsets.UTF_8)),
                "main.lua", "helper.lua");
        try (var page = new OwnerLuaPage(modules::install, () -> {})) {
            page.startModule("main");
            assertThrows(IllegalStateException.class, () -> page.startModule("main"));
            page.enter(() -> LuaCall.callLua(Globals.currentExecution().get("verify")));
        }
    }

    @Test public void requireTrueCompletesStartupAndInvalidExportsFailOnce() throws Exception {
        for (String source : new String[]{"return nil", "return true"}) {
            try (var page = new OwnerLuaPage(module(source)::install, () -> {})) {
                page.startModule("main");
            }
        }
        for (String value : new String[]{"false", "{}", "42", "'text'"}) {
            var cleaned = new AtomicInteger();
            try (var page = new OwnerLuaPage(module("return " + value)::install, cleaned::incrementAndGet)) {
                var failure = assertThrows(IllegalArgumentException.class, () -> page.startModule("main"));
                assertTrue(failure.getMessage(), failure.getMessage().contains("'main'"));
                assertTrue(failure.getMessage(), failure.getMessage().contains("must return nothing, true or a function"));
                assertThrows(IllegalStateException.class, () -> page.startModule("main"));
                assertEquals(1, cleaned.get());
            }
        }
    }

    @Test public void setupEntryAndReentrantListenersUseTheOwnerAndOneState() throws Exception {
        Thread owner = Thread.currentThread();
        var modules = module("""
                local n = 0
                function toggle() check() n = n + 1 return n % 2 == 1 end
                function nested() return invoke() end
                function pause() await('pause') end
                return function(...) assert(select('#', ...) == 0) check() end
                """);
        var context = new AtomicReference<PageJavaContext>();
        var toggle = new AtomicReference<BooleanSupplier>();
        var checks = new AtomicInteger();
        try (var page = new OwnerLuaPage(g -> {
            assertSame(owner, Thread.currentThread());
            context.get().install(g);
            modules.install(g);
            g.set("check", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    assertSame(owner, Thread.currentThread());
                    assertSame(g, Globals.currentExecution());
                    checks.incrementAndGet();
                    return LuaValue.NONE;
                }
            });
            g.set("invoke", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    return LuaValue.valueOf(toggle.get().getAsBoolean());
                }
            });
        }, () -> context.get().close())) {
            context.set(PageJavaContext.synchronous(getClass().getClassLoader(), page::enter));
            assertThrows(IllegalStateException.class, () -> page.enter(() -> null));
            page.startModule("main");
            assertThrows(IllegalStateException.class, () -> page.startModule("main"));
            var nested = (BooleanSupplier) page.enter(() -> {
                Globals g = Globals.currentExecution();
                Class<?>[] types = {BooleanSupplier.class};
                toggle.set((BooleanSupplier) context.get().createProxy(types, g.get("toggle")));
                return context.get().createProxy(types, g.get("nested"));
            });
            assertTrue(nested.getAsBoolean());
            var pause = (Runnable) page.enter(() -> context.get().createProxy(
                    new Class<?>[]{Runnable.class}, Globals.currentExecution().get("pause")));
            assertThrows(LuaError.class, pause::run);
            assertFalse(nested.getAsBoolean());
            assertEquals(3, checks.get());
            assertNull(Globals.currentExecution());
        }
        assertThrows(IllegalStateException.class, toggle.get()::getAsBoolean);
    }

    @Test public void foreignThreadCannotEnterOrCloseAndNestedCloseDefersDisposal() throws Exception {
        var modules = module("return function() end");
        var cleaned = new AtomicInteger();
        try (var page = new OwnerLuaPage(modules::install, cleaned::incrementAndGet)) {
            page.startModule("main");
            page.enter(() -> {
                var attempt = new FutureTask<Void>(() -> {
                    assertThrows(IllegalStateException.class, () -> page.enter(() -> null));
                    assertThrows(IllegalStateException.class, page::close);
                    assertThrows(IllegalStateException.class, page::hasBackHandler);
                    assertThrows(IllegalStateException.class, page::backPressed);
                    assertThrows(IllegalStateException.class, page::hasMenuHandler);
                    assertThrows(IllegalStateException.class, () -> page.createOptionsMenu(new Object()));
                    assertThrows(IllegalStateException.class, () -> page.optionsItemSelected(new Object()));
                    return null;
                });
                new Thread(attempt).start();
                try { attempt.get(3, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new AssertionError(failure); }
                page.close();
                assertThrows(IllegalStateException.class, () -> page.enter(() -> null));
                assertEquals(0, cleaned.get());
                return null;
            });
        }
        assertEquals(1, cleaned.get());
    }

    @Test public void awaitAndAsyncEntriesFailAndAreNeverRetried() throws Exception {
        for (String source : new String[]{"await('pause')", "return function() await('pause') end",
                "return __nl_async(function() end)"}) {
            var cleaned = new AtomicInteger();
            try (var page = new OwnerLuaPage(module(source)::install, cleaned::incrementAndGet)) {
                var failure = assertThrows(RuntimeException.class, () -> page.startModule("main"));
                if (source.contains("await")) {
                    assertTrue(failure instanceof LuaError);
                    assertTrue(failure.getMessage(), failure.getMessage().contains("yield"));
                } else assertTrue(failure.getMessage().contains("async entry"));
                assertEquals(1, cleaned.get());
                assertThrows(IllegalStateException.class, () -> page.startModule("main"));
                assertNull(Globals.currentExecution());
            }
            assertEquals(1, cleaned.get());
        }
    }

    @Test(timeout = 5000) public void protectedLoopCannotSurviveAnInterceptedLimit() throws Exception {
        var modules = module("""
                function onDestroy() damagedStateReentered = true end
                function spin()
                    __nl_try(function()
                        local i = 0
                        while i < 2000000 do i = i + 1 end
                    end, function() end)
                end
                return function() end
                """);
        var cleaned = new AtomicInteger();
        try (var page = new OwnerLuaPage(modules::install, () -> {
            assertTrue(Globals.currentExecution().get("damagedStateReentered").isnil());
            cleaned.incrementAndGet();
        })) {
            page.startModule("main");
            var failure = assertThrows(IllegalStateException.class, () -> page.enter(() -> {
                try {
                    page.enter(() -> LuaCall.callLua(Globals.currentExecution().get("spin")));
                } catch (Error intercepted) {
                    // Simulate Java code intercepting a nested listener failure.
                }
                return null;
            }));
            assertTrue(failure.getMessage().contains("instruction limit"));
            assertEquals(1, cleaned.get());
            assertThrows(IllegalStateException.class, () -> page.enter(() -> null));
            assertNull(Globals.currentExecution());
        }
    }
}
