package com.nekolaska.compiler;

import com.nekolaska.async.TaskScope;
import com.nekolaska.language.PhoneBundle;
import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.layout.ResourceArchive;
import com.nekolaska.ui.LuaResources;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import com.nekolaska.ui.LayoutTable;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.Varargs;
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
        LayoutSpec.Resources values;
        public void render(LuaTable table) { root = LayoutTable.parse(table, values); }
        public void setContentView(Screen view) { assertSame(this, view); }
        public interface Click { void onClick(Screen view); }
        private Click click;
        private String text;
        public void setOnClickListener(Click listener) { click = listener; }
        public void setText(String value) { text = value; }
    }

    @Test public void phoneBundleSharesResourcesWithLuaAndLayout() throws Exception {
        String source = "--!nelua\nreturn function() ui.render({'Text',text=res.string.title,textColor='@color/ink'}) end";
        var project = ApplicationCompiler.compile(Map.of("main.lua", source));
        assertTrue(project.diagnostics().toString(), project.ok());
        var packed = ResourceArchive.pack(Map.of(
                "res/values/strings.json", "{\"title\":\"Hello\"}".getBytes(UTF_8),
                "res/values/colors.json", "{\"ink\":\"#112233\"}".getBytes(UTF_8)), java.util.Set.of());
        var assets = PhoneBundle.compile(Map.of("main.lua", source.getBytes(UTF_8),
                "assets/" + ResourceArchive.NAME, packed.bytes));
        var catalog = ResourceArchive.read(new ByteArrayInputStream(assets.get("assets/" + ResourceArchive.NAME)));
        var screen = new Screen();
        screen.values = new LayoutSpec.Resources(catalog, "en", false);
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)));
        var runtime = new LuaRuntime(bundle, getClass().getClassLoader());
        var errors = new LinkedBlockingQueue<Throwable>();
        var page = runtime.newPage(2, 4, errors::add, g -> {
            g.set("ui", Coercion.toLua(g, screen));
            LuaResources.install(g, catalog, "en", false);
        }, (key, reply) -> { throw new AssertionError(key); });
        var closed = new CountDownLatch(1);
        try {
            var ready = new CompletableFuture<TaskScope.Result<Object[]>>();
            page.startModule("main", 3000, ready::complete);
            var result = ready.get(4, TimeUnit.SECONDS);
            assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
            assertEquals("Hello", screen.root.get("text"));
            assertEquals("#112233", screen.root.get("textColor"));
        } finally { page.close(closed::countDown); }
        assertTrue(closed.await(3, TimeUnit.SECONDS));
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void compiledTemplateBindsButtonToPageState() throws Exception {
        Path files = Path.of("../../ide/content/src/main/assets/templates/nelua/files");
        // Use distinct JVM class literals as stand-ins. Android exercises the real widget factories.
        var sources = Map.of("main.lua", Files.readString(files.resolve("main.lua.tpl")),
                "res/layout/main.lua", Files.readString(files.resolve("layout.lua.tpl"))
                        .replace("\"android.widget.LinearLayout\"", "\"java.util.ArrayList\" as LinearLayout")
                        .replace("\"android.widget.TextView\"", "\"java.lang.StringBuilder\" as TextView")
                        .replace("\"android.widget.Button\"", "\"java.lang.Object\" as Button")
                        .replace("{{appNameLua}}", "\"Hello\""));
        var project = ApplicationCompiler.compile(sources);
        assertTrue(project.diagnostics().toString(), project.ok());
        var assets = PhoneBundle.compileDirect(Map.of("main.lua", sources.get("main.lua").getBytes(UTF_8),
                "res/layout/main.lua", sources.get("res/layout/main.lua").getBytes(UTF_8)));
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)));
        var runtime = new LuaRuntime(bundle, getClass().getClassLoader());
        var errors = new LinkedBlockingQueue<Throwable>();
        var screen = new Screen();
        try (var page = runtime.newSynchronousPage(errors::add, g -> {
            TrustedJava.install(g);
            var view = Coercion.toLua(g, screen);
            g.set("activity", view);
            g.set("loadlayout", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    var tree = args.checktable(1);
                    var ids = args.checktable(2);
                    assertSame(java.util.ArrayList.class, tree.get(1).checkuserdata());
                    assertEquals("Hello", tree.get(2).get("text").toJavaString());
                    assertSame(StringBuilder.class, tree.get(3).get(1).checkuserdata());
                    assertSame(Object.class, tree.get(4).get(1).checkuserdata());
                    for (int slot : new int[]{3, 4}) ids.rawset(tree.get(slot).get("id"), view);
                    return view;
                }
            });
        })) {
            page.startModule("main");
            page.resume();
            for (int i = 1; i <= 2; i++) {
                screen.click.onClick(screen);
                assertEquals(errors.toString(), Integer.toString(i), screen.text);
            }
        }
        assertTrue(errors.toString(), errors.isEmpty());
    }
}
