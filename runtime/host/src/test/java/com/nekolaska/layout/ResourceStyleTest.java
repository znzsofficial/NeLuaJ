package com.nekolaska.layout;

import java.util.*;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ResourceStyleTest {
    private static final String THEME = "res/values/themes.json";
    private static final String STYLE = "res/values/styles.json";

    private static byte[] json(String value) { return value.getBytes(UTF_8); }

    private static Map<String,byte[]> resources() {
        Map<String,byte[]> files = new HashMap<>();
        files.put("res/values/colors.json", json("""
            {"ink":"#111111", "accent":"#0000FF"}
            """));
        files.put("res/values/dimens.json", json("""
            {"title":"18sp", "gap":"12dp"}
            """));
        files.put(THEME, json("""
            {"color.primary":"@color/ink", "dimen.gap":"@dimen/gap"}
            """));
        files.put(STYLE, json("""
            {"Heading.textColor":"?color/primary", "Heading.textSize":"@dimen/title",
             "Heading.bold":"true","Heading.padding":"?dimen/gap","Heading.width":"match"}
            """));
        return files;
    }

    @Test public void stylesAndAliasesSelectEachLayerIndependently() {
        var files = resources();
        files.put("res/values-zh/themes.json", json("""
            {"color.primary":"@color/accent"}
            """));
        files.put("res/values-night/colors.json", json("""
            {"accent":"#9999FF"}
            """));
        files.put("res/values-night/styles.json", json("""
            {"Heading.bold":"false", "Heading.padding":"8"}
            """));
        var catalog = ResourceCatalog.parse(files);
        assertTrue(catalog.references().containsAll(Set.of("@style/Heading", "?color/primary", "?dimen/gap")));
        assertFalse(catalog.references().contains("@style/Heading.bold"));
        var attrs = catalog.style("@style/Heading", "zh-CN", true);
        assertEquals(false, attrs.get("bold"));
        assertEquals(8, attrs.get("padding"));
        assertEquals("match", attrs.get("width"));
        assertEquals("@dimen/title", attrs.get("textSize"));
        assertEquals("?color/primary", attrs.get("textColor"));
        assertThrows(UnsupportedOperationException.class, () -> attrs.clear());
        assertEquals("#9999FF", catalog.resolve("?color/primary", "zh-CN", true));
        assertEquals("#0000FF", catalog.resolve("?color/primary", "zh-CN", false));
        assertEquals("#111111", catalog.resolve("?color/primary", "en", true));
        assertEquals(12, catalog.resolve("?dimen/gap", "en", false, "dp"));
        assertThrows(IllegalArgumentException.class, () -> catalog.resolve("?dimen/gap", "en", false, "sp"));
        assertThrows(IllegalArgumentException.class, () -> catalog.style("@style/Missing", "", false));
    }

    @Test public void inlinePropertiesOverrideStyleBeforeLayoutValidation() {
        var values = new LayoutSpec.Resources(ResourceCatalog.parse(resources()), "en", false);
        var root = LayoutSpec.parse(Map.of(1, "Column", 2,
                Map.of(1, "Text", "style", "@style/Heading", "bold", false)), values);
        var child = root.children.get(0);
        assertEquals("#111111", child.get("textColor"));
        assertEquals(12, child.get("padding"));
        assertEquals(18, child.get("textSize"));
        assertEquals(false, child.get("bold"));
        assertThrows(IllegalArgumentException.class, () -> LayoutSpec.parse(Map.of(
                1, "Column", 2, Map.of(1, "Image", "style", "@style/Heading")), values));
    }

    private static void reject(String path, String json) {
        var files = resources();
        files.put(path, json(json));
        assertThrows(json, IllegalArgumentException.class, () -> ResourceCatalog.parse(files));
    }

    @Test public void rejectsBrokenLinksEvenInUnselectedVariants() {
        String styles = "res/values-night/styles.json", themes = "res/values-night/themes.json";
        reject(themes, "{\"color.primary\":\"?color/primary\"}");
        reject(themes, "{\"color.primary\":\"@color/missing\"}");
        reject(themes, "{\"color.primary\":\"@dimen/gap\"}");
        reject(themes, "{\"dimen.gap\":\"@dimen/title\"}");
        reject(themes, "{\"color.other\":\"@color/ink\"}");
        reject(styles, "{\"Heading.textColor\":\"?color/missing\"}");
        reject(styles, "{\"Heading.textSize\":\"?dimen/gap\"}");
        reject(styles, "{\"Heading.padding\":\"@dimen/title\"}");
        reject(styles, "{\"Heading.bold\":\"@color/ink\"}");
        reject(styles, "{\"Heading.height\":\"8\"}");
        reject("res/values-night/dimens.json", "{\"gap\":\"999dp\"}");
    }

    @Test public void rejectsUnknownAndBehavioralProperties() {
        reject(STYLE, "{\"Heading.id\":\"name\"}");
        reject(STYLE, "{\"Heading.style\":\"@style/Heading\"}");
        reject(STYLE, "{\"Heading.textColour\":\"#001122\"}");
        reject(STYLE, "{\"Heading.bold\":\"yes\"}");
        reject(STYLE, "{\"Heading.textSize\":\"999\"}");
        reject(STYLE, "{\"Heading.gap\":\"1\",\"Heading.gap\":\"3\"}");
        reject(STYLE, "{\"Heading\":\"title\"}");
    }
}
