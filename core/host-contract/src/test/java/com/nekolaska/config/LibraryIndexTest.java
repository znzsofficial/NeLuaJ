package com.nekolaska.config;

import org.junit.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.*;

public class LibraryIndexTest {
    private static final String ROOT = "vendor.api.IndexFixture";
    private static final String HIDDEN = "vendor.api.Hidden";

    @Test public void resolvesPublicHierarchyAndSuppressesErasedBridgesWithoutLoading() throws IOException {
        String listener = ROOT + "$Listener", child = ROOT + "$StringListener";
        String receiver = ROOT + "$Receiver", base = ROOT + "$InternalBase", parent = ROOT + "$Abstract";
        var index = LibraryIndex.read(Map.of(ROOT, bytes(ROOT), receiver, bytes(receiver), base, bytes(base),
                child, bytes(child), listener, bytes(listener), parent, bytes(parent)));
        assertFalse(index.types().containsKey(base));
        assertTrue(index.members(base).isEmpty());
        assertEquals("java.lang.Object", index.externalSuperclass(receiver));
        assertNull(index.externalSuperclass(listener));
        assertNull(index.externalSuperclass(base));
        assertEquals(Set.of(base, child, listener, parent, "java.lang.Object"), Set.copyOf(index.supertypes(receiver)));
        assertEquals(List.of("java.lang.Object", "java.lang.Runnable"), index.supertypes(ROOT));
        assertTrue(index.types().get(child).isInterface());
        assertFalse(index.types().get(receiver).isInterface());
        var sam = index.members(child).stream().filter(LibraryIndex.Member::isAbstract).toList();
        assertEquals(1, sam.size());
        assertEquals(List.of("java.lang.String"), sam.get(0).parameters());
        assertTrue(index.members(listener).stream().anyMatch(m -> m.name().equals("reset")));
        var all = index.members(receiver);
        assertTrue(all.stream().noneMatch(m -> m.isAbstract() || m.name().equals("reset")));
        assertTrue(all.stream().anyMatch(m -> m.name().equals("OK") && m.isStatic()));
        assertTrue(all.stream().anyMatch(m -> m.name().equals("enabled")));
        assertTrue(all.stream().anyMatch(m -> m.name().equals("label")));
        assertEquals(1, all.stream().filter(m -> m.name().equals("notifyResult")).count());
        var sizes = all.stream().filter(m -> m.name().equals("size")).map(LibraryIndex.Member::parameters).toList();
        assertEquals(3, sizes.size());
        assertEquals(Set.of(List.of(), List.of("int"), List.of("boolean")), Set.copyOf(sizes));
        assertEquals(1, all.stream().filter(m -> m.name().equals("<init>")).count());
        assertEquals(List.of("long"), all.stream().filter(m -> m.name().equals("count")).map(LibraryIndex.Member::type).toList());
        assertTrue(index.members(receiver, all.size() - 1).isEmpty());
        assertEquals(all, index.members(receiver, all.size()));
        assertThrows(UnsupportedOperationException.class, all::clear);
    }

    @Test public void abstractTypesExposeMethodsButCannotBeInstantiated() throws IOException {
        String name = ROOT + "$Abstract";
        var index = LibraryIndex.read(Map.of(ROOT, bytes(ROOT), name, bytes(name)));
        var members = index.types().get(name).members();
        assertTrue(members.stream().anyMatch(m -> m.name().equals("label")));
        assertFalse(members.stream().anyMatch(m -> m.name().equals("<init>")));
    }

    private static byte[] bytes(String name) throws IOException {
        try (var stream = LibraryIndexTest.class.getResourceAsStream("/" + name.replace('.', '/') + ".class")) {
            assertNotNull(name, stream);
            return stream.readAllBytes();
        }
    }

    @Test public void exposesOnlyPublicTypesAndMembersWithErasedSignatures() throws IOException {
        String child = ROOT + "$Visible", hidden = ROOT + "$PrivateChild";
        byte[] main = bytes(ROOT);
        var index = LibraryIndex.read(Map.of(ROOT, main, child, bytes(child), hidden, bytes(hidden), HIDDEN, bytes(HIDDEN)));
        Arrays.fill(main, (byte)0);
        assertEquals(Set.of(ROOT, child), index.types().keySet());
        assertEquals(Set.of(ROOT, child, hidden, HIDDEN), index.names());
        var type = index.types().get(ROOT);
        assertEquals("java.lang.Object", type.parent());
        assertEquals(List.of("java.lang.Runnable"), type.interfaces());
        assertTrue(type.members().contains(new LibraryIndex.Member("LABEL", "java.lang.String", List.of(),
                false, true, true, false)));
        assertTrue(type.members().contains(new LibraryIndex.Member("id", "long", List.of(),
                false, false, false, false)));
        assertTrue(type.members().contains(new LibraryIndex.Member("read", "int[][]", List.of("java.lang.String[]"),
                true, true, false, true)));
        assertTrue(type.members().contains(new LibraryIndex.Member("items", "vendor.api.Missing[]",
                List.of("boolean", "double"), true, false, false, false)));
        assertEquals(2, type.members().stream().filter(m -> m.name().equals("<init>") && m.type().equals(ROOT)).count());
        assertTrue(type.members().stream().noneMatch(m -> m.name().equals("invisible") || m.name().equals("hidden")));
        assertThrows(UnsupportedOperationException.class, type.members()::clear);
        assertThrows(UnsupportedOperationException.class, index.types()::clear);
        assertThrows(UnsupportedOperationException.class, index.byClass().get(ROOT)::clear);
    }

    @Test public void missingUsesRealDescriptorsIncludingCallsInNonPublicClasses() throws IOException {
        var index = LibraryIndex.read(Map.of(HIDDEN, bytes(HIDDEN), ROOT, bytes(ROOT)));
        assertFalse(index.references().contains("strings.AreNotTypes"));
        assertTrue(index.references().contains("vendor.api.InSignatureOnly"));
        assertEquals(HIDDEN, index.referencedBy("vendor.api.External"));
        assertEquals(ROOT, index.referencedBy("vendor.api.Missing"));
        assertNull(index.referencedBy("absent"));
        assertEquals(Set.of("vendor.api.External", "vendor.api.InSignatureOnly", "vendor.api.Missing"),
                index.missing(name -> name.startsWith("java.") || name.startsWith(ROOT + "$")));
        assertTrue(index.missing(ignored -> true).isEmpty());
    }

    @Test public void malformedBytesAndInterruptedReadsDoNotReturnPartialData() throws IOException {
        byte[] data = bytes(ROOT);
        assertThrows(IOException.class, () -> LibraryIndex.read(Map.of(ROOT, Arrays.copyOf(data, data.length - 1))));
        assertThrows(IOException.class, () -> LibraryIndex.read(Map.of(HIDDEN, data)));
        assertThrows(IOException.class, () -> LibraryIndex.read(Map.of(ROOT, new byte[ProjectLibraries.MAX_CLASS_BYTES + 1])));
        Thread.currentThread().interrupt();
        try { assertThrows(CancellationException.class, () -> LibraryIndex.read(Map.of(ROOT, data))); }
        finally { Thread.interrupted(); }
        assertTrue(LibraryIndex.read(Map.of()).types().isEmpty());
    }
}
