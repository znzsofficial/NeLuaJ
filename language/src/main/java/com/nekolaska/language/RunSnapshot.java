package com.nekolaska.language;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/** One-shot, source and resource IPC. Never accept a serialized object, file to extract, or VM chunk. */
public final class RunSnapshot {
    private static final int MAGIC = 0x4e4c5201;
    private static final Pattern PATH = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\\.lua");
    private RunSnapshot() {}

    public static final int ASSETS = 256, ASSET_BYTES = 4 * 1024 * 1024, TOTAL_ASSETS = 16 * 1024 * 1024;
    private static final int PROJECT = 0x4e4c5202;

    public static boolean asset(String path) {
        if (path.equals("nelua.json")) return true;
        if (!path.startsWith("assets/") || path.length() > 240) return false;
        String name = path.substring(7).toLowerCase(Locale.ROOT);
        if (name.equals("nelua.json") || name.equals("modules.list") || name.endsWith(".lua") ||
                name.endsWith(".luac") || name.equals("nelua.manifest")) return false;
        for (String segment : name.split("/", -1)) {
            if (segment.isEmpty() || segment.startsWith(".") || segment.endsWith(".") || segment.endsWith(" "))
                return false;
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (Character.isISOControl(c) || "\\:*?\"<>|".indexOf(c) >= 0) return false;
            }
        }
        return true;
    }

    private static final class Budget {
        int modules, assets, sourceBytes = 2097152, assetBytes = TOTAL_ASSETS;
        final Set<String> paths = new HashSet<>();

        void check(String path, int size, boolean resource) throws IOException {
            if (size < 0 || path.length() > 240 || !paths.add(path.toLowerCase(Locale.ROOT)))
                throw new IOException("Duplicate or invalid path: " + path);
            if (resource) {
                int limit = path.equals("nelua.json") ? 65536 : ASSET_BYTES;
                if (!asset(path) || size > limit || ++assets > ASSETS || (assetBytes -= size) < 0)
                    throw new IOException("Invalid or oversized asset: " + path);
            } else if (!PATH.matcher(path).matches() || path.startsWith("assets/") ||
                    size > 131072 || ++modules > 128 || (sourceBytes -= size) < 0) {
                throw new IOException("Invalid or oversized module: " + path);
            }
        }
    }

    public static void write(OutputStream stream, Map<String, String> modules) throws IOException {
        write(stream, modules, Collections.emptyMap());
    }

    public static void write(OutputStream stream, Map<String, String> modules, Map<String, byte[]> assets) throws IOException {
        if (modules.isEmpty()) throw new IOException("Empty project");
        DataOutputStream out = new DataOutputStream(stream);
        out.writeInt(assets.isEmpty() ? MAGIC : PROJECT);
        out.writeInt(modules.size());
        if (!assets.isEmpty()) out.writeInt(assets.size());
        Budget budget = new Budget();
        for (Map.Entry<String, String> entry : modules.entrySet())
            writeEntry(out, budget, entry.getKey(), entry.getValue().getBytes(StandardCharsets.UTF_8), false);
        for (Map.Entry<String, byte[]> entry : assets.entrySet())
            writeEntry(out, budget, entry.getKey(), entry.getValue(), true);
        out.flush();
    }

    private static void writeEntry(DataOutputStream out, Budget budget, String path, byte[] bytes, boolean asset)
            throws IOException {
        budget.check(path, bytes.length, asset);
        out.writeUTF(path);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    public static Map<String, byte[]> read(InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(stream);
        int version = in.readInt();
        if (version != MAGIC && version != PROJECT) throw new IOException("Unknown NeLua snapshot");
        int modules = in.readInt(), assets = version == PROJECT ? in.readInt() : 0;
        if (modules < 1 || modules > 128 || assets < 0 || assets > ASSETS) throw new IOException("Invalid file count");
        Map<String, byte[]> files = new LinkedHashMap<>();
        Budget budget = new Budget();
        for (int i = 0; i < modules + assets; i++) {
            String path = in.readUTF();
            int size = in.readInt();
            budget.check(path, size, i >= modules);
            byte[] bytes = new byte[size];
            in.readFully(bytes);
            if (i < modules || path.equals("nelua.json")) {
                if (size != 0 && bytes[0] == 27) throw new IOException("Invalid source: " + path);
                StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            }
            files.put(path, bytes);
        }
        if (in.read() != -1) throw new IOException("Trailing data");
        return files;
    }
}
