package com.nekolaska.compiler;

import com.nekolaska.config.ProjectLibraries;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileReader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

/** Desktop-only. The SDK is data, never a class loader or a source of program classes. */
public final class PlatformProbe {
    private static final String BOOTSTRAP = "java/lang/invoke/LambdaMetafactory.class";
    private static final String FLIP = "java/cards/Flip.java";
    private static final String SCREEN = "java/demo/Screen.java";
    private static final String WIDE = """
            package demo;
            import android.content.Context;
            import android.media.MediaPlayer;
            import java.util.concurrent.ConcurrentHashMap;
            public class Screen {
                public int minimum() { return android.os.Build.VERSION_CODES.O; }
                public String title(Context ctx, ConcurrentHashMap<String,String> data) {
                    return data.getOrDefault("label", ctx.getString(android.R.string.ok));
                }
                public void stop(MediaPlayer player) { player.stop(); }
            }
            """;

    // A signature-only reader input, not an executable JVM class. Never write it to disk.
    private static byte[] signature(byte[] input) {
        var writer = new ClassWriter(0);
        new ClassReader(input).accept(writer, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
        return writer.toByteArray();
    }

    // Some ECJ versions compare NaN constants as unequal even against the original file.
    // Compare their raw payloads separately and leave all other fields subject to ECJ.
    private static byte[] normalizeNaN(byte[] input, Map<String,Long> bits) {
        var writer = new ClassWriter(0);
        new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override public FieldVisitor visitField(int access, String name, String desc, String generic, Object value) {
                if (value instanceof Float f && f.isNaN()) {
                    bits.put(name + desc, (long) Float.floatToRawIntBits(f));
                    value = 0f;
                } else if (value instanceof Double d && d.isNaN()) {
                    bits.put(name + desc, Double.doubleToRawLongBits(d));
                    value = 0d;
                }
                return super.visitField(access, name, desc, generic, value);
            }
        }, 0);
        return writer.toByteArray();
    }

    private static final class Sdk implements JavaPlatformTypes.Source {
        private final ZipFile jar;
        private final boolean strip;
        private final Set<String> packages = new HashSet<>();
        private final Set<String> keys = new HashSet<>();
        private final Map<String,byte[]> cache = new LinkedHashMap<>(128, .75f, true);
        private final byte[] bootstrap;
        private int retained, reads, hits, inflated;

        Sdk(ZipFile jar, boolean strip, boolean supplement) throws IOException {
            this.jar = jar;
            this.strip = strip;
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class")) continue;
                if (!keys.add(name) || entry.getSize() <= 0 || entry.getSize() > 1 << 20)
                    throw new IOException("Unexpected SDK entry " + name);
                JavaPlatformTypes.addPackages(packages, name);
            }
            if (!keys.contains("java/lang/Object.class")) throw new IOException("Missing java.lang.Object");
            bootstrap = supplement && !keys.contains(BOOTSTRAP) ? compilerSymbol() : null;
        }

        private static byte[] compilerSymbol() throws IOException {
            try (var zip = new java.util.zip.ZipInputStream(Objects.requireNonNull(
                    PlatformProbe.class.getResourceAsStream("/nelua-platform.zip")))) {
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    if (BOOTSTRAP.equals(entry.getName())) return zip.readAllBytes();
                }
            }
            throw new IOException("Missing private bootstrap symbol");
        }

        public boolean contains(String key) { return keys.contains(key) || bootstrap != null && BOOTSTRAP.equals(key); }
        public boolean isPackage(String path) { return packages.contains(path); }

        private byte[] raw(String key) throws IOException {
            var entry = jar.getEntry(key);
            try (var in = jar.getInputStream(entry)) {
                byte[] bytes = in.readNBytes((int) entry.getSize() + 1);
                if (bytes.length != entry.getSize()) throw new IOException(key);
                return bytes;
            }
        }

        public byte[] read(String key) throws IOException {
            if (BOOTSTRAP.equals(key) && bootstrap != null) return bootstrap;
            if (!keys.contains(key)) return null;
            var value = cache.get(key);
            if (value != null) { hits++; return value; }
            byte[] input = raw(key);
            inflated += input.length;
            reads++;
            value = strip ? signature(input) : input;
            cache.put(key, value);
            retained += value.length;
            var oldest = cache.values().iterator();
            while (retained > 2 * 1024 * 1024) {
                retained -= oldest.next().length;
                oldest.remove();
            }
            return value;
        }
    }

    private static Map<String,byte[]> compile(Sdk sdk, Map<String,byte[]> files, Map<String,byte[]> libs) throws IOException {
        return ProjectJavaCompiler.compile(files, libs, () -> false, sdk);
    }

    private static Map<String,byte[]> cards(Path sample, String variant) throws IOException {
        return Map.of("java/cards/Card.java", Files.readAllBytes(sample.resolve("phone/java/cards/Card.java")),
                FLIP, Files.readAllBytes(sample.resolve(variant.equals("anonymous") ? "phone/" + FLIP
                        : "variants/" + variant + "/Flip.java")));
    }

    private static void compare(Sdk full, Sdk stripped, Map<String,byte[]> files, Map<String,byte[]> libs) throws IOException {
        var expected = compile(full, files, libs);
        var actual = compile(stripped, files, libs);
        assertEquals(expected.keySet(), actual.keySet());
        for (String name : expected.keySet()) assertArrayEquals(name, expected.get(name), actual.get(name));
    }

    private static void versions(Sdk full) throws Exception {
        Path xml = Path.of(full.jar.getName()).resolveSibling("data/api-versions.xml");
        if (!Files.isRegularFile(xml)) {
            System.out.println("P1 no API version metadata alongside SDK");
            return;
        }
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var unknown = new TreeSet<>(full.keys);
        int classes = 0, extensions = 0, removed = 0;
        try (var input = Files.newInputStream(xml)) {
            var parser = factory.createXMLStreamReader(input);
            try {
                while (parser.hasNext()) {
                    if (parser.next() != XMLStreamConstants.START_ELEMENT) continue;
                    if (parser.getLocalName().equals("class")) {
                        classes++;
                        unknown.remove(parser.getAttributeValue(null, "name") + ".class");
                    }
                    if (parser.getAttributeValue(null, "sdks") != null) extensions++;
                    if (parser.getAttributeValue(null, "removed") != null) removed++;
                }
            } finally { parser.close(); }
        }
        System.out.printf("P1 API classes=%d matched=%d extensionTags=%d removedTags=%d unknown=%d %s%n",
                classes, full.keys.size() - unknown.size(), extensions, removed, unknown.size(), unknown.stream().limit(8).toList());
    }

    private record Method(String generic, Set<String> exceptions, boolean varargs) {}

    private static Map<String,Method> declarations(byte[] bytes) {
        var type = new ClassNode();
        new ClassReader(bytes).accept(type, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        var methods = new TreeMap<String,Method>();
        for (var m : type.methods) {
            if ((m.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) == 0) continue;
            methods.put(m.name + m.desc, new Method(m.signature, new TreeSet<>(m.exceptions),
                    (m.access & Opcodes.ACC_VARARGS) != 0));
        }
        return methods;
    }

    // Direct declarations only. PlatformLinkageTest checks resolution through inherited members.
    private static void compareDeclarations(Sdk full, Sdk stripped) throws IOException {
        int types = 0, common = 0, indirectOrMissing = 0;
        var generic = new TreeSet<String>();
        var exceptions = new TreeSet<String>();
        var varargs = new TreeSet<String>();
        try (var zip = new java.util.zip.ZipInputStream(Objects.requireNonNull(
                PlatformProbe.class.getResourceAsStream("/nelua-platform.zip")))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                String key = entry.getName();
                if (!key.endsWith(".class") || BOOTSTRAP.equals(key)) continue;
                assertTrue(key, full.keys.contains(key));
                types++;
                var sdk = declarations(full.read(key));
                assertEquals(key, sdk, declarations(stripped.read(key)));
                for (var method : declarations(zip.readAllBytes()).entrySet()) {
                    var actual = sdk.get(method.getKey());
                    if (actual == null) { indirectOrMissing++; continue; }
                    common++;
                    var manual = method.getValue();
                    String id = key.substring(0, key.length() - 6) + "." + method.getKey();
                    if (!Objects.equals(manual.generic, actual.generic)) generic.add(id);
                    if (!manual.exceptions.equals(actual.exceptions)) exceptions.add(id);
                    if (manual.varargs != actual.varargs) varargs.add(id);
                }
            }
        }
        assertTrue(common > 0);
        System.out.printf(Locale.ROOT, "P2 manual vs SDK types=%d directMethods=%d inheritedOrMissing=%d%n",
                types, common, indirectOrMissing);
        System.out.println("P2 Signature differences=" + generic.size() + " " + generic.stream().limit(3).toList());
        System.out.println("P2 Exceptions differences=" + exceptions.size() + " " + exceptions.stream().limit(3).toList());
        System.out.println("P2 varargs differences=" + varargs.size() + " " + varargs.stream().limit(3).toList());
    }

    private static void verify(ZipFile jar, Path sample, Path libs) throws Exception {
        var plain = new Sdk(jar, false, false);
        if (!plain.contains(BOOTSTRAP)) {
            var failure = assertThrows(ProjectJavaCompiler.Failure.class,
                    () -> compile(plain, cards(sample, "lambda"), Map.of()));
            assertTrue(failure.getMessage(), failure.getMessage().contains("LambdaMetafactory"));
            System.out.println("P1 plain SDK: " + failure.getMessage());
        }
        var full = new Sdk(jar, false, true);
        var stripped = new Sdk(jar, true, true);
        versions(full);
        var digest = MessageDigest.getInstance("SHA-256");
        long input = 0, output = 0, compressed = 0, originalCompressed = 0;
        try (var sink = new ZipOutputStream(OutputStream.nullOutputStream())) {
            for (String key : new TreeSet<>(full.keys)) {
                byte[] raw = full.read(key), stub = stripped.read(key);
                // Sorted, length-delimited class files; no ZIP timestamps or compiler supplement.
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(stub.length).array());
                digest.update(stub);
                var type = new ClassFileReader(raw, key.toCharArray());
                assertEquals(key, new String(type.getName()) + ".class");
                if (type.hasStructuralChanges(stub, false, false)) {
                    assertTrue(key, type.hasStructuralChanges(raw, false, false));
                    var before = new TreeMap<String,Long>();
                    var after = new TreeMap<String,Long>();
                    var normalized = new ClassFileReader(normalizeNaN(raw, before), key.toCharArray());
                    assertFalse(key, normalized.hasStructuralChanges(normalizeNaN(stub, after), false, false));
                    assertFalse(key, before.isEmpty());
                    assertEquals(key, before, after);
                    System.out.println("P1 NaN self-difference " + key + " " + before);
                }
                input += raw.length;
                output += stub.length;
                originalCompressed += jar.getEntry(key).getCompressedSize();
                var entry = new ZipEntry(key);
                sink.putNextEntry(entry);
                sink.write(stub);
                sink.closeEntry();
                compressed += entry.getCompressedSize();
            }
        }
        System.out.printf("P1 structure=%d raw=%d stripped=%d compressed=%d/%d%n",
                full.keys.size(), input, output, originalCompressed, compressed);
        for (Sdk sdk : List.of(full, stripped)) {
            assertTrue(sdk.retained <= 2 * 1024 * 1024);
            assertTrue(sdk.cache.size() < sdk.keys.size());
            int previousReads = sdk.reads;
            String evicted = new TreeSet<>(sdk.keys).first();
            assertNotNull(sdk.read(evicted));
            assertEquals(previousReads + 1, sdk.reads);
        }
        System.out.println("P2 signatures SHA-256=" + HexFormat.of().formatHex(digest.digest()));
        compareDeclarations(full, stripped);
        for (String variant : List.of("anonymous", "lambda", "reference", "default"))
            compare(full, stripped, cards(sample, variant), Map.of());
        var wide = Map.of(SCREEN, WIDE.getBytes(UTF_8));
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(null, wide, Map.of()));
        compare(full, stripped, wide, Map.of());
        for (Sdk sdk : List.of(full, stripped)) {
            for (String type : List.of("java.awt.Frame", "org.junit.Test", "androidx.core.view.ViewCompat",
                    "java.lang.invoke.LambdaMetafactory")) {
                var bad = Map.of(SCREEN, ("package demo;\nimport " + type + ";\npublic class Screen {}").getBytes(UTF_8));
                var failure = assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(sdk, bad, Map.of()));
                assertEquals(2, failure.line());
                assertEquals(8, failure.column());
            }
            assertThrows(CancellationException.class, () -> ProjectJavaCompiler.compile(wide, Map.of(), () -> true, sdk));
            assertTrue(compile(sdk, wide, Map.of()).containsKey("Ldemo/Screen;"));
            // org.json is rejected earlier by the reserved-package guard. This type reaches the SDK index.
            var shadow = Map.of("java/org/apache/http/params/HttpParams.java",
                    "package org.apache.http.params; public interface HttpParams {}".getBytes(UTF_8));
            assertTrue(compile(null, shadow, Map.of()).containsKey("Lorg/apache/http/params/HttpParams;"));
            var clash = assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(sdk, shadow, Map.of()));
            assertTrue(clash.getMessage(), clash.getMessage().contains("冲突"));
        }
        if (libs != null) {
            var archives = new TreeMap<String,byte[]>();
            for (String file : List.of("commons-csv-1.10.0.jar", "circleimageview-3.1.0.aar"))
                archives.put("libs/" + file, Files.readAllBytes(libs.resolve(file)));
            var dependencies = ProjectLibraries.read(archives, () -> false).classes();
            var files = new TreeMap<>(cards(sample, "reference"));
            files.put("java/cards/Deck.java", Files.readAllBytes(sample.resolve("deck/java/cards/Deck.java")));
            // The Android linker is outside this ECJ-only comparison.
            files.put("java/org/example/luaflip/R.java", ("package org.example.luaflip; public final class R {"
                    + " public static final class raw {public static final int cards = 0x7f010001;} }").getBytes(UTF_8));
            compare(full, stripped, files, dependencies);
            assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(full, files, Map.of()));
        }
        assertThrows(ProjectJavaCompiler.Failure.class, () -> compile(null, wide, Map.of()));
        System.out.println("P1 PASS: four listeners, wider API, isolation, eviction, collision, cancellation; deck=" + (libs != null));
    }

    private static long used() { return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory(); }

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        Path sdk = Path.of(args[1]), sample = Path.of(args[2]);
        if (mode.equals("Verify")) {
            try (var jar = new ZipFile(sdk.toFile())) { verify(jar, sample, args.length == 4 ? Path.of(args[3]) : null); }
            return;
        }
        var files = cards(sample, "lambda");
        var edited = new TreeMap<>(files);
        edited.put(FLIP, new String(files.get(FLIP), UTF_8).replace("view -> card.flip(view)",
                "view -> { if (view != null) card.flip(view); }").getBytes(UTF_8));
        long before = used(), start = System.nanoTime();
        try (var jar = mode.equals("Baseline") ? null : new ZipFile(sdk.toFile())) {
            Sdk source = jar == null ? null : new Sdk(jar, mode.equals("Signatures"), true);
            var cold = compile(source, files, Map.of());
            long elapsed = System.nanoTime() - start, coldHeap = used() - before;
            long[] times = new long[9];
            for (int i = 0; i < times.length; i++) {
                long t = System.nanoTime();
                var next = compile(source, i % 2 == 0 ? edited : files, Map.of());
                times[i] = System.nanoTime() - t;
                assertEquals(i % 2 != 0, Arrays.equals(cold.get("Lcards/Flip;"), next.get("Lcards/Flip;")));
            }
            Arrays.sort(times);
            System.out.printf(Locale.ROOT, "P1 %s coldMs=%.2f editMedianMs=%.2f coldHeapDelta=%d%n",
                    mode, elapsed / 1e6, times[4] / 1e6, coldHeap);
            if (source != null) System.out.printf("P1 %s classes=%d packages=%d reads=%d hits=%d inflated=%d cached=%d%n",
                    mode, source.keys.size(), source.packages.size(), source.reads, source.hits, source.inflated, source.retained);
        }
    }
}
