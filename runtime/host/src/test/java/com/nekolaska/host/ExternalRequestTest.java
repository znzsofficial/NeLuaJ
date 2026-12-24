package com.nekolaska.host;

import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class ExternalRequestTest {
    public static final class Intent {
        public int code;
        Intent(int code) { this.code = code; }
        Intent(Intent source) { this(source.code); }
    }

    private final ExternalRequest<Intent> external = new ExternalRequest<>(Intent.class, Intent::new);

    @Test public void onlyExplicitInstallAcceptsOneRealInstanceAndSnapshotsBeforeSubmission() {
        var g = LuaTaskHost.newState();
        try {
            g.runGuarded(() -> {
                var page = g.get("page");
                assertTrue(page.get("external").isnil());
                external.install(g);
                assertSame(page, g.get("page"));
                var call = page.get("external").checkfunction();
                var intent = new Intent(1);
                var value = Coercion.toLua(g, intent);
                for (Varargs bad : new Varargs[]{LuaValue.NONE, LuaValue.NIL, new LuaTable(g),
                        new LuaUserdata(intent), Coercion.toLua(g, Intent.class), Coercion.toLua(g, new Object()),
                        Varargs.of(value, LuaValue.NIL)}) {
                    var error = assertThrows(LuaError.class, () -> call.call(bad));
                    assertTrue(error.getMessage().contains("page.external"));
                    assertTrue(error.getMessage().contains("Intent"));
                }
                assertThrows(IllegalArgumentException.class, () -> LuaTaskHost.toHost(value));
                var task = call.call(value).arg1();
                intent.code = 2;
                LuaAsync.submitRequest(task, batch -> {
                    assertEquals("page.external", batch.single().key());
                    var args = batch.single().args();
                    assertNotSame(intent, external.payload(args));
                    assertEquals(1, external.payload(args).code);
                    assertNull(new ExternalRequest<>(Intent.class, Intent::new).payload(args));
                    assertNull(external.payload(null));
                    assertNull(external.payload(new Object[]{intent}));
                    assertNull(external.payload(new Object[]{args[0], null}));
                });
                assertThrows(LuaError.class, () -> LuaAsync.validateRequest(task));
            });
        } finally { g.close(); }
    }

    @Test public void onlyOriginalGlobalsCanDecodeWrappedResult() {
        var g = LuaTaskHost.newState();
        var other = LuaTaskHost.newState();
        try {
            g.runGuarded(() -> external.install(g));
            var data = new Intent(7);
            var wrapped = external.result(data);
            other.runGuarded(() -> {
                new ExternalRequest<>(Intent.class, Intent::new).install(other);
                assertThrows(IllegalArgumentException.class, () -> PageArguments.reply(other, wrapped));
            });
            g.runGuarded(() -> {
                assertThrows(IllegalArgumentException.class, () -> PageArguments.reply(g, data));
                assertThrows(IllegalArgumentException.class, () -> LuaTaskHost.toLua(wrapped));
                assertSame(data, PageArguments.reply(g, wrapped).touserdata());
                assertTrue(PageArguments.reply(g, external.result(null)).isnil());
            });
        } finally { other.close(); g.close(); }
    }

    @Test public void launchDeliversOnOwnerAndCancellationSuppressesLateReply() throws Exception {
        var source = """
                local function receive(code, reason, data)
                    assert(reason == nil and code == 3)
                    data.code = data.code + code
                end
                Task.launch(page.external(input), receive)
                local h = Task.launch(page.external(input), function() error('late') end)
                function onPause() assert(Task.cancel(h)) end
                """;
        var modules = new ModuleBundle(path -> new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)), "main.lua");
        var replies = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        var posted = new LinkedBlockingQueue<Runnable>();
        var errors = new LinkedBlockingQueue<Throwable>();
        try (var page = new OwnerLuaPage(g -> {
            modules.install(g);
            external.install(g);
            g.set("input", Coercion.toLua(g, new Intent(1)));
        }, () -> {})) {
            LuaTaskHost.Operations service = (key, args, reply) -> {
                assertEquals("page.external", key);
                assertEquals(1, external.payload(args).code);
                replies.add(reply);
                return null;
            };
            page.enableRequests(service, posted::add, errors::add);
            page.startModule("main");
            page.resume();
            var first = replies.poll(5, TimeUnit.SECONDS);
            var cancelled = replies.poll(5, TimeUnit.SECONDS);
            assertNotNull(first);
            assertNotNull(cancelled);
            var data = new Intent(7);
            first.success(3, null, external.result(data));
            var delivery = posted.poll(5, TimeUnit.SECONDS);
            assertNotNull(delivery);
            assertEquals(7, data.code);
            delivery.run();
            assertEquals(10, data.code);
            page.pause();
            assertFalse(cancelled.isActive());
            cancelled.success(4, null, external.result(null));
            assertTrue(posted.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }
}
