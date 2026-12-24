package com.nekolaska.ui;

import com.nekolaska.layout.LayoutSpec;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.LuaTable;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class LayoutTableTest {
    @Test public void formAndImageSnapshotUsesOnlyApplicableAttributes() {
        var g = LuaPlatform.bareGlobals();
        try {
            var table = g.execute("""
                return {"Column", {"Input",id="name",hint="名字",singleLine=false},
                  {"Row",{"Switch",checked=true},{"CheckBox",enabled=false}},
                  {"Image",src="assets/images/avatar.webp",scale="crop",description="头像"}}
                """).arg1().checktable();
            g.runGuarded(() -> {
                var root = LayoutTable.parse(table);
                assertEquals(false, root.children.get(0).get("singleLine"));
                assertEquals(true, root.children.get(1).children.get(0).get("checked"));
                assertEquals("crop", root.children.get(2).get("scale"));
                assertEquals("match", root.kind.defaultSize(true, 0));
                assertEquals(0, LayoutSpec.Kind.Row.defaultSize(true, 1));
                assertEquals("wrap", LayoutSpec.Kind.Box.defaultSize(true, 0));
            });
        } finally { g.close(); }
    }
    public static final class FakeUi {
        LayoutSpec.Node root;
        public void render(LuaTable table) { root = LayoutTable.parse(table); }
    }

    @Test public void renderTakesDetachedSnapshotThroughPageBridge() {
        var globals = LuaPlatform.bareGlobals();
        var ui = new FakeUi();
        try {
            globals.runGuarded(() -> globals.set("ui", Coercion.toLua(globals, ui)));
            globals.execute("""
                    local layout = {"Column",id="page",padding=24,gap=10,
                        {"Text",id="title",text="你好😀",bold=true}}
                    ui.render(layout)
                    layout[2].text = "changed"
                    """);
        } finally { globals.close(); }
        assertEquals(LayoutSpec.Kind.Column, ui.root.kind);
        assertEquals("page", ui.root.id);
        assertEquals(24, ui.root.number("padding", 0));
        assertEquals(10, ui.root.number("gap", 0));
        var title = ui.root.children.getFirst();
        assertEquals("title", title.id);
        assertEquals("你好😀", title.get("text"));
        assertEquals(true, title.get("bold"));
    }

    @Test public void rejectsInvalidDataBeforeRendering() {
        var globals = LuaPlatform.bareGlobals();
        try {
            for (String source : new String[]{
                    "return {'Text',checked=false}", "return {'Image',text='oops'}",
                    "return {'Input',singleLine=1}", "return {'Image',src='assets/../a.png'}",
                    "local t={'Column'} for i=1,17 do t[i+1]={'Image',src='assets/'..i..'.png'} end return t",
                    "local t={'Row'} t[2]=t return t",
                    "return {'Row',[3]={'Text'}}",
                    "return {'Text',text=function() end}",
                    "return {'Text',text='\\255'}",
                    "return {'Row',gap=4294967297}",
                    "return {'Row',gap=1.5}",
                    "local t={'Row'} for i=1,24 do t={'Row',t} end return t",
                    "local t={'Row'} for i=2,256 do t[i]={'Row',{'Text'}} end return t"}) {
                var table = globals.execute(source).arg1().checktable();
                globals.runGuarded(() -> assertThrows(source, IllegalArgumentException.class, () -> LayoutTable.parse(table)));
            }
            globals.runGuarded(() -> {
                var table = new LuaTable(globals);
                table.rawset(1, "Text");
                table.setmetatable(new LuaTable(globals));
                assertThrows(IllegalArgumentException.class, () -> LayoutTable.parse(table));
            });
        } finally { globals.close(); }
    }
}
