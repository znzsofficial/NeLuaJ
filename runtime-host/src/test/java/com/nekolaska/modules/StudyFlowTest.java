package com.nekolaska.modules;

import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.LuaTaskHost;
import org.junit.Test;

import java.io.FileNotFoundException;
import java.util.concurrent.*;

import static org.junit.Assert.*;

/** Real compiled screens. Replace Android rendering, storage and the Activity result boundary only. */
public class StudyFlowTest {
    private static final String WIDGETS = """
        local clicks, labels = {}, {}
        ui = {}
        local function noop() end
        ui.root=noop ui.group=noop ui.label=noop ui.button=noop ui.meter=noop
        ui.font=noop ui.padding=noop ui.background=noop ui.layout=noop ui.announce=noop
        ui.enabled=noop ui.mount=noop ui.mountFixed=noop ui.row=noop ui.showRows=noop ui.pages=noop ui.commitRows=noop ui.progress=noop
        function ui.text(id, text) labels[id] = text end
        function ui.click(id, fn) clicks[id] = fn end
        function ui.list(parent, id, title, detail, fn) clicks[id] = fn end
        function tap(id, arg) clicks[id](arg) end
        function label(id) return labels[id] end
        """;

    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final BlockingQueue<LuaTaskHost.Reply> navigation = new LinkedBlockingQueue<>();

    private final class Screen implements AutoCloseable {
        final LuaPage page;
        Screen(LuaRuntime runtime, String entry, LuaTaskHost.Operations requests) throws Exception {
            page = runtime.newPage(3, 8, errors::add, g -> g.execute(WIDGETS), requests);
            try {
                var ready = new CompletableFuture<TaskScope.Result<Object[]>>();
                page.startModule(entry, 4000, ready::complete);
                waitFor(ready);
            }
            catch (Exception | AssertionError failure) { page.close(); throw failure; }
        }
        CompletableFuture<TaskScope.Result<Object[]>> tap(String id, int position) {
            var result = new CompletableFuture<TaskScope.Result<Object[]>>();
            page.call("tap", new Object[]{id, position}, 4000, result::complete);
            return result;
        }
        String label(String id) throws Exception {
            var result = new CompletableFuture<TaskScope.Result<Object[]>>();
            page.call("label", new Object[]{id}, 4000, result::complete);
            return (String) waitFor(result)[0];
        }
        @Override public void close() throws Exception {
            CountDownLatch closed = new CountDownLatch(1);
            page.close(closed::countDown);
            assertTrue(closed.await(5, TimeUnit.SECONDS));
        }
    }

    private static Object[] waitFor(CompletableFuture<TaskScope.Result<Object[]>> task) throws Exception {
        var result = task.get(5, TimeUnit.SECONDS);
        assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
        return result.value;
    }

    @Test public void catalogReturnsOnlySelectionAndFailedSaveKeepsOldCard() throws Exception {
        var bundle = ModuleBundle.packaged(path -> {
            var stream = getClass().getResourceAsStream("/cards/" + path);
            if (stream == null) throw new FileNotFoundException(path);
            return stream;
        });
        var runtime = new LuaRuntime(bundle, getClass().getClassLoader());
        try (Screen study = new Screen(runtime, "main", (key, args, reply) -> {
            switch (key) {
                case "page.restored", "store.get" -> reply.success((Object)null);
                case "page.open" -> navigation.add(reply);
                case "deck.card" -> {
                    if (args[0].equals(1L)) reply.success(1, 2, "A", "q1", "a1", false);
                    else reply.success(2, 2, "B", "q2", "a2", false);
                }
                case "store.put" -> {
                    if ("card".equals(args[0]) && args[1].equals(1L)) reply.success(null, "storage");
                    else reply.success(true);
                }
                default -> throw new IllegalArgumentException(key);
            }
            return null;
        })) {
            waitFor(study.tap("master", 0));
            var pending = study.tap("catalog", 0);
            var ticket = navigation.poll(3, TimeUnit.SECONDS);
            assertNotNull(ticket);
            try (Screen catalog = new Screen(runtime, "catalog", (key, args, reply) -> {
                switch (key) {
                    case "summary" -> reply.success(2, 1, 1);
                    case "page.input" -> reply.success(1);
                    case "deck.page" -> reply.success(new com.nekolaska.host.PageRows(
                            2, (Long)args[0], (Long)args[1], new String[]{"title", "question", "learned"},
                            i -> new Object[]{"Card", "Question", i == 0}));
                    case "page.finish" -> { ticket.success(args[0]); reply.success(true); }
                    default -> throw new IllegalArgumentException(key);
                }
                return null;
            })) {
                assertTrue(catalog.label("catalogProgress").contains("1 / 2"));
                waitFor(catalog.tap("catalogList", 2));
            }
            waitFor(pending);
            ticket.success(1);
            assertEquals("q2", study.label("face"));
            waitFor(study.tap("prev", 0));
            assertEquals("q2", study.label("face"));
            waitFor(study.tap("flip", 0));
            assertEquals("a2", study.label("face"));
        }
        assertTrue(errors.toString(), errors.isEmpty());
    }
}
