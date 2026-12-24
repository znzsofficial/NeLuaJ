package com.nekolaska.config;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.regex.Pattern;

/** AAR to APK path mapping and ELF admission checks. Never loads a library. */
final class NativeLibraries {
    private static final Pattern PATH = Pattern.compile(
            "jni/(arm64-v8a|armeabi-v7a|x86_64|x86)/(lib[A-Za-z0-9_][A-Za-z0-9_.+-]{0,95}\\.so)");
    private final Map<String,byte[]> files = new TreeMap<>();
    private final Map<String,Set<String>> variants = new TreeMap<>();
    private final Set<String> paths = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private int remaining = 8 << 20;
    String nativeMethodOwner;

    Map<String,byte[]> files() { return Collections.unmodifiableMap(files); }

    void add(String path, byte[] bytes) throws IOException {
        var match = PATH.matcher(path);
        if (!match.matches() || files.size() >= 64 || (remaining -= bytes.length) < 0)
            throw new IOException("JNI 路径或 ABI 无效，或超过 64 项、8 MiB 限制：" + path);
        String abi = match.group(1), name = match.group(2);
        String output = "lib/" + abi + "/" + name;
        if (!paths.add(output)) throw new IOException("重复 JNI 库：" + path);
        if (!sharedObject(abi, bytes))
            throw new IOException("JNI ELF 无效、ABI 不符或装载段未对齐（64 位要求 16 KiB）：" + path);
        files.put(output, bytes);
        variants.computeIfAbsent(abi, key -> new TreeSet<>()).add(name);
    }

    void finish() throws IOException {
        if (nativeMethodOwner != null && files.isEmpty())
            throw new IOException("依赖声明了 native 方法但缺少 AAR 的 jni 库：" + nativeMethodOwner);
        // Android picks a single ABI for the package, never per library.
        Set<String> required = new TreeSet<>();
        for (var names : variants.values()) required.addAll(names);
        for (var entry : variants.entrySet()) {
            for (String name : required) if (!entry.getValue().contains(name))
                throw new IOException("JNI 库的 ABI 不完整：" + entry.getKey() + " 缺少 " + name);
        }
    }

    private static long u32(ByteBuffer data, int at) {
        return Integer.toUnsignedLong(data.getInt(at));
    }

    private static long word(ByteBuffer data, int at, boolean wide) {
        return wide ? data.getLong(at) : u32(data, at);
    }

    // Only little-endian ET_DYN shared objects for Android. Check program headers,
    // not section tables: stripped libraries can legitimately omit sections.
    private static boolean sharedObject(String abi, byte[] bytes) {
        int machine = switch (abi) {
            case "x86" -> 3;
            case "armeabi-v7a" -> 40;
            case "x86_64" -> 62;
            case "arm64-v8a" -> 183;
            default -> throw new IllegalArgumentException(abi);
        };
        boolean wide = machine == 62 || machine == 183;
        int header = wide ? 64 : 52, entry = wide ? 56 : 32;
        var b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (bytes.length < header || b.getInt(0) != 0x464c457f || b.get(4) != (wide ? 2 : 1)
                || b.get(5) != 1 || b.get(6) != 1 || b.getShort(16) != 3 || b.getShort(18) != machine
                || b.getInt(20) != 1 || b.getShort(wide ? 52 : 40) != header
                || b.getShort(wide ? 54 : 42) != entry) return false;
        int count = b.getShort(wide ? 56 : 44) & 65535;
        long table = word(b, wide ? 32 : 28, wide);
        if (count < 1 || count > 128 || table < header || table > bytes.length - count * entry) return false;
        boolean executable = false;
        long dynamic = -1, size = -1;
        for (int i = 0, p = (int) table; i < count; i++, p += entry) {
            int type = b.getInt(p), flags = b.getInt(p + (wide ? 4 : 24));
            if (type == 3 || type == 0x6474e551 && (flags & 1) != 0) return false; // PT_INTERP, executable stack
            if (type != 1 && type != 2) continue;
            long offset = word(b, p + (wide ? 8 : 4), wide);
            long length = word(b, p + (wide ? 32 : 16), wide);
            long memory = word(b, p + (wide ? 40 : 20), wide);
            if (offset < 0 || length < 0 || memory < length || offset > bytes.length - length) return false;
            if (type == 2) {
                if (dynamic >= 0 || length == 0 || length % (wide ? 16 : 8) != 0) return false;
                dynamic = offset;
                size = length;
                continue;
            }
            long address = word(b, p + (wide ? 16 : 8), wide);
            long alignment = word(b, p + (wide ? 48 : 28), wide);
            if (address < 0 || address > Long.MAX_VALUE - memory || (flags & 3) == 3 ||
                    alignment < (wide ? 16384 : 4096) || (alignment & (alignment - 1)) != 0
                    || (address - offset) % alignment != 0) return false;
            if ((flags & 1) != 0 && length > 0) executable = true;
        }
        if (!executable || dynamic < 0) return false;
        boolean mapped = false;
        for (int i = 0, p = (int) table; i < count; i++, p += entry) {
            if (b.getInt(p) != 1) continue;
            long start = word(b, p + (wide ? 8 : 4), wide);
            long length = word(b, p + (wide ? 32 : 16), wide);
            if (start <= dynamic && dynamic + size <= start + length) mapped = true;
        }
        if (!mapped) return false;
        boolean strings = false, symbols = false;
        for (int p = (int) dynamic; p < dynamic + size; p += wide ? 16 : 8) {
            long tag = word(b, p, wide);
            if (tag == 0) return strings && symbols;
            if (tag == 5) strings = true; // DT_STRTAB
            if (tag == 6) symbols = true; // DT_SYMTAB
            if (tag == 22) return false; // DT_TEXTREL
        }
        return false;
    }
}
