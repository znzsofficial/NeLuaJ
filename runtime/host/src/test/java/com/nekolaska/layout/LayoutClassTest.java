package com.nekolaska.layout;

import com.nekolaska.layout.LayoutSpec.Kind;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class LayoutClassTest {
    private static final LayoutClass LINEAR = LayoutClass.resolve("android.widget.LinearLayout");
    private static final LayoutClass BUTTON = LayoutClass.resolve("android.widget.Button");

    @Test public void androidListAcceptsItemListenersAndRejectsTheThrowingClickOverride() {
        var list = LayoutClass.resolve("android.widget.ListView");
        var event = new LayoutClass.Event(0);
        var parsed = LayoutSpec.parse(Map.of(1, list, "onItemClick", event, "dividerHeight", 1, "itemsCanFocus", true));
        assertEquals(event, parsed.extras.get("onItemClick"));
        invalid(Map.of(1, list, "onClick", event));
        invalid(Map.of(1, list, "dividerHeight", -1));
    }

    @Test public void recyclerUsesARealViewWithoutListViewOnlyPropertiesOrChildren() {
        String name = "androidx.recyclerview.widget.RecyclerView";
        var recycler = LayoutClass.resolve(name);
        assertTrue(recycler.recycler());
        assertFalse(RuntimeProfile.LITE.allowsClass(name));
        assertTrue(RuntimeProfile.ANDROIDX.allowsClass(name));
        assertTrue(RuntimeProfile.MATERIAL.allowsClass(name));
        var list = LayoutSpec.parse(Map.of(1, recycler, "id", "rows", "width", "match", "height", "match"));
        assertEquals(Kind.List, list.kind);
        assertEquals(name, list.widget.name);
        assertNull(recycler.attribute("dividerHeight"));
        invalid(Map.of(1, recycler, "dividerHeight", 8));
        invalid(Map.of(1, recycler, "onItemClick", new LayoutClass.Event(0)));
        invalid(Map.of(1, recycler, 2, Map.of(1, BUTTON)));
    }

    @Test public void materialFieldOwnsOneLogicalEditorAndTypedFormOptions() {
        var field = LayoutClass.resolve("com.google.android.material.textfield.TextInputLayout");
        var editor = LayoutClass.resolve("com.google.android.material.textfield.TextInputEditText");
        var input = Map.of(1, editor, "id", "name", "singleLine", true);
        var layout = LayoutSpec.parse(Map.of(1, field, "hint", "姓名", "counterEnabled", true,
                "counterMaxLength", 30, "helperText", "必填", "boxBackgroundMode", 2, 2, input));
        assertEquals("姓名", layout.get("hint"));
        assertEquals("name", layout.children.get(0).id);
        assertEquals("必填", layout.extras.get("helperText"));
        assertEquals(CharSequence.class, field.attribute("error").parameter);
        assertEquals(1, LayoutSpec.parse(Map.of(1, field, 2, Map.of(1, "Input"))).children.size());
        invalid(Map.of(1, field));
        invalid(Map.of(1, field, 2, Map.of(1, BUTTON)));
        invalid(Map.of(1, field, 2, input, 3, Map.of(1, editor)));
        invalid(Map.of(1, field, 2, input, "counterMaxLength", 0));
        invalid(Map.of(1, field, 2, input, "boxBackgroundMode", 3));
        invalid(Map.of(1, field, 2, input, "placeholderText", false));
        invalid(Map.of(1, field, 2, input, "singleLine", true));
        assertThrows(IllegalArgumentException.class, () -> LayoutSpec.parsePatch(Map.of(1, field, 2, input), null));
    }

    @Test public void indicatorRangeIsAppliedBeforeProgressAndControlStateStaysPrivate() {
        for (String type : java.util.List.of("LinearProgressIndicator", "CircularProgressIndicator")) {
            var bar = LayoutClass.resolve("com.google.android.material.progressindicator." + type);
            assertTrue(bar.progress());
            assertTrue(RuntimeProfile.MATERIAL.widgets().contains(bar.name));
            assertFalse(RuntimeProfile.ANDROIDX.allowsClass(bar.name));
            var table = new java.util.LinkedHashMap<Object,Object>();
            table.put(1, bar);
            table.put("progress", 150);
            table.put("max", 200);
            table.put("enabled", false);
            var parsed = LayoutSpec.parse(table);
            assertEquals(java.util.List.of("max", "progress"), new java.util.ArrayList<>(parsed.extras.keySet()));
            assertEquals(false, parsed.get("enabled"));
            invalid(Map.of(1, bar, 2, Map.of(1, "Button")));
            invalid(Map.of(1, bar, "max", 2, "progress", 3));
            invalid(Map.of(1, bar, "indeterminate", true, "progress", 1));
            invalid(Map.of(1, bar, "progress", -1));
            invalid(Map.of(1, bar, "max", 0));
            invalid(Map.of(1, bar, "indeterminate", 1));
        }
    }

    @Test public void cardAndButtonGeometryHaveDistinctJavaSetterTypes() {
        var card = LayoutClass.resolve("com.google.android.material.card.MaterialCardView");
        var button = LayoutClass.resolve("com.google.android.material.button.MaterialButton");
        var tree = LayoutSpec.parse(Map.of(1, card, "radius", 2.5, "strokeWidth", 1, "cardElevation", 4,
                2, Map.of(1, button, "cornerRadius", 10)));
        assertEquals(2.5, tree.extras.get("radius"));
        assertEquals("setCornerRadius", button.attribute("cornerRadius").setter);
        assertEquals(int.class, button.attribute("cornerRadius").parameter);
        assertEquals(float.class, card.attribute("radius").parameter);
        assertNull(BUTTON.attribute("cornerRadius"));
        invalid(Map.of(1, card, "radius", -1));
        invalid(Map.of(1, card, "strokeWidth", 1.5));
        invalid(Map.of(1, button, "cornerRadius", "12dp"));
    }

    @Test public void appBarsAcceptVerticalChildrenAndKeepToolbarAndNavigationInternalsPrivate() {
        var bar = LayoutClass.resolve("com.google.android.material.appbar.AppBarLayout");
        var toolbar = LayoutClass.resolve("com.google.android.material.appbar.MaterialToolbar");
        var compat = LayoutClass.resolve("androidx.appcompat.widget.Toolbar");
        var nav = LayoutClass.resolve("com.google.android.material.bottomnavigation.BottomNavigationView");
        assertTrue(RuntimeProfile.ANDROIDX.allowsClass(compat.name));
        assertFalse(RuntimeProfile.LITE.allowsClass(compat.name));
        var root = LayoutSpec.parse(Map.of(1, bar, 2, Map.of(1, toolbar, "title", "应用", "subtitle", "列表")));
        assertEquals(Kind.Column, root.kind);
        assertEquals("应用", root.children.get(0).extras.get("title"));
        assertEquals(toolbar, root.children.get(0).widget);
        invalid(Map.of(1, bar, "orientation", "horizontal"));
        invalid(Map.of(1, bar.subclass("demo.Bar"), "orientation", 0));
        invalid(Map.of(1, toolbar, "title", 42));
        for (var widget : java.util.List.of(bar, toolbar, nav)) {
            assertTrue(RuntimeProfile.MATERIAL.widgets().contains(widget.name));
            assertFalse(RuntimeProfile.ANDROIDX.allowsClass(widget.name));
        }
        for (var leaf : java.util.List.of(compat, toolbar, nav, nav.subclass("demo.Nav"))) {
            assertNotNull(LayoutSpec.parse(Map.of(1, leaf)));
            invalid(Map.of(1, leaf, 2, Map.of(1, "Text")));
        }
    }

    @Test public void exactTypesAndLayoutDirectionAreIndependentOfAvailableClasses() {
        assertNull(LayoutClass.resolve("Button"));
        assertNull(LayoutClass.resolve("app.ui.Button"));
        assertNull(LayoutClass.resolve("android.widget.SeekBar"));
        assertEquals(BUTTON, LayoutClass.resolve(BUTTON.name));
        assertNotEquals(BUTTON, new LayoutClass("app.ui.Button", Kind.Button));
        assertEquals(Kind.Row, Kind.named(LINEAR));
        assertEquals(Kind.Row, LayoutSpec.parse(Map.of(1, LINEAR)).kind);
        assertEquals(Kind.Column, LayoutSpec.parse(Map.of(1, LINEAR, "orientation", 1)).kind);
        assertEquals(Kind.Row, LayoutSpec.parse(Map.of(1, LINEAR, "orientation", "horizontal")).kind);
        assertEquals(Kind.Switch, LayoutClass.resolve("androidx.appcompat.widget.SwitchCompat").kind);
        var material = LayoutClass.resolve("com.google.android.material.button.MaterialButton");
        assertEquals(Kind.Button, material.kind);
        assertFalse(RuntimeProfile.LITE.allowsClass(material.name));
        assertTrue(RuntimeProfile.MATERIAL.allowsClass(material.name));
    }

    @Test public void typedFieldsUseStyleAndPreserveRawSourceForUpdates() {
        var catalog = ResourceCatalog.parse(Map.of("res/values/styles.json",
                "{\"Card.width\":\"match\"}".getBytes(UTF_8)));
        var event = new LayoutClass.Event(0);
        var child = new HashMap<Object,Object>(Map.of(1, BUTTON, "id", "ok", "style", "@style/Card",
                "layout_width", "48dp", "layout_height", "wrap_content", "layout_weight", 1,
                "textSize", "16sp", "onClick", event, "alpha", 0.5));
        var indexed = LayoutSpec.parseIndexed(Map.of(1, LINEAR, "orientation", "vertical",
                "layout_width", "match_parent", "padding", "12dp", 2, child),
                new LayoutSpec.Resources(catalog, "en", false));
        var root = indexed.root();
        assertEquals(Kind.Column, root.kind);
        assertEquals("match", root.get("width"));
        assertEquals(12, root.get("padding"));
        assertSame(child, indexed.bindings().get("ok").source());
        assertFalse(child.containsKey("width"));
        var button = root.children.get(0);
        assertSame(BUTTON, button.widget);
        assertEquals(48, button.get("width"));
        assertEquals("wrap", button.get("height"));
        assertEquals(1, button.get("weight"));
        assertEquals(16, button.get("textSize"));
        assertEquals(Map.of("onClick", event, "alpha", 0.5), button.extras);
        assertThrows(UnsupportedOperationException.class, () -> button.extras.clear());
    }

    @Test public void aliasesAndExtrasDoNotLoosenStringLayoutsOrSchemaValidation() {
        var plain = LayoutSpec.parse(Map.of(1, "Column"));
        assertNull(plain.widget);
        assertTrue(plain.extras.isEmpty());
        invalid(Map.of(1, "Row", "orientation", "vertical"));
        invalid(Map.of(1, "Button", "alpha", 0.5));
        invalid(Map.of(1, "Row", 2, Map.of(1, "Button", "layout_width", "wrap_content")));
        invalid(Map.of(1, "Button", "textSize", "12sp"));
        invalid(Map.of(1, LINEAR, "orientation", "left"));
        invalid(Map.of(1, BUTTON, "orientation", 1));
        invalid(Map.of(1, BUTTON, "width", 0, "layout_width", 0));
        invalid(Map.of(1, BUTTON, "textSize", "12dp"));
        invalid(Map.of(1, BUTTON, "alpha", Double.NaN));
        invalid(Map.of(1, BUTTON, "alpha", new LayoutClass.Event(1)));
        invalid(Map.of(1, BUTTON, "tag", Map.of()));
        invalid(Map.of(1, BUTTON, "tag", "x".repeat(131073)));
        invalid(Map.of(1, LINEAR, 2, Map.of(1, BUTTON, "id", "same"), 3, Map.of(1, "Text", "id", "same")));
    }

    private static void invalid(Map<Object,Object> table) {
        assertThrows(IllegalArgumentException.class, () -> LayoutSpec.parse(table));
    }
}
