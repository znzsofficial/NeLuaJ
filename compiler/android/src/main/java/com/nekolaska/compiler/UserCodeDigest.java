package com.nekolaska.compiler;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.TreeSet;

/** Portable identity for emitted code only. APK signing, template DEX numbering and assets are irrelevant. */
final class UserCodeDigest {
    private UserCodeDigest() {}

    static String compute(Map<String, byte[]> assets, byte[] dex, Map<String,byte[]> nativeLibraries) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        digest.update("nelua-code-v1\0".getBytes(StandardCharsets.US_ASCII));
        entry(digest, "assets/modules.list", assets.get("assets/modules.list"));
        if (assets.containsKey("assets/nelua.classes"))
            entry(digest, "assets/nelua.classes", assets.get("assets/nelua.classes"));
        var chunks = new TreeSet<String>();
        for (String name : assets.keySet()) if (name.endsWith(".luac")) chunks.add(name);
        for (String name : chunks) entry(digest, name, assets.get(name));
        if (dex != null) entry(digest, "user.dex", dex);
        for (String name : new TreeSet<>(nativeLibraries.keySet())) entry(digest, name, nativeLibraries.get(name));
        StringBuilder result = new StringBuilder(64);
        for (byte b : digest.digest()) {
            result.append(Character.forDigit((b & 255) >>> 4, 16));
            result.append(Character.forDigit(b & 15, 16));
        }
        return result.toString();
    }

    private static void entry(MessageDigest digest, String name, byte[] data) {
        // Compiler-owned paths are ASCII and never contain NUL. Length is unsigned big endian.
        digest.update(name.getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) 0);
        for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (data.length >>> shift));
        digest.update(data);
    }
}
