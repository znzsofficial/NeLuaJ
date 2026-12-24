package com.nekolaska.layout;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class AarValuesTest {
    private static final String BASE = "res/values/values.xml";
    private static AarValues library() { return new AarValues("libs/cards.aar"); }
    private static byte[] xml(String body) {
        return ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>" + body + "</resources>")
                .getBytes(StandardCharsets.UTF_8);
    }

    @Test public void supportedLiteralsRoundTripThroughTheNormalResourceReader() throws Exception {
        var aar = library();
        aar.accept(BASE, xml("""
                <!-- no code is loaded -->
                <string name="title">Cards &amp; notes 😀</string>
                <color name="ink">#A53</color>
                <item type="color" name="bg">#1234</item>
                <dimen name="size">16.0sp</dimen>
                <dimen name="gap">12dip</dimen>
                """));
        aar.accept("res/values-zh-rCN-night/strings.xml", xml("<string name='title'>中文</string>"));
        aar.accept("res/values-ru/strings.xml", xml("<string name='title'>Привет</string>"));
        var files = aar.finish();
        assertTrue(files.keySet().stream().allMatch(ResourceCatalog::accepts));
        var archive = ResourceArchive.pack(files, Set.of());
        var resources = ResourceArchive.read(new java.io.ByteArrayInputStream(archive.bytes));
        assertEquals("Cards & notes 😀", resources.resolve("@string/title", "", false));
        assertEquals("中文", resources.resolve("@string/title", "zh-CN", true));
        assertEquals("Привет", resources.resolve("@string/title", "ru", false));
        assertEquals("#AA5533", resources.resolve("@color/ink", "", false));
        assertEquals("#11223344", resources.resolve("@color/bg", "", false));
        assertEquals("16sp", resources.display("@dimen/size", "", false));
        assertEquals("12dp", resources.display("@dimen/gap", "", false));
    }

    @Test public void independentOfInputOrderAndNoOverrides() {
        byte[] first = xml("<string name='z'>1</string>");
        byte[] second = xml("<string name='a'>2</string>");
        String other = "res/values/other.xml";
        var a = library();
        var b = library();
        a.accept(BASE, first);
        a.accept(other, second);
        b.accept(other, second);
        b.accept(BASE, first);
        String path = a.finish().keySet().iterator().next();
        assertArrayEquals(a.finish().get(path), b.finish().get(path));
        var merged = new HashMap<>(a.finish());
        var c = new AarValues("libs/other.aar");
        c.accept(BASE, first);
        merged.putAll(c.finish());
        assertEquals(2, merged.size());
        assertThrows(IllegalArgumentException.class, () -> ResourceCatalog.parse(merged));
        var conflict = assertThrows(IllegalArgumentException.class,
                () -> a.accept("res/values/copy.xml", first));
        assertTrue(conflict.getMessage().contains(BASE));
        assertThrows(IllegalArgumentException.class, a::finish);
    }

    @Test public void rejectsExternalEntitiesDirectivesEncodingAndPartialSuccess() {
        for (String bad : List.of(
                "<!DOCTYPE resources SYSTEM 'urn:untrusted'><resources/>",
                "<!DOCTYPE resources [<!ENTITY example 'ok'>]><resources><string name='a'>&example;</string></resources>",
                "<?xml version='1.0' encoding='UTF-16'?><resources/>",
                "<?xml-stylesheet href='urn:unknown'?><resources/>",
                "<resources><string name='a'>ok</string><string name='b'>",
                "<resources><string name='a'>&invalid;</string></resources>")) {
            var aar = library();
            assertThrows(IllegalArgumentException.class, () -> aar.accept(BASE, bad.getBytes(StandardCharsets.UTF_8)));
            assertThrows(IllegalArgumentException.class, aar::finish);
        }
        assertThrows(IllegalArgumentException.class, () -> library().accept(BASE, new byte[]{(byte) 0xff}));
        assertThrows(IllegalArgumentException.class, () -> library().accept(BASE, new byte[ResourceCatalog.MAX_FILE + 1]));
    }

    @Test public void nativeOnlyEntriesStayOutOfThePortableCatalog() {
        for (String body : List.of(
                "<style name='title'/>", "<string name='title'><b>Hello</b></string>",
                "<string name='a'>%1$s</string>", "<color name='c'>@color/original</color>",
                "<dimen name='gap'>0.5dp</dimen>", "<string name='a'>\\n</string>",
                "<string name='a'>A  B</string>", "<string name='a'>@string/target</string>",
                "<declare-styleable name='Picture'><attr name='size' format='dimension'/></declare-styleable>",
                "<item name='a' type='integer'>1</item>")) {
            var aar = library();
            aar.accept(BASE, xml(body + "<string name='ok' formatted='false'>Hello</string>"));
            aar.accept("res/values-night/other.xml", xml("<string name='other'>No default</string>"));
            var catalog = ResourceCatalog.parse(aar.finish());
            assertEquals("Hello", catalog.resolve("@string/ok", "", false));
            assertEquals(1, catalog.references().size());
        }
        var aar = library();
        for (String path : List.of("res/values-car/values.xml", "res/values-v31/data.xml"))
            aar.accept(path, xml("<string name='title'>Native</string>"));
        assertTrue(aar.finish().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> library().accept(BASE,
                xml("<string name='a'>A</string><item type='string' name='a'>B</item>")));
        for (String path : List.of("res/values/../a.xml", "res/values/strings.json", "res/values/dir/v.xml"))
            assertThrows(path, IllegalArgumentException.class, () -> library().accept(path, xml("")));
    }
}
