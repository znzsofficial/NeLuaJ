package com.nekolaska.config;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;

/**
 * Detached facts from one ProjectLibraries.classes() snapshot. No class loading or global
 * cache. Names are binary (pkg.Outer$Inner); member types are erased, e.g. int[][].
 * Only Class constants and real JVM descriptors are considered linkage evidence.
 * Debug text, annotations, generic signatures and arbitrary string constants are not.
 */
public final class LibraryIndex {
    public record Member(String name, String type, List<String> parameters, boolean method,
                         boolean isStatic, boolean isFinal, boolean varargs, boolean isAbstract) {
        public Member(String name, String type, List<String> parameters, boolean method,
                      boolean isStatic, boolean isFinal, boolean varargs) {
            this(name, type, parameters, method, isStatic, isFinal, varargs, false);
        }
    }
    public record Type(String name, String parent, List<String> interfaces, List<Member> members,
                       boolean isInterface) {}

    private final Map<String,Type> types;
    private final Map<String,Type> declarations;
    private final Map<String,Set<Slot>> bridges;
    private final Map<String,Set<String>> byClass;
    private final Map<String,String> first;

    private LibraryIndex(Map<String,Type> types, Map<String,Type> declarations, Map<String,Set<Slot>> bridges,
                         Map<String,Set<String>> byClass, Map<String,String> first) {
        this.types = Collections.unmodifiableMap(types);
        this.declarations = declarations;
        this.bridges = bridges;
        this.byClass = Collections.unmodifiableMap(byClass);
        this.first = Collections.unmodifiableMap(first);
    }

    public Map<String,Type> types() { return types; }
    public Set<String> names() { return byClass.keySet(); }
    public Map<String,Set<String>> byClass() { return byClass; }
    public Set<String> references() { return first.keySet(); }
    public String referencedBy(String binaryName) { return first.get(binaryName); }

    /** For host widget classification, follow only the superclass chain through
     * the snapshot, including package-private intermediates, never interfaces. */
    public String externalSuperclass(String binaryName) {
        Type owner = types.get(binaryName);
        for (int depth = 0; owner != null && !owner.isInterface && depth < declarations.size(); depth++) {
            String parent = owner.parent;
            owner = declarations.get(parent);
            if (owner == null) return parent;
        }
        return null;
    }

    /** Includes external parents by name, never attempts to load them. */
    public List<String> supertypes(String binaryName) {
        Type root = types.get(binaryName);
        if (root == null) return Collections.emptyList();
        var reached = new LinkedHashSet<String>();
        var pending = new ArrayDeque<Type>();
        reached.add(binaryName);
        pending.add(root);
        while (!pending.isEmpty()) {
            check();
            Type owner = pending.remove();
            if (reached.add(owner.parent) && declarations.containsKey(owner.parent))
                pending.add(declarations.get(owner.parent));
            for (String face : owner.interfaces) {
                if (reached.add(face) && declarations.containsKey(face)) pending.add(declarations.get(face));
            }
        }
        reached.remove(binaryName);
        return Collections.unmodifiableList(new ArrayList<>(reached));
    }

    private record Slot(String name, List<String> parameters) {}
    private record MethodShape(String name, String arguments) {
        // Erasure can widen references, but cannot turn size(int) into size(boolean).
        static MethodShape of(String name, List<String> parameters) {
            var shape = new StringBuilder(parameters.size());
            for (String parameter : parameters) shape.append(switch (parameter) {
                case "int" -> 'I'; case "long" -> 'J'; case "char" -> 'C'; case "short" -> 'S';
                case "double" -> 'D'; case "float" -> 'F'; case "boolean" -> 'Z'; case "byte" -> 'B';
                default -> 'L';
            });
            return new MethodShape(name, shape.toString());
        }
    }

    public List<Member> members(String binaryName) { return members(binaryName, Integer.MAX_VALUE); }

    /** Query a public receiver, including inherited public members of non-public bases.
     * Class declarations win over interface defaults. Preserve same-level conflicts
     * for overload resolution, but never return a truncated overload set. */
    public List<Member> members(String binaryName, int limit) {
        Type root = types.get(binaryName);
        if (root == null || limit <= 0) return Collections.emptyList();
        var result = new ArrayList<Member>();
        var hidden = new HashSet<Slot>();
        var seen = new HashSet<String>();
        var interfaces = new LinkedHashSet<String>();
        for (Type owner = root; owner != null && seen.add(owner.name); owner = declarations.get(owner.parent)) {
            check();
            var level = new HashSet<Slot>();
            if (!append(owner, root, hidden, level, result, limit)) return Collections.emptyList();
            hidden.addAll(level);
            interfaces.addAll(owner.interfaces);
        }
        while (!interfaces.isEmpty()) {
            check();
            var level = new HashSet<Slot>();
            var next = new LinkedHashSet<String>();
            for (String name : interfaces) {
                Type face = declarations.get(name);
                if (face == null || !seen.add(name)) continue;
                if (!append(face, root, hidden, level, result, limit)) return Collections.emptyList();
                next.addAll(face.interfaces);
            }
            hidden.addAll(level);
            interfaces = next;
        }
        return Collections.unmodifiableList(result);
    }

    private boolean append(Type owner, Type root, Set<Slot> hidden, Set<Slot> level,
                           List<Member> result, int limit) {
        for (Member entry : owner.members) {
            if (owner != root && (entry.name.equals("<init>") ||
                    owner.isInterface && entry.method && entry.isStatic)) continue;
            Slot key = new Slot(entry.name, entry.method ? entry.parameters : null);
            if (hidden.contains(key)) continue;
            if (result.size() >= limit) return false;
            level.add(key);
            result.add(entry);
        }
        // A generic bridge masks the erased parent method but isn't a source-level overload.
        if (bridges.containsKey(owner.name)) level.addAll(bridges.get(owner.name));
        return true;
    }

    public Set<String> missing(Predicate<String> provided) {
        var result = new LinkedHashSet<String>();
        for (String name : references()) {
            if (!byClass.containsKey(name) && !provided.test(name)) result.add(name);
        }
        return Collections.unmodifiableSet(result);
    }

    /** The archive reader owns trust, native/R restrictions and bytecode validation.
     * Do not re-open the ZIP or retain its byte arrays for completion queries. */
    public static LibraryIndex read(Map<String,byte[]> classes) throws IOException {
        if (classes.size() > ProjectClasses.MAX_CLASSES) throw new IOException("依赖类数量超限");
        int remaining = ProjectLibraries.MAX_TOTAL_CLASSES;
        var types = new TreeMap<String,Type>();
        var declarations = new HashMap<String,Type>();
        var bridges = new HashMap<String,Set<Slot>>();
        var byClass = new TreeMap<String,Set<String>>();
        var first = new TreeMap<String,String>();
        var enclosing = new HashMap<String,String>();
        for (var entry : classes.entrySet()) {
            String name = entry.getKey();
            byte[] bytes = entry.getValue();
            if (!ProjectClasses.accepts(name) || bytes == null || bytes.length > ProjectLibraries.MAX_CLASS_BYTES
                    || (remaining -= bytes.length) < 0) throw new IOException("依赖类名无效或超限");
            check();
            try {
                var reader = new Reader(bytes);
                var type = reader.read(name);
                declarations.put(name, type);
                if (!reader.bridges.isEmpty()) bridges.put(name, reader.bridges);
                if (reader.visible) {
                    types.put(name, type);
                    if (reader.outer != null) enclosing.put(name, reader.outer);
                }
                reader.references.remove(name);
                byClass.put(name, Collections.unmodifiableSet(reader.references));
                for (String ref : reader.references) first.merge(ref, name, (a, b) -> a.compareTo(b) <= 0 ? a : b);
            } catch (IOException e) {
                throw new IOException("依赖类索引失败 " + name + "：" + e.getMessage(), e);
            }
        }
        // An otherwise public nested type may live inside a private enclosing type.
        for (String nested : enclosing.keySet()) {
            String parent = enclosing.get(nested);
            for (int level = 0; parent != null; level++, parent = enclosing.get(parent)) {
                if (level >= enclosing.size()) throw new IOException("嵌套类循环引用 " + nested);
                if (!types.containsKey(parent)) {
                    types.remove(nested);
                    break;
                }
            }
        }
        return new LibraryIndex(types, declarations, bridges, byClass, first);
    }

    private static void check() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("已取消依赖索引");
    }

    private record Signature(boolean method, String type, List<String> parameters) {}

    private static final class Reader {
        private static final int PUBLIC = 1, STATIC = 8, FINAL = 16, BRIDGE = 64, VARARGS = 128, SYNTHETIC = 4096;
        private final DataInputStream in;
        private final String[] utf;
        private final String[] binary;
        private final int[] names;
        private final Map<Integer,Signature> signatures = new HashMap<>();
        private final Set<String> references = new TreeSet<>();
        private final Set<Slot> bridges = new HashSet<>();
        private String outer;
        private boolean visible, abstractType;

        Reader(byte[] bytes) throws IOException {
            in = new DataInputStream(new ByteArrayInputStream(bytes));
            if (in.readInt() != 0xcafebabe || in.readUnsignedShort() == 65535) throw invalid();
            int version = in.readUnsignedShort(), count = in.readUnsignedShort();
            if (version < 45 || version > ProjectLibraries.MAX_CLASS_VERSION || count < 2 || count > bytes.length / 3)
                throw invalid();
            utf = new String[count];
            binary = new String[count];
            names = new int[count];
            var descriptors = new BitSet(count);
            for (int i = 1; i < count; i++) {
                if ((i & 255) == 0) check();
                switch (u1()) {
                    case 1 -> utf[i] = in.readUTF();
                    case 7 -> names[i] = u2();
                    case 12 -> { u2(); descriptors.set(u2()); }
                    case 16 -> descriptors.set(u2());
                    case 8, 19, 20 -> u2();
                    case 3, 4, 9, 10, 11, 17, 18 -> in.readInt();
                    case 5, 6 -> { in.readLong(); if (++i >= count) throw invalid(); }
                    case 15 -> { u1(); u2(); }
                    default -> throw invalid();
                }
            }
            var visited = new BitSet(count);
            for (int index : names) if (index != 0 && !visited.get(index)) {
                visited.set(index);
                String name = text(index);
                if (name.startsWith("[")) signature(index);
                else binary[index] = reference(name);
            }
            for (int i = descriptors.nextSetBit(0); i >= 0; i = descriptors.nextSetBit(i + 1)) signature(i);
        }

        Type read(String expected) throws IOException {
            int flags = u2();
            visible = exposed(flags);
            abstractType = (flags & 0x0400) != 0;
            int self = u2();
            if (!expected.equals(className(self))) throw invalid();
            String parent = className(u2());
            var interfaces = new ArrayList<String>();
            for (int i = u2(); i > 0; i--) interfaces.add(className(u2()));
            var members = new ArrayList<Member>();
            members(expected, false, members);
            members(expected, true, members);
            if (!bridges.isEmpty()) {
                // javac also emits visibility forwarders for non-public bases. An unrelated
                // overload cannot implement a generic bridge with a different arity.
                var implemented = new HashSet<MethodShape>();
                for (Member entry : members) if (entry.method && !entry.isStatic)
                    implemented.add(MethodShape.of(entry.name, entry.parameters));
                bridges.removeIf(slot -> !implemented.contains(MethodShape.of(slot.name, slot.parameters)));
            }
            attributes(self);
            if (in.available() != 0) throw invalid();
            return new Type(expected, parent, Collections.unmodifiableList(interfaces),
                    Collections.unmodifiableList(members), (flags & 0x0200) != 0);
        }

        private void members(String owner, boolean method, List<Member> members) throws IOException {
            for (int i = u2(); i > 0; i--) {
                if ((i & 255) == 0) check();
                int flags = u2();
                String name = text(u2());
                Signature descriptor = signature(u2());
                if (descriptor.method != method) throw invalid();
                attributes(0);
                if (method && (flags & BRIDGE) != 0) {
                    if ((flags & PUBLIC) != 0) bridges.add(new Slot(name, descriptor.parameters));
                    continue;
                }
                if (!exposed(flags) || name.equals("<clinit>")) continue;
                if (abstractType && name.equals("<init>")) continue;
                members.add(new Member(name, name.equals("<init>") ? owner : descriptor.type, descriptor.parameters,
                        method, (flags & STATIC) != 0, (flags & FINAL) != 0, method && (flags & VARARGS) != 0,
                        method && (flags & 0x0400) != 0));
            }
        }

        private void attributes(int self) throws IOException {
            for (int i = u2(); i > 0; i--) {
                String key = text(u2());
                int size = in.readInt();
                if (size < 0 || size > in.available()) throw new EOFException("属性长度无效");
                if (self != 0 && key.equals("InnerClasses")) {
                    int count = u2();
                    if (size != 2 + count * 8) throw invalid();
                    for (int j = 0; j < count; j++) {
                        int inner = u2(), enclosing = u2(), simple = u2(), flags = u2();
                        if (inner != self) continue;
                        visible &= exposed(flags) && enclosing != 0 && simple != 0;
                        if (visible) outer = className(enclosing);
                    }
                } else if (in.skipBytes(size) != size) throw invalid();
            }
        }

        private Signature signature(int index) throws IOException {
            Signature prior = signatures.get(index);
            if (prior != null) return prior;
            String value = text(index);
            var parser = new Descriptor(value);
            boolean method = value.startsWith("(");
            var params = new ArrayList<String>();
            if (method) {
                parser.position++;
                while (parser.peek() != ')') {
                    if (params.size() == 255) throw invalid();
                    params.add(parser.type(false));
                }
                parser.position++;
            }
            String result = parser.type(method);
            if (parser.position != value.length()) throw invalid();
            var parsed = new Signature(method, result, Collections.unmodifiableList(params));
            signatures.put(index, parsed);
            return parsed;
        }

        private final class Descriptor {
            private final String value;
            private int position;
            Descriptor(String value) { this.value = value; }
            char peek() throws IOException {
                if (position >= value.length()) throw invalid();
                return value.charAt(position);
            }
            String type(boolean allowVoid) throws IOException {
                int depth = 0;
                while (peek() == '[') {
                    if (++depth > 255) throw invalid();
                    position++;
                }
                char code = peek();
                position++;
                String base = switch (code) {
                    case 'V' -> { if (!allowVoid || depth != 0) throw invalid(); yield "void"; }
                    case 'Z' -> "boolean";
                    case 'B' -> "byte";
                    case 'C' -> "char";
                    case 'S' -> "short";
                    case 'I' -> "int";
                    case 'J' -> "long";
                    case 'F' -> "float";
                    case 'D' -> "double";
                    case 'L' -> {
                        int end = value.indexOf(';', position);
                        if (end <= position) throw invalid();
                        String name = reference(value.substring(position, end));
                        position = end + 1;
                        yield name;
                    }
                    default -> throw invalid();
                };
                if (depth == 0) return base;
                var array = new StringBuilder(base);
                while (depth-- > 0) array.append("[]");
                return array.toString();
            }
        }

        private String reference(String internal) throws IOException {
            if (internal.isEmpty() || internal.indexOf('.') >= 0 || internal.indexOf('[') >= 0 ||
                    internal.indexOf(';') >= 0 || internal.startsWith("/") || internal.endsWith("/") ||
                    internal.contains("//")) throw invalid();
            String name = internal.replace('/', '.');
            references.add(name);
            return name;
        }
        private static boolean exposed(int flags) { return (flags & (PUBLIC | SYNTHETIC)) == PUBLIC; }
        private String className(int i) throws IOException {
            if (i < 1 || i >= names.length) throw invalid();
            int index = names[i];
            if (index < 1 || index >= binary.length || binary[index] == null) throw invalid();
            return binary[index];
        }
        private String text(int i) throws IOException {
            if (i < 1 || i >= utf.length || utf[i] == null) throw invalid();
            return utf[i];
        }
        private int u1() throws IOException { return in.readUnsignedByte(); }
        private int u2() throws IOException { return in.readUnsignedShort(); }
        private static IOException invalid() { return new IOException("无效的常量池或类型签名"); }
    }
}
