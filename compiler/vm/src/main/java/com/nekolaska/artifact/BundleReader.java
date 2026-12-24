package com.nekolaska.artifact;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Pure Java packaging boundary for a private, stable compiler output directory.
 * Package the returned bytes directly. The inventory detects corruption and ABI
 * mismatch, not forgery. Never use it to authorize external code.
 */
public final class BundleReader {
    public static final String MANIFEST = "nelua.manifest";
    public static final String INDEX = "modules.list";
    private static final String FORMAT = "nelua-bundle/1\napplication/1\nluajvm-55-format0-le/1\n";
    private static final int FILE = 128 * 1024, TOTAL = 2 * 1024 * 1024, COUNT = 128;
    private static final Pattern MODULE = Pattern.compile("[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\\.luac");
    // Signature, version, format, LUAC_DATA, integer/instruction/long/double probes.
    private static final String HEADER = "1b4c7561550019930d0a1a0a0488a9ffff04785634120888a9ffffffffffff0800000000002877c0";

    private BundleReader() {}

    private static BasicFileAttributes inspect(Path path) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.isOther() || (!attrs.isRegularFile() && !attrs.isDirectory()))
            throw new IOException("Unexpected link or device: " + path);
        return attrs;
    }

    private static byte[] load(Path path, int max) throws IOException {
        try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) >= 0;) {
                if (n > max - out.size()) throw new IOException("Bundle size limit exceeded: " + path);
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** No VM, compiler, Kotlin or Android dependency. Only validated payloads are returned. */
    public static Map<String, byte[]> read(Path directory) throws IOException {
        Path root = directory.toAbsolutePath();
        Path part = root.getRoot();
        for (Path name : root) {
            part = part.resolve(name);
            if (!inspect(part).isDirectory()) throw new IOException("Expected directory: " + part);
        }
        Map<String, byte[]> assets = new TreeMap<>();
        byte[] manifest = loadRegular(root.resolve(MANIFEST), 48 * 1024);
        ArrayDeque<Path> dirs = new ArrayDeque<>();
        dirs.add(root);
        int remaining = TOTAL, entries = 0;
        while (!dirs.isEmpty()) {
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dirs.remove())) {
                for (Path path : stream) {
                    if (++entries > 4098) throw new IOException("Too many bundle entries");
                    String key = root.relativize(path).toString().replace(File.separatorChar, '/');
                    if (key.equals(MANIFEST)) continue;
                    if (inspect(path).isDirectory()) {
                        if (key.length() > 234) throw new IOException("Invalid module directory");
                        dirs.add(path);
                    } else if (key.equals(INDEX)) {
                        assets.put(key, load(path, COUNT * 241));
                    } else {
                        validate(key);
                        if (assets.size() >= COUNT + 1) throw new IOException("Too many modules");
                        byte[] bytes = load(path, Math.min(FILE, remaining));
                        remaining -= bytes.length;
                        assets.put(key, bytes);
                    }
                }
            }
        }
        if (!Arrays.equals(manifest, manifest(assets))) throw new IOException("Incompatible bundle or digest mismatch");
        return Collections.unmodifiableMap(assets);
    }

    private static byte[] loadRegular(Path path, int max) throws IOException {
        if (!inspect(path).isRegularFile()) throw new IOException("Expected manifest");
        return load(path, max);
    }

    private static void validate(String key) throws IOException {
        if (key.length() > 241 || !MODULE.matcher(key).matches()) throw new IOException("Invalid module: " + key);
    }

    /** Canonical manifest for the exact runtime asset map. No manifest paths are used for disk access. */
    public static byte[] manifest(Map<String, byte[]> assets) throws IOException {
        if (assets.size() > COUNT + 1 || !assets.containsKey(INDEX)) throw new IOException("Invalid inventory");
        Map<String, String> names = new TreeMap<>();
        Set<String> portable = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        StringBuilder text = new StringBuilder(FORMAT);
        int remaining = TOTAL;
        for (String key : new TreeSet<>(assets.keySet())) {
            byte[] bytes = assets.get(key);
            if (key.equals(INDEX)) {
                if (bytes.length > COUNT * 241) throw new IOException("Oversized module index");
            } else {
                validate(key);
                String name = key.substring(0, key.length() - 5).replace('/', '.');
                if (name.endsWith(".init")) name = name.substring(0, name.length() - 5);
                if (!portable.add(name)) throw new IOException("Ambiguous module: " + name);
                names.put(name, key.substring(0, key.length() - 1));
                if (bytes.length > FILE || bytes.length > remaining) throw new IOException("Bytecode budget exceeded");
                remaining -= bytes.length;
                if (bytes.length <= 41 || !HEADER.equals(hex(bytes, 40))) throw new IOException("Incompatible chunk: " + key);
            }
            text.append(hex(sha256(bytes), 32)).append(' ').append(bytes.length).append(' ').append(key).append('\n');
        }
        if (!names.containsKey("main")) throw new IOException("Missing main module");
        byte[] expected = (String.join("\n", names.values()) + "\n").getBytes(StandardCharsets.US_ASCII);
        if (!Arrays.equals(expected, assets.get(INDEX))) throw new IOException("Mismatched module index");
        return text.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String hex(byte[] bytes, int length) {
        StringBuilder result = new StringBuilder(2 * length);
        for (int i = 0; i < length; i++) {
            result.append(Character.forDigit((bytes[i] >> 4) & 15, 16));
            result.append(Character.forDigit(bytes[i] & 15, 16));
        }
        return result.toString();
    }
}
