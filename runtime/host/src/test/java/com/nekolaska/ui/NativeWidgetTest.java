package com.nekolaska.ui;

import com.nekolaska.layout.LayoutSpec;
import com.nekolaska.layout.ResourceCatalog;
import com.nekolaska.layout.RuntimeProfile;
import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class NativeWidgetTest {
    private static final PageClasses LITE = PageClasses.platform(RuntimeProfile.LITE, NativeWidgetTest.class.getClassLoader());
    private static final PageClasses ANDROIDX = PageClasses.platform(RuntimeProfile.ANDROIDX, LITE.loader);
    private static final PageClasses MATERIAL = PageClasses.platform(RuntimeProfile.MATERIAL, LITE.loader);
    @Test public void trustAndProfileAreCheckedBeforeLoadingAnyClass() {
        String compat = "androidx.appcompat.widget.AppCompatButton";
        String material = "com.google.android.material.button.MaterialButton";
        assertThrows(SecurityException.class, () -> NativeWidget.request(null, "android.widget.Button"));
        NativeWidget.request(LITE, "android.widget.Button");
        assertThrows(IllegalArgumentException.class, () -> NativeWidget.request(LITE, compat));
        NativeWidget.request(ANDROIDX, compat);
        assertThrows(IllegalArgumentException.class, () -> NativeWidget.request(ANDROIDX, material));
        NativeWidget.request(MATERIAL, material);
    }

    @Test public void constructorNeedsPublicConcreteSubtypeAndExactContext() {
        ClassLoader loader = getClass().getClassLoader();
        NativeWidget builder = NativeWidget.request(LITE, "java.lang.StringBuilder");
        assertEquals("context", builder.create(loader, CharSequence.class, String.class, "context").toString());
        assertThrows(IllegalArgumentException.class, () -> builder.create(loader, Runnable.class, String.class, ""));
        assertThrows(IllegalArgumentException.class, () -> builder.create(loader, CharSequence.class, Object.class, ""));
        assertThrows(IllegalArgumentException.class, () -> NativeWidget.request(LITE,
                "java.lang.CharSequence").create(loader, CharSequence.class, String.class, ""));
        assertThrows(IllegalArgumentException.class, () -> NativeWidget.request(LITE,
                "android.widget.Missing").create(loader, Object.class, String.class, ""));
    }

    @Test public void onlyDeclaredContainersAcceptNewIdsWithinTheSharedTreeBudget() {
        var state = new LayoutState(new LayoutSpec.Resources(ResourceCatalog.parse(Map.of()), "en", false));
        assertThrows(IllegalArgumentException.class, () -> state.nativeCapacity("root", "newId"));
        state.mount(Map.of(1, "Column", "id", "root", 2, Map.of(1, "Row", "id", "row"),
                3, Map.of(1, "Box", "id", "box"), 4, Map.of(1, "Input", "id", "input"),
                5, Map.of(1, "Text")));
        for (String id : new String[]{"root", "row", "box"}) {
            assertEquals(251, state.nativeCapacity(id, "newId"));
            assertThrows(IllegalArgumentException.class, () -> state.nativeCapacity(id, "input"));
            assertThrows(IllegalArgumentException.class, () -> state.nativeCapacity(id, "invalid name"));
        }
        assertThrows(IllegalArgumentException.class, () -> state.nativeCapacity("input", "other"));
        state.theme("dark");
        assertEquals(251, state.nativeCapacity("box", "other"));
    }
}
