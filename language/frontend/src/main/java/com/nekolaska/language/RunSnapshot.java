package com.nekolaska.language;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** One-shot, source and resource IPC. Never accept a serialized object, file to extract, or VM chunk. */
public final class RunSnapshot {
    private static final int MAGIC = 0x4e4c5201;
    private static final Pattern PATH = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\\.lua");
    private RunSnapshot() {}

    // Bump together with both companion manifests and the runtime JAR marker on
    // incompatible changes to lowering, host bindings or the snapshot contract.
    public static final String CONTRACT_KEY = "com.nekolaska.nelua.CONTRACT";
    public static final String CONTRACT = "nelua-1";
    // Original APPLICATION source over IPC. The VM chunk ABI (MARKER) is unchanged.
    public static final String DIRECT_CONTRACT = "nelua-2";
    public static final String MARKER = "META-INF/nelua.runtime";
    public static final String NATIVE_IDE = "github.znzsofficial.neluaj.next";
    public static final String NATIVE_INPUT = "com.nekolaska.nelua.NATIVE_INPUT";

    /** Only the two IDE providers can hand off a one-shot snapshot. The new provider
     * has a single, dedicated cache subdirectory. Never accept arbitrary provider paths. */
    public static boolean accepts(String authority, String path) {
        if (path == null) return false;
        String prefix;
        if ((NATIVE_IDE + ".fileprovider").equals(authority)) prefix = "/runs/";
        else if ("github.znzsofficial.neluaj.fileprovider".equals(authority)) prefix = "/cache/nelua-runs/";
        else return false;
        return path.startsWith(prefix) && path.length() <= 128 &&
                path.substring(prefix.length()).matches("run-[A-Za-z0-9_-]+[.]nlr");
    }

    public static void checkInput(String contract, String authority, String path) throws IOException {
        String expected = (NATIVE_IDE + ".fileprovider").equals(authority) ? DIRECT_CONTRACT : CONTRACT;
        if (!accepts(authority, path) || !expected.equals(contract))
            throw new IOException("NeLua 工程来源或源码协议不匹配，请更新 IDE 与接收端");
    }

    public static void checkContract(String value) throws IOException {
        if (!CONTRACT.equals(value)) throw new IOException("NeLua 协议不匹配，请更新配套 IDE、Builder 和运行时");
    }

    public static void checkRuntime(ZipFile apk) throws IOException {
        java.util.zip.ZipEntry entry = apk.getEntry(MARKER);
        if (entry == null || entry.getSize() < 1 || entry.getSize() > 64)
            throw new IOException("缺少有效的 NeLua 运行时协议标记，请重新构建宿主");
        byte[] bytes = new byte[(int) entry.getSize()];
        try (DataInputStream in = new DataInputStream(apk.getInputStream(entry))) {
            in.readFully(bytes);
        }
        checkContract(new String(bytes, StandardCharsets.US_ASCII).replaceFirst("\\r?\\n$", ""));
    }

    public static final int ASSETS = 256, ASSET_BYTES = 4 * 1024 * 1024, TOTAL_ASSETS = 16 * 1024 * 1024;
    public static final int JAVA_FILES = 128, JAVA_FILE_BYTES = 128 * 1024, TOTAL_JAVA = 1 << 20;
    // Binary compiler inputs use the binary section, but never the packaged asset namespace.
    public static final int LIBRARIES = 16, LIBRARY_LIMIT = 4 << 20, LIBRARY_TOTAL = 8 << 20;
    public static final int ANDROID_RESOURCES = 128, ANDROID_RESOURCE_LIMIT = 4 << 20, ANDROID_RESOURCE_TOTAL = 8 << 20;
    private static final Pattern ANDROID_RESOURCE = Pattern.compile(
            "res/(values|layout|drawable|mipmap|raw|xml|menu|anim|animator|color|interpolator|transition|font)"
            + "(?:-[A-Za-z0-9+]+)*/[a-z][a-z0-9_]{0,119}[.]([a-z0-9]{1,12})");

    public static boolean androidResource(String path) {
        if (path == null || path.length() > 240) return false;
        var match = ANDROID_RESOURCE.matcher(path);
        if (!match.matches()) return false;
        String ext = match.group(2);
        if (ext.equals("xml")) return true;
        return switch (match.group(1)) {
            case "drawable", "mipmap" -> switch (ext) {
                case "png", "jpg", "jpeg", "webp", "gif" -> true;
                default -> false;
            };
            case "font" -> ext.equals("otf") || ext.equals("ttf");
            case "raw" -> switch (ext) {
                case "txt", "json", "csv", "wav", "ogg", "mp3", "mp4", "html", "bin" -> true;
                default -> false;
            };
            default -> false;
        };
    }
    private static final Pattern LIBRARY = Pattern.compile("libs/[A-Za-z0-9_][A-Za-z0-9_.-]{0,119}[.](?:jar|aar)");

    public static boolean library(String path) {
        return path != null && LIBRARY.matcher(path).matches();
    }
    private static final Pattern JAVA_SOURCE = Pattern.compile(
            "java/(?:[A-Za-z_][A-Za-z_0-9]*/)+[A-Za-z_][A-Za-z_0-9]*[.]java");
    private static final int PROJECT = 0x4e4c5202;

    /** Frozen compiler input only. Never a Lua module or a packaged resource. */
    public static boolean javaSource(String path) {
        return path.length() <= 240 && JAVA_SOURCE.matcher(path).matches();
    }

    public static boolean asset(String path) {
        if (path.equals("nelua.json")) return true;
        if (!path.startsWith("assets/") || path.length() > 240) return false;
        String name = path.substring(7).toLowerCase(Locale.ROOT);
        if (name.equals("nelua.json") || name.equals("modules.list") || name.endsWith(".lua") ||
                name.endsWith(".luac") || name.equals("nelua.manifest") || name.equals("nelua.classes")) return false;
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
        int javaFiles, javaBytes = TOTAL_JAVA;
        int libraries, libraryBytes = LIBRARY_TOTAL;
        int androidFiles, androidBytes = ANDROID_RESOURCE_TOTAL;
        final Set<String> paths = new HashSet<>();

        void check(String path, int size, boolean resource) throws IOException {
            if (size < 0 || path.length() > 240 || !paths.add(path.toLowerCase(Locale.ROOT)))
                throw new IOException("Duplicate or invalid path: " + path);
            if (resource && androidResource(path)) {
                if (size == 0 || size > ANDROID_RESOURCE_LIMIT || ++androidFiles > ANDROID_RESOURCES || (androidBytes -= size) < 0)
                    throw new IOException("Invalid or oversized Android resource: " + path);
            } else if (resource && library(path)) {
                if (size == 0 || size > LIBRARY_LIMIT || ++libraries > LIBRARIES || (libraryBytes -= size) < 0)
                    throw new IOException("Invalid or oversized library: " + path);
            } else if (resource) {
                int limit = path.equals("nelua.json") ? 65536 : ASSET_BYTES;
                if (!asset(path) || size > limit || ++assets > ASSETS || (assetBytes -= size) < 0)
                    throw new IOException("Invalid or oversized asset: " + path);
            } else if (javaSource(path)) {
                if (size > JAVA_FILE_BYTES || ++javaFiles > JAVA_FILES || (javaBytes -= size) < 0)
                    throw new IOException("Invalid or oversized Java source: " + path);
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
        if (budget.modules == 0) throw new IOException("Missing Lua source");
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
        if (modules < 1 || modules > 128 + JAVA_FILES || assets < 0 || assets > ASSETS + LIBRARIES + ANDROID_RESOURCES)
            throw new IOException("Invalid file count");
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
        if (budget.modules == 0) throw new IOException("Missing Lua source");
        if (in.read() != -1) throw new IOException("Trailing data");
        return files;
    }
}
