package com.nekolaska.ui;

import com.nekolaska.layout.ResourceCatalog;
import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import java.util.Map;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class LuaResourcesTest {
    @Test public void drawableFollowsLiveThemeAndResolvesAgainstAssetRootExactlyOnce() throws Exception {
        var catalog = ResourceCatalog.parse(Map.of(
                "res/values/images.json", "{\"logo\":\"assets/images/day.png\"}".getBytes(UTF_8),
                "res/values-night/images.json", "{\"logo\":\"assets/images/night.png\"}".getBytes(UTF_8)));
        var state = new LayoutState(new com.nekolaska.layout.LayoutSpec.Resources(catalog, "en", false));
        var project = new ProjectText(path -> new java.io.ByteArrayInputStream(path.getBytes(UTF_8)));
        var globals = LuaPlatform.bareGlobals();
        try {
            globals.runGuarded(() -> LuaResources.install(globals, catalog, "en", () -> state.resources().night));
            globals.execute("images = res.drawable");
            for (String mode : new String[]{"dark", "system"}) {
                state.theme(mode);
                String path = globals.execute("return images.logo").arg1().toJavaString();
                assertEquals(mode.equals("dark") ? "images/night.png" : "images/day.png",
                        new String(project.image(path), UTF_8));
            }
        } finally {
            globals.close();
        }
    }

    @Test public void sharedCatalogKeepsEachPagesConfiguration() {
        var catalog = ResourceCatalog.parse(Map.of(
                "res/values/strings.json", "{\"title\":\"Hello\"}".getBytes(UTF_8),
                "res/values-zh/strings.json", "{\"title\":\"你好\"}".getBytes(UTF_8),
                "res/values/colors.json", "{\"ink\":\"#000000\"}".getBytes(UTF_8),
                "res/values-night/colors.json", "{\"ink\":\"#FFFFFF\"}".getBytes(UTF_8),
                "res/values/dimens.json", "{\"gap\":\"16dp\"}".getBytes(UTF_8),
                "res/values/images.json", "{\"logo\":\"assets/logo.png\"}".getBytes(UTF_8)));
        var first = LuaPlatform.bareGlobals();
        var second = LuaPlatform.bareGlobals();
        try {
            first.runGuarded(() -> LuaResources.install(first, catalog, "zh-CN", true));
            second.runGuarded(() -> LuaResources.install(second, catalog, "en", false));
            var result = first.execute("""
                    local key = "logo"
                    return res.string.title, res.color.ink, res.dimen.gap + 1, res.drawable[key]
                    """);
            assertEquals("你好", result.arg1().toJavaString());
            assertEquals("#FFFFFF", result.arg(2).toJavaString());
            assertEquals(17, result.arg(3).tolong());
            assertEquals("assets/logo.png", result.arg(4).toJavaString());
            assertThrows(LuaError.class, () -> first.execute("res.string.title = 'override'"));
            assertThrows(LuaError.class, () -> first.execute("return res.string.unknown"));
            assertThrows(LuaError.class, () -> first.execute("return res.string[1]"));
            assertEquals("Hello#000000", second.execute("return res.string.title .. res.color.ink")
                    .arg1().toJavaString());
        } finally {
            first.close();
            second.close();
        }
    }
}
