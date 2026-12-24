package com.nekolaska.compiler;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeNotNull;
import static org.objectweb.asm.Opcodes.*;

/** Check the erased ABI actually referenced by phone-generated DEX, including inherited APIs. */
public class PlatformLinkageTest {
    private final Map<String, ClassNode> cache = new HashMap<>();
    private final List<String> errors = new ArrayList<>();

    @Test public void declarationsLinkAgainstSdk() throws IOException {
        String path = System.getProperty("neluaCheckAndroid");
        assumeNotNull(path);
        try (var sdk = new ZipFile(path);
             var entries = new ZipInputStream(Objects.requireNonNull(
                     getClass().getResourceAsStream("/nelua-platform.zip")))) {
            while (entries.getNextEntry() != null) {
                ClassNode stub = read(entries);
                // Compiler-only bootstrap symbol, not an Android API. No user-visible members.
                if (stub.name.equals("java/lang/invoke/LambdaMetafactory")) {
                    assertEquals(0, stub.access & ACC_PUBLIC);
                    assertTrue(stub.fields.isEmpty());
                    assertTrue(stub.methods.stream().allMatch(m -> m.name.equals("<init>") && (m.access & ACC_PRIVATE) != 0));
                    continue;
                }
                var hierarchy = new LinkedHashMap<String, ClassNode>();
                collect(sdk, stub.name, hierarchy);
                var actual = hierarchy.get(stub.name);
                if (((actual.access ^ stub.access) & ACC_INTERFACE) != 0 ||
                        (actual.access & ACC_PUBLIC) == 0 ||
                        (actual.access & ~stub.access & (ACC_FINAL | ACC_ABSTRACT)) != 0)
                    errors.add(stub.name + " class modifiers");
                if (stub.superName != null && !hierarchy.containsKey(stub.superName))
                    errors.add(stub.name + " extends " + stub.superName);
                for (String parent : stub.interfaces)
                    if (!hierarchy.containsKey(parent)) errors.add(stub.name + " implements " + parent);
                for (var m : stub.methods) {
                    if ((m.access & (ACC_PUBLIC | ACC_PROTECTED)) == 0) continue;
                    boolean found = hierarchy.values().stream()
                            .filter(c -> c == actual || !m.name.equals("<init>"))
                            .flatMap(c -> c.methods.stream()).anyMatch(a -> a.name.equals(m.name)
                                    && a.desc.equals(m.desc) && matches(m.access, a.access));
                    if (!found) errors.add(stub.name + "." + m.name + m.desc);
                }
                for (var f : stub.fields) {
                    if ((f.access & (ACC_PUBLIC | ACC_PROTECTED)) == 0) continue;
                    boolean found = hierarchy.values().stream().flatMap(c -> c.fields.stream())
                            .anyMatch(a -> a.name.equals(f.name) && a.desc.equals(f.desc)
                                    && matches(f.access, a.access) && Objects.equals(a.value, f.value));
                    if (!found) errors.add(stub.name + "." + f.name + " " + f.desc);
                }
            }
        }
        assertTrue(String.join("\n", errors), errors.isEmpty());
        assertTrue(cache.containsKey("android/view/View"));
    }

    private static boolean matches(int stub, int actual) {
        int allowed = (stub & ACC_PUBLIC) != 0 ? ACC_PUBLIC : ACC_PUBLIC | ACC_PROTECTED;
        return (actual & allowed) != 0 && ((stub ^ actual) & ACC_STATIC) == 0;
    }

    private void collect(ZipFile sdk, String name, Map<String, ClassNode> result) throws IOException {
        if (name == null || result.containsKey(name)) return;
        var node = cache.get(name);
        if (node == null) {
            var entry = sdk.getEntry(name + ".class");
            assertNotNull(name, entry);
            try (var stream = sdk.getInputStream(entry)) { node = read(stream); }
            cache.put(name, node);
        }
        result.put(name, node);
        collect(sdk, node.superName, result);
        for (var parent : node.interfaces) collect(sdk, parent, result);
    }

    private static ClassNode read(InputStream input) throws IOException {
        var type = new ClassNode();
        new ClassReader(input).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return type;
    }
}
