package neluaj.build.runtime;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Rebuilds pinned LuaJ++ JARs with explicit App and compiler patch sets. */
public final class RuntimeJarPatch {
    private static final String APP_SHA = "1f9a89b40319f84627074ff0324436cbb19dd2be67014e88858d566c89b9d355";
    private static final String JSE_SHA = "f14aad3eca93a871250276eddbed8565ea6bca91adc77eabe6100947cfca4d75";
    private static final String BUILDER_SHA = "8045621052ffa0ed5bb25ac3fdaafcea612234c7e9cb98f7c8d76da026e9cc8c";
    private static final LocalDateTime ENTRY_TIME = LocalDateTime.of(2000, 1, 1, 0, 0);
    private static final String EDITOR_COMPILER = "com/myopicmobile/textwarrior/common/";
    private static final Map<String, Consumer<ClassNode>> TRY_TRANSFER_PATCHES = Map.of(
            "org/luaj/Lua", RuntimeJarPatch::patchOpcodes,
            "org/luaj/LuaClosure", RuntimeVmPatch::apply,
            "org/luaj/compiler/FuncState", RuntimeCompilerPatch::apply,
            "org/luaj/compiler/LexState", RuntimeCompilerPatch::apply);
    // These classes are used with checked-in sources from legacy/app/src/main/java.
    private static final Map<String, Consumer<ClassNode>> APP_PATCHES = Map.of(
            EDITOR_COMPILER + "FuncState", RuntimeCompilerPatch::apply,
            EDITOR_COMPILER + "LexState", RuntimeCompilerPatch::apply,
            EDITOR_COMPILER + "LuaParser", RuntimeJarPatch::guardEditorHighlighting,
            "org/luaj/Globals", RuntimeGlobalsPatch::apply,
            "org/luaj/LuaTable", RuntimeTablePatch::apply);

    private enum Artifact {
        APP("--app", APP_SHA, "Android runtime"),
        DESKTOP("--compiler", JSE_SHA, "desktop compiler"),
        BUILDER("--overlay", BUILDER_SHA, "Builder overlay");

        final String argument;
        final String baselineHash;
        final String description;

        Artifact(String argument, String baselineHash, String description) {
            this.argument = argument;
            this.baselineHash = baselineHash;
            this.description = description;
        }

        static Artifact parse(String[] args) {
            if (args.length == 3) {
                for (Artifact artifact : values()) {
                    if (artifact.argument.equals(args[0])) return artifact;
                }
            }
            throw new IllegalArgumentException("Usage: RuntimeJarPatch (--app|--compiler|--overlay) <original.jar> <output.jar>");
        }
    }

    private RuntimeJarPatch() {}

    public static void main(String[] args) throws Exception {
        Artifact artifact = Artifact.parse(args);
        Path input = Path.of(args[1]).toRealPath();
        Path output = Path.of(args[2]).toAbsolutePath().normalize();
        if (Files.exists(output) && Files.isSameFile(input, output)) {
            throw new IllegalArgumentException("The patched JAR must have a separate output path");
        }
        byte[] original = Files.readAllBytes(input);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));
        if (!artifact.baselineHash.equals(hash)) {
            throw new IOException("Wrong LuaJ++ baseline for " + artifact.description + ": expected SHA-256 "
                    + artifact.baselineHash + ", found " + hash);
        }
        var patches = new HashMap<>(TRY_TRANSFER_PATCHES);
        if (artifact == Artifact.APP) patches.putAll(APP_PATCHES);

        Files.createDirectories(output.getParent());
        Path temp = Files.createTempFile(output.getParent(), "luajpp-", ".jar.tmp");
        try {
            repack(original, temp, patches, artifact == Artifact.BUILDER);
            try {
                Files.move(temp, output, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temp, output, REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        System.out.println("Patched LuaJ++ " + artifact.description + " (" + patches.size() + " ABI-checked classes): "
                + output.getFileName());
    }

    private static void repack(byte[] original, Path output, Map<String, Consumer<ClassNode>> patches, boolean overlay) throws IOException {
        // Read the exact snapshot whose SHA-256 was checked. Sort entries for reproducible overlays.
        var contents = new TreeMap<String, byte[]>();
        Set<String> applied = new HashSet<>();
        try (var source = new ZipInputStream(new ByteArrayInputStream(original))) {
            for (ZipEntry entry; (entry = source.getNextEntry()) != null; ) {
                String path = entry.getName();
                String name = path.endsWith(".class") ? path.substring(0, path.length() - 6) : "";
                var patch = patches.get(name);
                if (overlay && patch == null) continue;
                byte[] data = source.readAllBytes();
                if (patch != null) {
                    data = transform(name, data, patch);
                    applied.add(name);
                }
                if (contents.putIfAbsent(path, data) != null) throw new IOException("Duplicate JAR entry: " + path);
            }
        }
        if (!applied.equals(patches.keySet())) {
            throw new IOException("Missing LuaJ++ patch targets: " + difference(patches.keySet(), applied));
        }
        try (var sink = new ZipOutputStream(Files.newOutputStream(output))) {
            for (var item : contents.entrySet()) {
                var entry = new ZipEntry(item.getKey());
                entry.setTimeLocal(ENTRY_TIME);
                sink.putNextEntry(entry);
                sink.write(item.getValue());
                sink.closeEntry();
            }
        }
    }

    private static byte[] transform(String name, byte[] original, Consumer<ClassNode> patch) {
        var reader = new ClassReader(original);
        var type = new ClassNode();
        reader.accept(type, 0);
        var abi = Abi.read(type);
        if (!name.equals(type.name)) throw new IllegalStateException("Wrong class in " + name);
        patch.accept(type);
        var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        byte[] patched = writer.toByteArray();
        var verified = new ClassNode();
        new ClassReader(patched).accept(verified, ClassReader.SKIP_CODE);
        abi.verify(verified);
        return patched;
    }

    private static void patchOpcodes(ClassNode type) {
        var setup = type.methods.stream().filter(method -> method.name.equals("<clinit>")).findFirst().orElseThrow();
        var entries = new ArrayList<IntInsnNode>();
        for (AbstractInsnNode node : setup.instructions) {
            if (node instanceof IntInsnNode index && index.operand == 31 && node.getOpcode() == Opcodes.BIPUSH
                    && node.getPrevious().getOpcode() == Opcodes.DUP
                    && node.getNext() instanceof IntInsnNode mode && mode.getOpcode() == Opcodes.BIPUSH && mode.operand == 16
                    && mode.getNext().getOpcode() == Opcodes.IASTORE) {
                entries.add(mode);
            }
        }
        if (entries.size() != 1) throw new IllegalStateException("Expected Lua.luaP_opmodes[OP_RETURN] = 16");
        entries.get(0).operand = 20; // OP_RETURN's C field now carries the transfer kind.
        int constant = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL;
        type.fields.add(new FieldNode(constant, "TCALL_TRANSFER", "I", null, 0x100));
        type.fields.add(new FieldNode(constant, "TRY_BREAK", "I", null, 1));
        type.fields.add(new FieldNode(constant, "TRY_CONTINUE", "I", null, 2));
    }

    private static void guardEditorHighlighting(ClassNode type) {
        var parser = type.methods.stream().filter(method -> method.name.equals("lexer")
                && method.desc.equals("(Ljava/lang/CharSequence;Lorg/luaj/Globals;L"
                    + EDITOR_COMPILER + "Flag;)Z")).findFirst().orElseThrow();
        var failure = parser.tryCatchBlocks.stream()
                .filter(handler -> "java/lang/Exception".equals(handler.type)).toList();
        if (failure.size() != 2 || failure.get(0).handler != failure.get(1).handler) {
            throw new IllegalStateException("Unexpected TextWarrior parser failure path");
        }
        // The parser already returns false for a failed analysis; use that path for an
        // exhausted lexer stack as well, rather than terminating the Android process.
        for (var handler : failure) {
            parser.tryCatchBlocks.add(new TryCatchBlockNode(
                    handler.start, handler.end, handler.handler, "java/lang/StackOverflowError"));
        }
    }

    private record Member(boolean method, String name, String descriptor, int access) {}

    private record Abi(String name, String parent, List<String> interfaces, int access, Set<Member> members) {
        static Abi read(ClassNode type) {
            Set<Member> members = new HashSet<>();
            type.fields.forEach(field -> members.add(new Member(false, field.name, field.desc, field.access)));
            type.methods.forEach(method -> members.add(new Member(true, method.name, method.desc, method.access)));
            return new Abi(type.name, type.superName, List.copyOf(type.interfaces), type.access, members);
        }

        void verify(ClassNode type) {
            var after = read(type);
            if (!name.equals(after.name) || !parent.equals(after.parent) || !interfaces.equals(after.interfaces)
                    || access != after.access || !after.members.containsAll(members)) {
                throw new IllegalStateException("LuaJ++ ABI changed for " + name + ": " + difference(members, after.members));
            }
        }
    }

    private static <T> Set<T> difference(Set<T> expected, Set<T> actual) {
        var missing = new HashSet<>(expected);
        missing.removeAll(actual);
        return missing;
    }
}
