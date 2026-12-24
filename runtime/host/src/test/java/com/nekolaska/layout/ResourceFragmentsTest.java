package com.nekolaska.layout;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ResourceFragmentsTest {
    private static byte[] json(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    @Test public void namedTablesMergeByTypeQualifierAndKeyWithoutChangingTheArchiveFormat() throws Exception {
        var entries = new LinkedHashMap<String,byte[]>();
        entries.put("res/values/strings.json", json("{\"title\":\"Title\"}"));
        entries.put("res/values/strings.chat.json", json("{\"send\":\"Send\"}"));
        entries.put("res/values-zh-night/strings.chat.json", json("{\"send\":\"发送\"}"));
        entries.put("res/values/colors.chat.json", json("{\"ink\":\"#123456\"}"));
        entries.put("res/values/themes.json", json("{\"color.primary\":\"@color/ink\"}"));
        entries.put("res/values/styles.chat.json", json("{\"Send.textColor\":\"?color/primary\"}"));
        entries.put("res/values/styles.json", json("{\"Send.bold\":\"true\"}"));
        var first = ResourceArchive.pack(entries, Set.of());
        var reverse = new TreeMap<String,byte[]>(Comparator.reverseOrder());
        reverse.putAll(entries);
        assertArrayEquals(first.bytes, ResourceArchive.pack(reverse, Set.of()).bytes);
        var catalog = ResourceArchive.read(new ByteArrayInputStream(first.bytes));
        assertEquals(4, catalog.fragmentCount());
        assertEquals("res/values/strings.chat.json", catalog.defaultSource("@string/send"));
        assertEquals("发送", catalog.resolve("@string/send", "zh-CN", true));
        assertEquals("Send", catalog.resolve("@string/send", "zh-CN", false));
        assertEquals("#123456", catalog.resolve("?color/primary", "", false));
        assertEquals(Map.of("textColor", "?color/primary", "bold", true), catalog.style("@style/Send", "", false));
    }

    @Test public void conflictsAlwaysIdentifyBothFilesIncludingSameValueAndStyleProperty() {
        for (String type : List.of("strings", "styles")) {
            byte[] value = json(type.equals("strings") ? "{\"title\":\"Title\"}" : "{\"Title.bold\":\"true\"}");
            String base = "res/values/" + type + ".json";
            String shard = "res/values/" + type + ".cards.json";
            var files = new LinkedHashMap<String,byte[]>();
            files.put(shard, value);
            files.put(base, value);
            var failure = assertThrows(IllegalArgumentException.class, () -> ResourceCatalog.parse(files));
            assertTrue(failure.getMessage(), failure.getMessage().startsWith(shard + "："));
            assertTrue(failure.getMessage().contains(base));
        }
    }

    @Test public void noNestedPathsUnboundedNamesOrForeignExtensions() {
        for (String path : List.of("strings..json", "strings.cards.xml", "strings.cards.dev.json",
                "strings.Cards.json", "strings.a/b.json", "strings.夹.json", "strings." + "a".repeat(33) + ".json"))
            assertFalse(ResourceCatalog.accepts("res/values/" + path));
        assertTrue(ResourceCatalog.accepts("res/values-es-ES-night/dimens.chat_ui-2.json"));
        assertThrows(IllegalArgumentException.class, () -> ResourceCatalog.parse(
                Map.of("res/values-night/strings.cards.json", json("{\"x\":\"y\"}"))));
    }
}
