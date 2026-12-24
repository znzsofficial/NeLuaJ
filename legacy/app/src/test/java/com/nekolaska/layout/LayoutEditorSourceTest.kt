package com.nekolaska.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luaj.LuaTable
import org.luaj.LuaValue
import org.luaj.lib.jse.JsePlatform
import java.io.File

class LayoutEditorSourceTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun checked(report: LuaTable): LuaTable {
        assertTrue(report["error"].tojstring(), report["ok"].toboolean())
        return report
    }

    private fun nodes(source: String): LuaValue = checked(LayoutEditorSource.inspect(source))["nodes"]

    private fun utf8(value: String): LuaValue = LuaValue.valueOf(value.toByteArray(Charsets.UTF_8))

    private fun text(value: LuaValue): String {
        val string = value.checkstring()
        val bytes = ByteArray(string.rawlen())
        string.copyInto(0, bytes, 0, bytes.size)
        return bytes.toString(Charsets.UTF_8)
    }

    private fun edit(source: String, path: String, key: String, value: LuaValue?): String =
        text(checked(LayoutEditorSource.edit(source, path, key, value))["text"])

    @Test fun reportsDirectResourceReferencesButKeepsThemReadOnly() {
        val source = """return {TextView, text = res.string.title, hint = res.string['entry_hint'],
            contentDescription = res.string.title .. '!', customStyle = themeRule(), lineSpacingExtra = '4dp'}"""
        val fields = nodes(source)["root"]["fields"]
        assertEquals("title", fields["text"]["stringResource"].tojstring())
        assertEquals("entry_hint", fields["hint"]["stringResource"].tojstring())
        assertFalse(fields["text"]["editable"].toboolean())
        assertTrue(fields["contentDescription"]["stringResource"].isnil())
        assertEquals(source.replace("'4dp'", "'8dp'"), edit(source, "root", "lineSpacingExtra", utf8("8dp")))
    }

    @Test fun locatesTheDisplayedStringInItsLocaleOrBaseFileWithoutRunningLua() {
        val project = temporary.newFolder("project").canonicalFile
        val strings = project.resolve("res/string").apply { mkdirs() }
        val base = strings.resolve("init.lua").apply { writeText("title = 'Default'\nhint = 'Type here'\n") }
        val locale = strings.resolve("zh-rTW.lua").apply {
            writeText("--[[\r\ntitle = 'comment'\r\n]]\r\nfunction unused() title = 'not global' end\r\ntitle = '送出'\r\n")
        }
        fun locate(key: String, value: String, language: String = "zh-rTW") =
            LayoutStringSource.locate(project.path, language, key, value)

        val translated = locate("title", "送出")
        assertEquals(locale.path, translated["path"].tojstring())
        assertEquals(5, translated["line"].toint())
        assertTrue(translated["version"].isstring())
        val inherited = locate("hint", "Type here")
        assertEquals(base.path, inherited["path"].tojstring())
        assertEquals(2, inherited["line"].toint())
        assertTrue(locate("title", "Default").isnil())
        assertTrue(locate("title", "Default", "../private").isnil())

        locale.writeText("title = should_not_run()\n")
        assertTrue(locate("title", "送出").isnil())
        locale.writeText("title = 'Previous'\ntitle = '送出'\n")
        assertTrue(locate("title", "送出").isnil())
    }

    @Test fun editsOnlyTheChildValueAlongsideImportsStylesFunctionsAndRequiredLayouts() {
        val source = """
            -- existing layout
            import "android.widget.*"
            error("inspection and editing must not execute this chunk")
            local function outside()
              return {SomethingElse, text='ignored'}
            end
            return {
              LinearLayout;
              style= {padding='16dp'};
              onClick=function(v)
                local data={v, v}; -- in the callback, not the layout
                if v then return {TextView, text='before🌱'} end
                return data
              end;
              onLongClick=outside;
              customFlag = true;
              require 'project.child'; -- this is slot 2, not source-editable
              {TextView; ['text'] = 'before🌱'}; -- slot 3
            }; -- eof
        """.trimIndent().replace("\n", "\r\n")
        val inspected = nodes(source)
        val root = inspected["root"]
        assertEquals("LinearLayout", root["className"].tojstring())
        assertEquals(7, root["line"].toint())
        assertEquals("table", root["fields"]["style"]["kind"].tojstring())
        assertFalse(root["fields"]["style"]["editable"].toboolean())
        assertFalse(root["fields"]["onClick"]["editable"].toboolean())
        assertFalse(root["fields"]["onLongClick"]["editable"].toboolean())
        assertTrue(root["fields"]["customFlag"]["editable"].toboolean())
        assertTrue(inspected["root/2"].isnil())
        assertEquals("TextView", inspected["root/3"]["className"].tojstring())
        assertEquals("before🌱", text(inspected["root/3"]["fields"]["text"]["value"]))

        val newText = "你好 'Lua' \\ 😀\nnext"
        val updated = edit(source, "root/3", "text", utf8(newText))
        val expected = source.replace("['text'] = 'before🌱'", "['text'] = '你好 \\'Lua\\' \\\\ 😀\\nnext'")
        assertEquals(expected, updated)
        assertEquals(newText, text(nodes(updated)["root/3"]["fields"]["text"]["value"]))
    }

    @Test fun insertsBeforeClosingLineWithoutMovingTailCommentOrChangingLineEndings() {
        val source = "-- 保留\r\nreturn {\r\n\tTextView;\r\n\ttext = 'a' -- retain\r\n}\r\n-- eof"
        val expected = source.replace("'a' -- retain\r\n", "'a'; -- retain\r\n\tlayout_height = 0\r\n")
        val updated = edit(source, "root", "layout_height", LuaValue.ZERO)
        assertEquals(expected, updated)
        assertEquals(LuaValue.TNUMBER, nodes(updated)["root"]["fields"]["layout_height"]["value"].type())
        assertEquals(updated, edit(updated, "root", "missing", LuaValue.NIL))

        val inline = "return {TextView --[=[note]=] }"
        assertEquals("return {TextView, --[=[note]=] [\"end\"] = false }", edit(inline, "root", "end", LuaValue.FALSE))
    }

    @Test fun holesAndConflictsDoNotRenumberActualTableKeysOrLockOtherNodes() {
        val source = """
            return {
              LinearLayout;
              text='first'; ["\x74ext"]='second';
              alpha=computeAlpha(); ['8']='named';
              [2]={TextView, id='explicit'}; {TextView, id='implicit'};
              [5]={TextView, id='editable'};
              [7]={TextView, [computedKey()]=true, text='ambiguous'};
              [8]={TextView, id='last'};
              [2.5]=ignored; [true]=ignored;
            }
        """.trimIndent()
        val inspected = nodes(source)
        val fields = inspected["root"]["fields"]
        assertEquals("duplicate", fields["text"]["kind"].tojstring())
        assertFalse(fields["text"]["editable"].toboolean())
        assertFalse(fields["alpha"]["editable"].toboolean())
        assertEquals("named", fields["8"]["value"].tojstring())
        for (index in listOf(2, 3, 4, 6, 7)) assertTrue("slot $index", inspected["root/$index"].isnil())
        assertEquals("editable", inspected["root/5"]["fields"]["id"]["value"].tojstring())
        assertEquals("last", inspected["root/8"]["fields"]["id"]["value"].tojstring())
        assertEquals(source.replace("id='editable'", "id='changed'"), edit(source, "root/5", "id", LuaValue.valueOf("changed")))
        for ((path, key) in listOf("root" to "text", "root" to "alpha", "root/2" to "id", "root/7" to "text")) {
            assertFalse(LayoutEditorSource.edit(source, path, key, LuaValue.FALSE)["ok"].toboolean())
        }
    }

    @Test fun comparisonConsumesOneSlotAndInsertionKeepsAnExpandingTailInPlace() {
        val source = "return {LinearLayout, flag == 'x', {TextView,text='y'}, [7]={TextView}, require('last');}"
        val inspect = nodes(source)
        assertTrue(inspect["root/2"].isnil())
        assertEquals("TextView", inspect["root/3"]["className"].tojstring())
        assertTrue(inspect["root/7"].isnil())
        val updated = edit(source, "root", "enabled", LuaValue.FALSE)
        assertEquals(source.replace("require('last')", "enabled = false; require('last')"), updated)
        assertTrue(nodes(updated)["root/7"].isnil())
    }

    @Test fun bareTablesAndGroupedValuesPreserveSpellingAndSignedNumberTrivia() {
        val source = "-- first line\r  { android.widget.TextView; ['visible'] = (true); z = - -- keep\r    17; };"
        val inspected = nodes(source)["root"]
        assertEquals(2, inspected["line"].toint())
        assertEquals("android.widget.TextView", inspected["className"].tojstring())
        assertEquals(-17, inspected["fields"]["z"]["value"].toint())
        assertEquals(source.replace("(true)", "(nil)"), edit(source, "root", "visible", null))
        assertEquals(source.replace("    17;", "    54;"), edit(source, "root", "z", LuaValue.valueOf(-54)))
        assertEquals(source.replace("- -- keep\r    17", " -- keep\r    0"), edit(source, "root", "z", LuaValue.ZERO))
    }

    @Test fun stringAndNumericLiteralsRetainTypedValuesAndNoOpKeepsOriginalBytes() {
        val source = "return {TextView, text=[=[\r\n标题 🌱]=], char='\\xC3\\xA9', large=0x7fffffffffffffff, opacity=1.25e-2}"
        val fields = nodes(source)["root"]["fields"]
        assertEquals("标题 🌱", text(fields["text"]["value"]))
        assertEquals("é", text(fields["char"]["value"]))
        assertEquals(Long.MAX_VALUE, fields["large"]["value"].tolong())
        assertEquals(0.0125, fields["opacity"]["value"].todouble(), 0.0)
        assertEquals(source, edit(source, "root", "text", utf8("标题 🌱")))
        val bytes = LuaValue.valueOf(byteArrayOf(-1, 0, 34))
        val updated = edit(source, "root", "char", bytes)
        assertTrue(bytes.raweq(nodes(updated)["root"]["fields"]["char"]["value"]))
        val negative = edit(updated, "root", "large", LuaValue.valueOf(Long.MIN_VALUE))
        assertEquals(Long.MIN_VALUE, nodes(negative)["root"]["fields"]["large"]["value"].tolong())
    }

    @Test fun refusesDynamicRootsInvalidSyntaxAndNonScalarRequests() {
        for (source in listOf(
            "return require 'layout'",
            "return factory({TextView, text='x'})",
            "if someCondition then return fromElsewhere end; return {TextView}",
            "return {TextView, [1]=TextView, text='x'}",
            "return {TextView, [computeKey()]='x'}",
            "return {TextView, text=}",
            "--" + "x".repeat(128 * 1024),
        )) {
            val result = LayoutEditorSource.inspect(source)
            assertFalse(source.take(100), result["ok"].toboolean())
            assertTrue(result["error"].isstring())
        }
        for (value in listOf(LuaTable(), LuaValue.valueOf(Double.NaN), LuaValue.valueOf(Double.POSITIVE_INFINITY))) {
            assertFalse(LayoutEditorSource.edit("return {TextView}", "root", "text", value)["ok"].toboolean())
        }
    }

    @Test fun recognizesGeneratedScreenContentAndClassDeclarations() {
        val source = """
            local bindClass = luajava.bindClass
            local Content = bindClass 'android.widget.LinearLayout'
            local Caption = bindClass("android.widget.TextView")
            local Screen = require "app.screen"
            local colors = Screen.colors()
            local showToolbar = true
            return Screen.wrap({
              Content,
              { Caption, text = 'old', textColor = colors.text },
            }, showToolbar); -- preserve
        """.trimIndent().replace("\n", "\r\n")
        val inspected = checked(LayoutEditorSource.inspect(source))
        assertTrue(inspected["wrapped"].toboolean())
        val root = inspected["nodes"]["root"]
        val child = inspected["nodes"]["root/2"]
        assertEquals("Content", root["className"].tojstring())
        assertEquals("android.widget.LinearLayout", root["boundClass"].tojstring())
        assertEquals(7, root["line"].toint())
        assertEquals(20, root["column"].toint())
        assertEquals("Caption", child["className"].tojstring())
        assertEquals("android.widget.TextView", child["boundClass"].tojstring())
        assertEquals(3, child["column"].toint())
        assertEquals(source.replace("text = 'old'", "text = 'new'"),
            edit(source, "root/2", "text", LuaValue.valueOf("new")))
        assertEquals(source.substring(source.indexOf("{\r\n"), source.indexOf("}, showToolbar") + 1),
            text(checked(LayoutEditorSource.copyNode(source, "root"))["text"]))
        for (flag in listOf("", ", true", ", false")) {
            val concise = "local Screen = require('app.screen'); return Screen.wrap({TextView}$flag)"
            assertTrue(checked(LayoutEditorSource.inspect(concise))["wrapped"].toboolean())
        }
    }

    @Test fun blankAndFormTemplateLayoutsSupportPlainSourceEdits() {
        val assets = sequenceOf(File("src/main/assets"), File("legacy/app/src/main/assets")).first { it.isDirectory }
        for (id in listOf("blank", "form")) {
            val source = File(assets, "templates/$id/files/res/layout/main.lua.tpl").readText()
            val inspected = checked(LayoutEditorSource.inspect(source))
            val content = "root/2"
            assertTrue(id, inspected["wrapped"].isnil())
            assertTrue(id, inspected["nodes"][content]["canEditChildren"].toboolean())
            val updated = edit(source, content, "padding", LuaValue.valueOf("24dp"))
            assertEquals(id, "24dp", nodes(updated)[content]["fields"]["padding"]["value"].tojstring())
        }
    }

    @Test fun editsLiteralLocalTableReturnedUnchanged() {
        val simple = "local layout = {TextView, text='old'}; return layout"
        assertEquals(simple.replace("'old'", "'new'"), edit(simple, "root", "text", LuaValue.valueOf("new")))

        val source = """
            local bind = luajava.bindClass
            local Container = bind 'android.widget.LinearLayout'
            local Caption = luajava.bindClass("android.widget.TextView")
            local page = ({
              Container;
              { Caption, text = 'old', textColor = error('must not evaluate') };
            }); -- retain
            return (page);
        """.trimIndent().replace("\n", "\r\n")
        val inspected = checked(LayoutEditorSource.inspect(source))
        val root = inspected["nodes"]["root"]
        val child = inspected["nodes"]["root/2"]
        assertTrue(inspected["wrapped"].isnil())
        assertEquals("android.widget.LinearLayout", root["boundClass"].tojstring())
        assertEquals("android.widget.TextView", child["boundClass"].tojstring())
        assertEquals(4, root["line"].toint())
        assertEquals(6, child["line"].toint())
        assertFalse(child["fields"]["textColor"]["editable"].toboolean())
        assertEquals(source.replace("text = 'old'", "text = 'new'"), edit(source, "root/2", "text", LuaValue.valueOf("new")))
    }

    @Test fun rejectsLocalTablesWithWritesAliasingOrUnprovenReturns() {
        for (source in listOf(
            "local layout = {TextView}; layout = {TextView}; return layout",
            "local layout = {TextView}; layout.text = 'changed'; return layout",
            "local layout = {TextView}; mutate(layout); return layout",
            "local layout = {TextView}; local alias = layout; alias[1] = Button; return layout",
            "local layout = {TextView}; local layout = {Button}; return layout",
            "local layout = {TextView}; if ready then return layout end; return layout",
            "local layout = {TextView}; return layout, other",
            "local layout = {TextView}; return other",
            "local layout = factory({TextView}); return layout",
            "local Title = luajava.bindClass 'android.widget.TextView'; Title = Button; local layout = {Title}; return layout",
        )) {
            assertFalse(source, LayoutEditorSource.inspect(source)["ok"].toboolean())
        }
    }

    @Test fun rejectsLookalikeWrappersAndUnprovenClassBindings() {
        for (source in listOf(
            "return Screen.wrap({TextView})",
            "local Screen = require 'other.screen'; return Screen.wrap({TextView})",
            "local Screen = require 'app.screen'; return Other.wrap({TextView})",
            "local Screen = require 'app.screen'; Screen = other; return Screen.wrap({TextView})",
            "local Screen = require 'app.screen'; Screen.wrap = other; return Screen.wrap({TextView})",
            "local Screen = require 'app.screen'; local Screen = other; return Screen.wrap({TextView})",
            "local require = other; local Screen = require 'app.screen'; return Screen.wrap({TextView})",
            "local Screen = require 'app.screen'; return Screen.wrap({TextView}, showToolbar)",
            "local Screen = require 'app.screen'; return Screen.wrap({TextView}), other",
        )) {
            assertFalse(source, LayoutEditorSource.inspect(source)["ok"].toboolean())
        }
        val prefix = "local bindClass = luajava.bindClass; local Title = bindClass 'android.widget.TextView'; "
        val direct = checked(LayoutEditorSource.inspect(prefix + "return {Title}"))
        assertTrue(direct["wrapped"].isnil())
        assertEquals("android.widget.TextView", direct["nodes"]["root"]["boundClass"].tojstring())
        assertTrue(nodes(prefix + "Title = Other; return {Title}")["root"]["boundClass"].isnil())
        assertTrue(nodes(prefix + "local Title = nil; return {Title}")["root"]["boundClass"].isnil())
        assertTrue(nodes("local Title = bindClass 'android.widget.TextView'; return {Title}")["root"]["boundClass"].isnil())
        assertFalse(LayoutEditorSource.inspect("local luajava = other; return {luajava.bindClass('android.widget.TextView')}")["ok"].toboolean())
        val unrelated = "local data = " + "{".repeat(51) + "true" + "}".repeat(51) + "; return {TextView}"
        assertEquals("TextView", nodes(unrelated)["root"]["className"].tojstring())
    }

    @Test fun structureEditsPreserveMixedSeparatorsRawExpressionsAndLineEndings() {
        val source = "return {\r\n\tLinearLayout;\r\n\t{TextView, text=label()},\r\n\torientation = 'vertical';\r\n" +
            "\t({Button, -- keep with this node\r\n\t\ttext = format('B')});\r\n} -- layout"
        val first = "{TextView, text=label()}"
        val second = "({Button, -- keep with this node\r\n\t\ttext = format('B')})"
        assertEquals(second, text(checked(LayoutEditorSource.copyNode(source, "root/3"))["text"]))

        val moved = checked(LayoutEditorSource.moveChild(source, "root/3", -1))
        assertEquals("root/2", moved["path"].tojstring())
        val movedText = text(moved["text"])
        assertEquals("return {\r\n\tLinearLayout;\r\n\t$second,\r\n\torientation = 'vertical';\r\n\t$first;\r\n} -- layout", movedText)
        val reversed = checked(LayoutEditorSource.moveChild(movedText, "root/2", 1))
        assertEquals("root/3", reversed["path"].tojstring())
        assertEquals(source, text(reversed["text"]))

        val removed = checked(LayoutEditorSource.removeChild(movedText, "root/2"))
        assertEquals("root", removed["path"].tojstring())
        assertEquals(movedText.replace("\t$second,\r\n", ""), text(removed["text"]))
        val inline = "return {LinearLayout, {TextView}, {Button}}"
        assertEquals("return {LinearLayout, {Button}}", text(checked(LayoutEditorSource.removeChild(inline, "root/2"))["text"]))
        assertEquals("return {LinearLayout, {TextView}}", text(checked(LayoutEditorSource.removeChild(inline, "root/3"))["text"]))
    }

    @Test fun insertsOnlyTheInlineClassAndWrapDimensionsAndInspectsItsBinding() {
        val source = "import 'android.widget.LinearLayout'\r\nreturn {\r\n  LinearLayout;\r\n  orientation = 'vertical'\r\n}"
        val className = "android.widget.TextView"
        val classCall = "luajava.bindClass(\"$className\")"
        val snippet = "{$classCall, layout_width = \"wrap\", layout_height = \"wrap\"}"
        assertTrue(nodes(source)["root"]["canEditChildren"].toboolean())
        assertTrue(nodes(source)["root"]["canInsert"].toboolean())
        val inserted = checked(LayoutEditorSource.insertChild(source, "root", className))
        assertEquals("root/2", inserted["path"].tojstring())
        val updated = text(inserted["text"])
        assertEquals(source.replace("'vertical'\r\n", "'vertical';\r\n  $snippet\r\n"), updated)
        val child = nodes(updated)["root/2"]
        assertEquals(classCall, child["className"].tojstring())
        assertEquals(className, child["boundClass"].tojstring())
        assertEquals(snippet, text(checked(LayoutEditorSource.copyNode(updated, "root/2"))["text"]))

        val inlineRoot = "return {luajava.bindClass('android.widget.LinearLayout')}"
        val nested = checked(LayoutEditorSource.insertChild(inlineRoot, "root", className))
        assertEquals(inlineRoot.dropLast(1) + ", $snippet}", text(nested["text"]))
        assertEquals(className, nodes(text(nested["text"]))["root/2"]["boundClass"].tojstring())
    }

    @Test fun structuralEditsRefuseUnknownSlotsAndAmbiguousComments() {
        val className = "android.widget.Button"
        for (source in listOf(
            "return {LinearLayout, {TextView}, [4]={Button}}",
            "return {LinearLayout, {TextView}, nil, {Button}}",
            "return {LinearLayout, {TextView}, require 'next'}",
            "return {LinearLayout, {TextView}, {Button, [computedKey()] = true}}",
        )) {
            val root = nodes(source)["root"]
            assertTrue(root["canEditChildren"].raweq(LuaValue.FALSE))
            assertTrue(root["canInsert"].raweq(LuaValue.FALSE))
            assertFalse(source, LayoutEditorSource.insertChild(source, "root", className)["ok"].toboolean())
            assertFalse(source, LayoutEditorSource.removeChild(source, "root/2")["ok"].toboolean())
            assertFalse(source, LayoutEditorSource.moveChild(source, "root/2", 1)["ok"].toboolean())
        }
        val comment = "return {LinearLayout, {TextView},\n -- an unattached note\n {Button}}"
        assertTrue(nodes(comment)["root"]["canEditChildren"].raweq(LuaValue.FALSE))
        assertTrue(nodes(comment)["root"]["canInsert"].raweq(LuaValue.FALSE))
        assertFalse(LayoutEditorSource.removeChild(comment, "root/2")["ok"].toboolean())
        assertFalse(LayoutEditorSource.moveChild(comment, "root/3", -1)["ok"].toboolean())
        val trailing = "return {LinearLayout,\n -- trailing note\n}"
        assertTrue(nodes(trailing)["root"]["canEditChildren"].raweq(LuaValue.TRUE))
        assertTrue(nodes(trailing)["root"]["canInsert"].raweq(LuaValue.FALSE))
        assertFalse(LayoutEditorSource.insertChild(trailing, "root", className)["ok"].toboolean())
        assertFalse(LayoutEditorSource.moveChild(comment, "root/2", 2)["ok"].toboolean())
        assertFalse(LayoutEditorSource.removeChild(comment, "root")["ok"].toboolean())
        assertFalse(LayoutEditorSource.insertChild(comment, "root", "Button")["ok"].toboolean())
    }

    @Test fun exposesOnlyUnambiguousInlinePagerPages() {
        val plain = "return {ViewPager, pages={{TextView, text='A'}, {LinearLayout, {Button}}}}"
        val pages = nodes(plain)
        assertEquals("TextView", pages["root/pages/1"]["className"].tojstring())
        assertEquals("Button", pages["root/pages/2/2"]["className"].tojstring())
        assertTrue(pages["root/2"].isnil())
        assertEquals(plain.replace("text='A'", "text='B'"), edit(plain, "root/pages/1", "text", LuaValue.valueOf("B")))
        assertFalse(LayoutEditorSource.removeChild(plain, "root/pages/1")["ok"].toboolean())

        val titled = "return {ViewPager, pagesWithTitle={{{TextView, text='A'}}, {'Title'}}}"
        assertEquals("TextView", nodes(titled)["root/pagesWithTitle/1/1"]["className"].tojstring())
        assertEquals("{TextView, text='A'}", text(checked(LayoutEditorSource.copyNode(titled, "root/pagesWithTitle/1/1"))["text"]))
        for (source in listOf(
            "return {ViewPager, pages={{TextView}, factory()}}",
            "return {ViewPager, pages={[1]={TextView}}}",
            "return {ViewPager, pages={{TextView}}, pages={{Button}}}",
            "return {ViewPager, pages={{TextView}}, adapter=existingAdapter}",
            "return {ViewPager, pages={{TextView}}, pagesWithTitle={{{Button}}, {'Other'}}}",
        )) assertTrue(source, nodes(source)["root/pages/1"].isnil())
    }

    @Test fun doesNotGuessChildSlotsWhenUnicodeTokenizationCanDiffer() {
        for (key in listOf("注\u3000释", "label注")) {
            val source = "return { LinearLayout, $key = nil, {TextView, text='A'}, {TextView, text='A'} }"
            val inspection = LayoutEditorSource.inspect(source)
            assertFalse(inspection["ok"].toboolean())
            assertTrue(inspection["error"].tojstring().contains("unsupported character"))
            val edited = LayoutEditorSource.edit(source, "root/3", "text", LuaValue.valueOf("B"))
            assertFalse(edited["ok"].toboolean())
            assertTrue(edited["text"].isnil())
        }
    }

    @Test fun realKotlinObjectBridgeDistinguishesNilFalseAndEmptyString() {
        val globals = JsePlatform.standardGlobals()
        val original = "-- 注释 🌱\nreturn { TextView, text = 'old' }"
        globals.set("unicodeLayout", utf8(original))
        globals.set("unicodeValue", utf8("你好 😀"))
        globals.set("unicodeCandidate", utf8(original.replace("'old'", "'你好 😀'")))
        globals.load("""
            local source = luajava.kotlinObject('com.nekolaska.layout.LayoutEditorSource')
            local text = 'return { TextView, text="existing", enabled=true }'
            local unset = source.edit(text, 'root', 'text', nil)
            assert(unset.ok, unset.error)
            local off = source.edit(unset.text, 'root', 'enabled', false)
            assert(off.ok, off.error)
            local fields = source.inspect(off.text).nodes.root.fields
            assert(fields.text.editable and fields.text.kind == 'nil' and fields.text.value == nil)
            assert(fields.enabled.editable and fields.enabled.kind == 'boolean' and fields.enabled.value == false)
            local empty = source.edit(off.text, 'root', 'text', '')
            assert(empty.ok, empty.error)
            local field = source.inspect(empty.text).nodes.root.fields.text
            assert(field.editable and field.kind == 'string' and field.value == '')
            local updated = source.edit(unicodeLayout, 'root', 'text', unicodeValue)
            assert(updated.ok and updated.text == unicodeCandidate, updated.error)
            local inserted = source.insertChild('return {LinearLayout, {TextView}}', 'root', 'android.widget.Button')
            assert(inserted.ok and inserted.path == 'root/3', inserted.error)
            local moved = source.moveChild(inserted.text, inserted.path, -1)
            assert(moved.ok and moved.path == 'root/2', moved.error)
            assert(source.inspect(moved.text).nodes[moved.path].boundClass == 'android.widget.Button')
            assert(source.copyNode(moved.text, moved.path).text:find('luajava.bindClass', 1, true))
            local removed = source.removeChild(moved.text, moved.path)
            assert(removed.ok and removed.path == 'root' and removed.text == 'return {LinearLayout, {TextView}}', removed.error)
        """.trimIndent(), "@layout_editor_bridge").call()
    }
}
