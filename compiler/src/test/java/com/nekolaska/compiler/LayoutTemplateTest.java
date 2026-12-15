package com.nekolaska.compiler;

import com.nekolaska.async.TaskScope;
import com.nekolaska.language.PhoneBundle;
import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import com.nekolaska.ui.LayoutTable;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.LuaTable;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class LayoutTemplateTest {
    public static final class Screen {
        LayoutSpec.Node root;
        Runnable click;
        final BlockingQueue<String> updates = new LinkedBlockingQueue<>();
        public void render(LuaTable table) { root = LayoutTable.parse(table); }
        public void click(String id, Runnable callback) {
            assertTrue(root.children.stream().anyMatch(n -> id.equals(n.id) && n.kind == LayoutSpec.Kind.Button));
            click = callback;
        }
        public void text(String id, String value) { updates.add(id + "=" + value); }
    }

    @Test public void compiledTemplateBindsButtonToPageState() throws Exception {
        Path files = Path.of("../app/src/main/assets/templates/nelua/files");
        var sources = Map.of("main.lua", Files.readString(files.resolve("main.lua.tpl")),
                "res/layout/main.lua", Files.readString(files.resolve("layout.lua.tpl"))
                        .replace("{{appNameLua}}", "\"Hello\""));
        var project = ApplicationCompiler.compile(sources);
        assertTrue(project.diagnostics().toString(), project.ok());
        var assets = PhoneBundle.compile(Map.of("main.lua", sources.get("main.lua").getBytes(UTF_8),
                "res/layout/main.lua", sources.get("res/layout/main.lua").getBytes(UTF_8)));
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)));
        var runtime = new LuaRuntime(bundle, getClass().getClassLoader());
        var errors = new LinkedBlockingQueue<Throwable>();
        var screen = new Screen();
        var page = runtime.newPage(2, 4, errors::add, g -> g.set("ui", Coercion.toLua(g, screen)),
                (key, reply) -> { throw new AssertionError(key); });
        var closed = new CountDownLatch(1);
        try {
            var ready = new CompletableFuture<TaskScope.Result<Object[]>>();
            page.startModule("main", 3000, ready::complete);
            var result = ready.get(4, TimeUnit.SECONDS);
            assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
            assertEquals("Hello", screen.root.children.getFirst().get("text"));
            for (int i = 1; i <= 2; i++) {
                screen.click.run();
                assertEquals(errors.toString(), "value=" + i, screen.updates.poll(3, TimeUnit.SECONDS));
            }
        } finally { page.close(closed::countDown); }
        assertTrue(closed.await(3, TimeUnit.SECONDS));
        assertTrue(errors.toString(), errors.isEmpty());
    }
}
