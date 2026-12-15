package com.nekolaska.ui;

import com.nekolaska.modules.ModuleBundle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Bounded UTF-8 reader for both editor snapshots and packaged assets. */
final class ProjectText {
    private final ModuleBundle.Assets assets;

    ProjectText(ModuleBundle.Assets assets) { this.assets = assets; }

    String configuration() throws IOException { return read("nelua.json", 65536); }

    String asset(String path) throws IOException {
        if (!valid(path)) throw new IllegalArgumentException("Invalid asset path");
        return read(path, 256 * 1024);
    }

    // RunSnapshot.asset uses the project-relative "assets/" prefix. The standalone
    // Android host has no compiler dependency and receives only the relative name.
    private static boolean valid(String path) {
        if (path.isEmpty() || path.length() > 240 - "assets/".length()) return false;
        String name = path.toLowerCase(Locale.ROOT);
        if (name.endsWith(".lua") || name.endsWith(".luac") || name.equals("modules.list")
                || name.equals("nelua.manifest") || name.equals("nelua.json")) return false;
        for (String part : name.split("/", -1)) {
            if (part.isEmpty() || part.startsWith(".") || part.endsWith(".") || part.endsWith(" ")) return false;
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (Character.isISOControl(c) || "\\:*?\"<>|".indexOf(c) >= 0) return false;
            }
        }
        return true;
    }

    private String read(String path, int limit) throws IOException {
        checkCancelled();
        try (InputStream input = assets.open(path)) {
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
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        }
    }

    private static void checkCancelled() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Asset read cancelled");
    }
}
