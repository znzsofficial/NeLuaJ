package com.nekolaska.layout;

import com.nekolaska.layout.LayoutSpec.Kind;
import com.nekolaska.layout.LayoutSpec.Property;
import com.nekolaska.ui.LayoutTable;
import org.junit.Test;
import org.luajvm.vm.LuaPlatform;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class LayoutReferenceTest {
    @Test public void publishedReferenceFollowsCurrentSchema() throws IOException {
        Path page = Path.of("../../docs/manual/layout-reference.md");
        if (!Files.exists(page)) page = Path.of("docs/manual/layout-reference.md");
        assertEquals("Run :runtime-host:renderLayoutReference to refresh the checked-in manual",
                LayoutReference.render(), Files.readString(page, UTF_8).replace("\r\n", "\n"));
    }

    @Test public void everyDocumentedValueMatchesTheRuntimeParentAndWidgetMatrix() {
        var styles = ResourceCatalog.parse(Map.of("res/values/styles.json",
                "{\"Heading.padding\":\"8\"}".getBytes(UTF_8)));
        var resources = new LayoutSpec.Resources(styles, "", false);
        for (Kind kind : Kind.values()) {
            assertSame(kind, Kind.named(kind.name()));
            for (Property property : Property.values()) {
                assertSame(property, Property.named(property.name()));
                Map<Object,Object> widget = Map.of(1, kind.name(), property.name(), LayoutReference.example(property));
                verify(widget, resources, kind, null, property);
                for (Kind parent : Kind.values()) {
                    verify(Map.of(1, parent.name(), 2, widget), resources, kind, parent, property);
                }
            }
        }
    }

    private static void verify(Map<Object,Object> tree, LayoutSpec.Resources resources,
                               Kind kind, Kind parent, Property property) {
        String context = parent + " > " + kind + "." + property;
        if (property.allowed(kind, parent)) {
            var root = LayoutSpec.parse(tree, resources);
            var node = parent == null ? root : root.children.getFirst();
            assertSame(context, kind, node.kind);
            if (property == Property.style) assertEquals(context, 8, node.get("padding"));
            else assertEquals(context, LayoutReference.example(property), node.get(property.name()));
        } else {
            assertThrows(context, IllegalArgumentException.class, () -> LayoutSpec.parse(tree, resources));
        }
    }

    @Test public void exampleProducesTheShownRowAndInputThroughThePageParser() {
        var globals = LuaPlatform.bareGlobals();
        try {
            var table = globals.execute(LayoutReference.EXAMPLE).arg1().checktable();
            globals.runGuarded(() -> {
                var row = LayoutTable.parse(table);
                assertEquals(Kind.Row, row.kind);
                assertEquals("姓名", row.children.getFirst().get("text"));
                var input = row.children.get(1);
                assertEquals(Kind.Input, input.kind);
                assertEquals("name", input.id);
                assertEquals(1, input.number("weight", 0));
                assertEquals(0, row.kind.defaultSize(true, 1));
            });
        } finally {
            globals.close();
        }
    }

    @Test public void documentedStyleResolvesAndAllowsAnInlineOverride() {
        var catalog = ResourceCatalog.parse(Map.of("res/values/styles.json", LayoutReference.STYLE.getBytes(UTF_8)));
        var resources = new LayoutSpec.Resources(catalog, "", false);
        var title = LayoutSpec.parse(Map.of(1, "Text", "style", "@style/Heading", "bold", false), resources);
        assertEquals(18, title.number("textSize", 0));
        assertEquals(false, title.get("bold"));
    }
}
