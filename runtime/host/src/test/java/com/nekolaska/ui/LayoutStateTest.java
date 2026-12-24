package com.nekolaska.ui;

import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.layout.ResourceCatalog;
import java.util.*;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class LayoutStateTest {
    @Test public void textFieldPatchKeepsOneMountedInputDuringThemeReplay() {
        var field = com.nekolaska.layout.LayoutClass.resolve("com.google.android.material.textfield.TextInputLayout");
        var editor = com.nekolaska.layout.LayoutClass.resolve("com.google.android.material.textfield.TextInputEditText");
        var catalog = ResourceCatalog.parse(Map.of(
                "res/values/strings.json", "{\"name\":\"Name\"}".getBytes(UTF_8),
                "res/values-night/strings.json", "{\"name\":\"Night\"}".getBytes(UTF_8)));
        var state = new LayoutState(new LayoutSpec.Resources(catalog, "en", false));
        var input = new HashMap<Object,Object>(Map.of(1, editor, "id", "name"));
        state.mount(new HashMap<>(Map.of(1, field, "id", "field", 2, input)));
        assertEquals("Name", state.update("field", Map.of("hint", "@string/name")).get("hint"));
        assertThrows(IllegalArgumentException.class, () -> state.nativeCapacity("field", "extra"));
        state.update("name", Map.of("text", "Ada"));
        var next = state.theme("dark").after();
        assertEquals("Night", next.get("hint"));
        assertEquals("Ada", next.children.get(0).get("text"));
    }
    @Test public void dynamicChildrenCannotEnterLibraryOwnedNavigationTrees() {
        var state = new LayoutState(null);
        var toolbar = com.nekolaska.layout.LayoutClass.resolve("androidx.appcompat.widget.Toolbar");
        state.mount(Map.of(1, toolbar, "id", "bar"));
        assertThrows(IllegalArgumentException.class, () -> state.nativeCapacity("bar", "child"));
    }

    @Test public void indexedMountTracksRawStyledTargetsAndResolvedTextBudget() {
        var catalog = ResourceCatalog.parse(Map.of("res/values/styles.json",
                "{\"Heading.textColor\":\"#111111\"}".getBytes(UTF_8)));
        var state = new LayoutState(new LayoutSpec.Resources(catalog, "en", false));
        var title = new HashMap<Object,Object>(Map.of(1, "Text", "id", "t", "style", "@style/Heading"));
        state.mount(Map.of(1, "Column", "id", "p", 2, title, 3, Map.of(1, "Text", "text", "ab")));
        assertEquals(253, state.nativeCapacity("p", "extra"));
        // Two ids, the resolved color and anonymous text already consume 11 characters.
        String full = "a".repeat(131072 - 11);
        state.update("t", Map.of("text", full));
        assertSame(full, title.get("text"));
        assertFalse(title.containsKey("textColor"));
        assertThrows(IllegalArgumentException.class, () -> state.update("t", Map.of("text", full + "b")));
        assertEquals(full, state.theme("dark").after().children.get(0).get("text"));
        state.update("t", Map.of("text", "short"));
        assertEquals("short", title.get("text"));
    }

    @Test public void rejectedMountDoesNotPublishPartialBindings() {
        var state = new LayoutState(null);
        var duplicate = Map.of(1, "Text", "id", "old");
        assertThrows(IllegalArgumentException.class,
                () -> state.mount(Map.of(1, "Row", 2, duplicate, 3, duplicate)));
        state.mount(Map.of(1, "Column", "id", "root"));
        assertEquals(255, state.nativeCapacity("root", "old"));
    }

    @Test public void patchIsAtomicAndSurvivesThemeChanges() {
        var catalog = ResourceCatalog.parse(Map.of(
            "res/values/colors.json", "{\"ink\":\"#111111\"}".getBytes(UTF_8),
            "res/values-night/colors.json", "{\"ink\":\"#EEEEEE\"}".getBytes(UTF_8)));
        var state = new LayoutState(new LayoutSpec.Resources(catalog, "en", false));
        var title = new HashMap<Object,Object>(Map.of(1, "Text", "id", "label", "text", "old"));
        state.mount(Map.of(1, "Column", 2, title, 3, Map.of(1, "List", "id", "rows", "height", 200)));
        var patch = state.update("label", Map.of("text", "saved", "textColor", "@color/ink"));
        assertEquals("#111111", patch.get("textColor"));
        assertThrows(IllegalArgumentException.class, () -> state.update("label", Map.of("text","bad","checked",true)));
        assertThrows(IllegalArgumentException.class, () -> state.update("rows", Map.of("id", "other")));
        var changed = state.theme("dark");
        assertEquals("saved", changed.after().children.get(0).get("text"));
        assertEquals("#EEEEEE", changed.after().children.get(0).get("textColor"));
        assertNull(state.theme("dark"));
        assertEquals("#111111", state.theme("system").after().children.get(0).get("textColor"));
        assertThrows(IllegalArgumentException.class, () -> state.theme("typo"));
    }
}
