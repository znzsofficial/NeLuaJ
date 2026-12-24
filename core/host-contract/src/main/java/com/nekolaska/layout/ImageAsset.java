package com.nekolaska.layout;

import java.io.IOException;
import java.util.Locale;

/** Project asset names and bounded bitmap sampling. Document URIs are never asset names. */
public final class ImageAsset {
    private ImageAsset() {}
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    public static final int MAX_IMAGES = 16;
    public static final int MAX_PIXELS = 512 * 512;
    public static final int PHOTO_PIXELS = 1024 * 1024;

    public interface Source {
        byte[] read(String path) throws IOException;
    }

    public static boolean valid(String path) {
        if (path == null || !path.startsWith("assets/") || !validRelativePath(path.substring(7))) return false;
        String name = path.toLowerCase(Locale.ROOT);
        return name.endsWith(".png") || name.endsWith(".webp") || name.endsWith(".jpg") ||
                name.endsWith(".jpeg");
    }

    public static boolean validRelativePath(String path) {
        if (path.isEmpty() || path.length() > 240 - "assets/".length()) return false;
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.startsWith(".") || part.endsWith(".") || part.endsWith(" ")) return false;
            for (int i = 0; i < part.length(); i++) {
                char c = part.charAt(i);
                if (Character.isISOControl(c) || "\\:*?\"<>|".indexOf(c) >= 0) return false;
            }
        }
        return true;
    }

    public static int sample(int width, int height) throws IOException {
        return sample(width, height, MAX_PIXELS);
    }

    public static int sample(int width, int height, int pixels) throws IOException {
        if (pixels < 1 || pixels > PHOTO_PIXELS) throw new IOException("Invalid decode budget");
        if (width < 1 || height < 1 || width > 16384 || height > 16384 ||
                (long) width * height > 64L * 1024 * 1024) throw new IOException("Invalid image dimensions");
        int step = 1;
        while (((width + step - 1) / step) * ((height + step - 1) / step) > pixels ||
                Math.max(width, height) > step * 2048) step *= 2;
        return step;
    }
}
