package com.nekolaska.layout;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ResourceCatalogTest {
    private static final String ROOT = "res/values";
    private static byte[] json(String source) { return source.getBytes(StandardCharsets.UTF_8); }

    @Test public void fallbackIsPerKeyAndLocaleBeforeNight() {
        Map<String,byte[]> files = new HashMap<>();
        for (String variant : List.of("", "-night", "-zh", "-zh-night", "-zh-CN", "-zh-CN-night")) {
            files.put(ROOT + variant + "/strings.json", json("{\"x\":\"" + variant + "\"" +
                    (variant.isEmpty() ? ",\"caption\":\"\\ud83d\\ude03\\n你好\"" : "") + "}"));
        }
        ResourceCatalog catalog = ResourceCatalog.parse(files);
        files.clear();
        assertEquals("-zh-CN-night", catalog.resolve("@string/x", "zh-Hans-CN", true));
        assertEquals("-zh-CN", catalog.resolve("@string/x", "zh_CN", false));
        assertEquals("-zh-night", catalog.resolve("@string/x", "zh-TW", true));
        assertEquals("-night", catalog.resolve("@string/x", "en", true));
        assertEquals("", catalog.resolve("@string/x", null, false));
        assertEquals("😃\n你好", catalog.resolve("@string/caption", "zh-CN", true));
        assertThrows(IllegalArgumentException.class, () -> catalog.resolve("@string/unknown", "zh", true));
    }

    @Test public void dimensionsColorsAndImageInventoryAreTyped() {
        ResourceCatalog catalog = ResourceCatalog.parse(Map.of(
                ROOT + "/colors.json", json("{\"bg\":\"#EE00FF01\"}"),
                ROOT + "/dimens.json", json("{\"size\":\"16sp\"}"),
                ROOT + "/images.json", json("{\"logo\":\"assets/a.png\"}"),
                ROOT + "-night/images.json", json("{\"logo\":\"assets/b.webp\"}")));
        assertEquals(Set.of("@color/bg", "@dimen/size", "@drawable/logo"), catalog.references());
        assertEquals(Set.of("assets/a.png", "assets/b.webp"), catalog.images());
        assertEquals("assets/b.webp", catalog.resolve("@drawable/logo", null, true));
        assertEquals("#EE00FF01", catalog.resolve("@color/bg", null, true));
        assertEquals(16, catalog.resolve("@dimen/size", null, false, "sp"));
        assertThrows(IllegalArgumentException.class, () -> catalog.resolve("@dimen/size", "zh", false, "dp"));
        assertThrows(UnsupportedOperationException.class, () -> catalog.references().clear());
    }

    private static void reject(String path, byte[] data) {
        assertTrue(assertThrows(IllegalArgumentException.class, () ->
                ResourceCatalog.parse(Map.of(path, data))).getMessage().contains(path));
    }

    @Test public void strictFlatUtf8WithPathDiagnostics() {
        String path = ROOT + "/strings.json";
        for (String bad : List.of("[]", "{} extra", "{\"x\":1}", "{\"x\":{}}", "{\"x\":\"\\udc00\"}",
                "{\"x\":\"\\ud800\"}", "{\"x\":\"\\q\"}", "{\"x\":\"a\",\"\\u0078\":\"b\"}",
                "{\"x\":\"a\",}", "{\"x\":\"a\nb\"}", "{\"../\":\"a\"}")) reject(path, json(bad));
        reject(path, new byte[]{(byte) 0xff});
        reject(path, new byte[ResourceCatalog.MAX_FILE + 1]);
        reject(ROOT + "-night/strings.json", json("{\"x\":\"b\"}"));
        reject(ROOT + "/images.json", json("{\"x\":\"assets/../x.png\"}"));
        reject(ROOT + "/colors.json", json("{\"x\":\"#fff\"}"));
        reject(ROOT + "/dimens.json", json("{\"x\":\"9999999999dp\"}"));
        reject(ROOT + "-night-zh/strings.json", json("{}"));
        assertThrows(IllegalArgumentException.class, () -> ResourceCatalog.parse(Map.of(
                ROOT + "/dimens.json", json("{\"x\":\"2dp\"}"),
                ROOT + "-night/dimens.json", json("{\"x\":\"3sp\"}"))));
    }

    @Test public void aggregateLimitIsInclusive() {
        Map<String,byte[]> files = new HashMap<>();
        byte[] full = json("{}" + " ".repeat(ResourceCatalog.MAX_FILE - 2));
        for (char suffix = 'a'; suffix < 'i'; suffix++)
            files.put(ROOT + "-a" + suffix + "/strings.json", full);
        assertTrue(ResourceCatalog.parse(files).references().isEmpty());
        files.put(ROOT + "/strings.json", json("{}"));
        assertThrows(IllegalArgumentException.class, () -> ResourceCatalog.parse(files));
    }
}
