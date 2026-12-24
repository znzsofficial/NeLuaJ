package com.nekolaska.ui;

import com.nekolaska.modules.ModuleBundle;
import com.nekolaska.layout.ImageAsset;
import com.nekolaska.layout.ResourceCatalog;
import com.nekolaska.layout.ResourceArchive;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Bounded asset reader for both editor snapshots and packaged projects. */
final class ProjectText {
    private final ModuleBundle.Assets assets;

    ProjectText(ModuleBundle.Assets assets) { this.assets = assets; }

    String configuration() throws IOException { return read("nelua.json", 65536); }

    ResourceCatalog resources() throws IOException {
        InputStream stream;
        try { stream = assets.open(ResourceArchive.NAME); }
        catch (java.io.FileNotFoundException absent) {
            return ResourceCatalog.parse(java.util.Collections.emptyMap());
        }
        try (stream) { return ResourceArchive.read(stream); }
    }

    byte[] image(String path) throws IOException {
        if (!ImageAsset.valid(path)) throw new IllegalArgumentException("Invalid image path");
        return bytes(path.substring("assets/".length()), ImageAsset.MAX_BYTES);
    }

    String asset(String path) throws IOException {
        if (!valid(path)) throw new IllegalArgumentException("Invalid asset path");
        return read(path, 256 * 1024);
    }

    // RunSnapshot.asset uses the project-relative "assets/" prefix. The standalone
    // Android host has no compiler dependency and receives only the relative name.
    private static boolean valid(String path) {
        if (!ImageAsset.validRelativePath(path)) return false;
        String name = path.toLowerCase(Locale.ROOT);
        if (name.endsWith(".lua") || name.endsWith(".luac") || name.equals("modules.list")
                || name.equals(com.nekolaska.config.ProjectClasses.ASSET)
                || name.equals("nelua.manifest") || name.equals(ResourceArchive.NAME) || name.equals("nelua.json")) return false;
        return true;
    }

    private String read(String path, int limit) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes(path, limit))).toString();
    }

    private byte[] bytes(String path, int limit) throws IOException {
        checkCancelled();
        return readLimited(assets.open(path), limit);
    }

    static byte[] readLimited(InputStream source, int limit) throws IOException {
        try (InputStream input = source) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] block = new byte[8192];
            while (true) {
                int remaining = limit - bytes.size();
                int n = input.read(block, 0, Math.min(block.length, remaining + 1));
                checkCancelled();
                if (n < 0) break;
                if (n == 0 || n > remaining) throw new IOException("Invalid asset size");
                bytes.write(block, 0, n);
            }
            return bytes.toByteArray();
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Asset read cancelled");
    }
}
