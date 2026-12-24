package com.nekolaska.compiler;

import com.nekolaska.config.ProjectClasses;
import com.nekolaska.config.ProjectLibraries;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Deterministic Java 8 R symbols for ECJ and D8. The VM-only IDE has no ASM or Java compiler.
 * Inputs are final linked IDs, never placeholders taken from an AAR's R.txt. */
final class ResourceClasses {
    private ResourceClasses() {}
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> RESERVED = new HashSet<>(Arrays.asList((
            "abstract assert boolean break byte case catch char class const continue default do double else enum " +
            "extends final finally float for goto if implements import instanceof int interface long native new " +
            "package private protected public return short static strictfp super switch synchronized this throw " +
            "throws transient try void volatile while true false null _").split(" ")));

    static Map<String,byte[]> generate(Set<String> packages, Map<String,Map<String,Integer>> ids)
            throws IOException {
        return generate(packages, ids, Collections.emptyMap());
    }

    static Map<String,byte[]> generate(Set<String> packages, Map<String,Map<String,Integer>> ids,
                                       Map<String,int[]> styleables) throws IOException {
        if (packages.size() > ProjectClasses.MAX_CLASSES || ids.size() >= ProjectClasses.MAX_CLASSES)
            throw new IOException("R 类数量超限");
        var groups = new TreeMap<String,Map<String,Object>>();
        for (var type : ids.entrySet()) {
            String key = identifier(type.getKey());
            if (key.equals("R") || type.getValue() == null) throw new IOException("无效的 R 资源类型");
            var fields = new TreeMap<String,Object>();
            for (var field : type.getValue().entrySet()) put(fields, field.getKey(), field.getValue());
            if (!fields.isEmpty()) groups.put(key, fields);
        }
        if (!styleables.isEmpty()) {
            var fields = groups.computeIfAbsent("styleable", ignored -> new TreeMap<>());
            int elements = 0;
            for (var item : styleables.entrySet()) {
                int[] array = item.getValue();
                if (array == null || array.length > 6000 - elements) throw new IOException("styleable 数组超限");
                elements += array.length;
                put(fields, item.getKey(), array.clone());
            }
        }
        if (groups.isEmpty()) return Collections.emptyMap();
        if (packages.size() * (groups.size() + 1) > ProjectClasses.MAX_CLASSES) throw new IOException("R 类数量超限");
        var result = new TreeMap<String,byte[]>();
        int remaining = ProjectLibraries.MAX_TOTAL_CLASSES;
        for (String pkg : packages) {
            if (pkg == null || !ProjectClasses.accepts(pkg + ".R")) throw new IOException("无效或保留的 R 包名 " + pkg);
            for (String segment : pkg.split("[.]", -1)) identifier(segment);
            String outer = pkg + ".R";
            remaining = add(result, outer, new Writer().emit(outer, null, groups), remaining);
            for (String type : groups.keySet()) {
                String name = outer + "$" + type;
                if (!ProjectClasses.accepts(name)) throw new IOException("无效的 R 类型 " + name);
                remaining = add(result, name, new Writer().emit(outer, type, groups), remaining);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static int add(Map<String,byte[]> output, String name, byte[] data, int remaining) throws IOException {
        if (data.length > ProjectLibraries.MAX_CLASS_BYTES || data.length > remaining)
            throw new IOException("R 类大小超限 " + name);
        if (output.put(name, data) != null) throw new IOException("重复的 R 类 " + name);
        return remaining - data.length;
    }

    private static String identifier(String value) throws IOException {
        if (value == null || value.length() > ProjectClasses.MAX_NAME || !IDENTIFIER.matcher(value).matches()
                || RESERVED.contains(value)) throw new IOException("无效的 Java 资源标识符 " + value);
        return value;
    }

    private static void put(Map<String,Object> fields, String raw, Object value) throws IOException {
        if (raw == null || value == null || fields.size() >= 8192) throw new IOException("无效的 R 字段或字段数量超限");
        String name = identifier(raw.replace('.', '_'));
        if (fields.put(name, value) != null) throw new IOException("R 字段名冲突 " + name);
    }

    /** Closed ClassFile subset: static final constants and a straight-line array initializer.
     * No input supplies opcodes, member descriptors, method names or executable code. */
    private static final class Writer {
        private static final int PUBLIC_FINAL_SUPER = 0x31, PUBLIC_STATIC_FINAL = 0x19;
        private final ByteArrayOutputStream poolBytes = new ByteArrayOutputStream();
        private final DataOutputStream pool = new DataOutputStream(poolBytes);
        private final ByteArrayOutputStream codeBytes = new ByteArrayOutputStream();
        private final DataOutputStream code = new DataOutputStream(codeBytes);
        private int count = 1;

        private int tag(int tag) throws IOException {
            if (count == 65534) throw new IOException("R 类常量池过大");
            pool.writeByte(tag);
            return count++;
        }
        private int utf(String value) throws IOException {
            int index = tag(1);
            pool.writeUTF(value);
            return index;
        }
        private int clazz(String name) throws IOException {
            int text = utf(name.replace('.', '/'));
            int index = tag(7);
            pool.writeShort(text);
            return index;
        }
        private int integer(int value) throws IOException {
            int index = tag(3);
            pool.writeInt(value);
            return index;
        }

        byte[] emit(String outer, String type, Map<String,Map<String,Object>> groups) throws IOException {
            int root = clazz(outer);
            int self = type == null ? root : clazz(outer + "$" + type);
            var body = new ByteArrayOutputStream();
            var out = new DataOutputStream(body);
            out.writeShort(PUBLIC_FINAL_SUPER);
            out.writeShort(self);
            out.writeShort(clazz("java.lang.Object"));
            out.writeShort(0); // interfaces
            Map<String,Object> fields = type == null ? Collections.emptyMap() : groups.get(type);
            out.writeShort(fields.size());
            int scalar = utf("I"), array = utf("[I"), constant = utf("ConstantValue");
            for (var entry : fields.entrySet()) {
                int name = utf(entry.getKey());
                out.writeShort(PUBLIC_STATIC_FINAL);
                out.writeShort(name);
                if (entry.getValue() instanceof Integer id) {
                    out.writeShort(scalar);
                    out.writeShort(1);
                    out.writeShort(constant);
                    out.writeInt(2);
                    out.writeShort(integer(id));
                } else {
                    out.writeShort(array);
                    out.writeShort(0);
                    initialize(self, name, array, (int[]) entry.getValue());
                }
            }
            writeMethods(out);
            // Both directions are required for javac and ECJ to resolve R.type.field.
            out.writeShort(1);
            out.writeShort(utf("InnerClasses"));
            int nested = type == null ? groups.size() : 1;
            out.writeInt(2 + nested * 8);
            out.writeShort(nested);
            for (String child : type == null ? groups.keySet() : Collections.singleton(type)) {
                out.writeShort(type == null ? clazz(outer + "$" + child) : self);
                out.writeShort(root);
                out.writeShort(utf(child));
                out.writeShort(PUBLIC_STATIC_FINAL);
            }
            var result = new ByteArrayOutputStream();
            var header = new DataOutputStream(result);
            header.writeInt(0xcafebabe);
            header.writeInt(52); // minor 0, major 52
            header.writeShort(count);
            poolBytes.writeTo(result);
            body.writeTo(result);
            return result.toByteArray();
        }

        private void load(int value) throws IOException {
            code.writeByte(0x13); // ldc_w
            code.writeShort(integer(value));
        }

        private void initialize(int self, int name, int descriptor, int[] values) throws IOException {
            int pair = tag(12); // NameAndType
            pool.writeShort(name);
            pool.writeShort(descriptor);
            int field = tag(9); // Fieldref
            pool.writeShort(self);
            pool.writeShort(pair);
            load(values.length);
            code.writeByte(0xbc); // newarray T_INT
            code.writeByte(10);
            for (int i = 0; i < values.length; i++) {
                code.writeByte(0x59); // dup
                load(i);
                load(values[i]);
                code.writeByte(0x4f); // iastore
            }
            code.writeByte(0xb3); // putstatic
            code.writeShort(field);
        }

        private void writeMethods(DataOutputStream out) throws IOException {
            out.writeShort(codeBytes.size() == 0 ? 0 : 1);
            if (codeBytes.size() == 0) return;
            code.writeByte(0xb1); // return
            if (codeBytes.size() > 65535) throw new IOException("R.styleable 初始化代码过长");
            out.writeShort(8); // static
            out.writeShort(utf("<clinit>"));
            out.writeShort(utf("()V"));
            out.writeShort(1);
            out.writeShort(utf("Code"));
            out.writeInt(12 + codeBytes.size());
            out.writeShort(4); // arrayref, duplicate, index, value
            out.writeShort(0);
            out.writeInt(codeBytes.size());
            codeBytes.writeTo(out);
            out.writeShort(0); // exceptions
            out.writeShort(0); // attributes
        }
    }
}
