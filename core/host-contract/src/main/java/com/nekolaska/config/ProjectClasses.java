package com.nekolaska.config;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Compiler-owned inventory. Only exact binary names, never packages or arbitrary descriptors. */
public final class ProjectClasses {
    public static final String ASSET = "nelua.classes";
    public static final int MAX_CLASSES = 256;
    public static final int MAX_NAME = 240;
    private static final Pattern NAME = Pattern.compile(
            "(?:[A-Za-z_][A-Za-z_0-9]*\\.)+[A-Za-z_][A-Za-z_0-9]*(?:\\$[A-Za-z_0-9]+)*");
    private static final Pattern RESERVED = Pattern.compile(
            "(?:java|javax|android|androidx|dalvik|kotlin|kotlinx|sun|libcore"
            + "|com\\.(?:android|nekolaska|androlua|google)|org\\.(?:luajvm|eclipse|xml|xmlpull|json|w3c))\\.");
    private static final String LAMBDA = "$$ExternalSyntheticLambda";

    private ProjectClasses() {}

    public static boolean accepts(String name) {
        return name != null && name.length() <= MAX_NAME && NAME.matcher(name).matches()
                && !RESERVED.matcher(name).lookingAt();
    }

    /** D8 verbose names are inventory-only. Never accept these as source or library inputs. */
    public static String lambdaOwner(String name) {
        int split = name.indexOf(LAMBDA);
        if (split <= 0 || name.length() > MAX_NAME || split + LAMBDA.length() == name.length()) return null;
        for (int i = split + LAMBDA.length(); i < name.length(); i++) {
            if (name.charAt(i) < '0' || name.charAt(i) > '9') return null;
        }
        String owner = name.substring(0, split);
        return accepts(owner) ? owner : null;
    }

    private static void verify(Set<String> names) throws IOException {
        for (String name : names) {
            if (accepts(name)) continue;
            String owner = lambdaOwner(name);
            if (owner == null || !names.contains(owner)) throw new IOException("Invalid project class: " + name);
        }
    }

    /** The absence of this asset denotes a project with no Java classes. */
    public static byte[] encode(Set<String> descriptors) throws IOException {
        if (descriptors.isEmpty() || descriptors.size() > MAX_CLASSES)
            throw new IOException("Invalid project class count");
        var names = new TreeSet<String>();
        for (String descriptor : descriptors) {
            if (descriptor == null || descriptor.length() > MAX_NAME + 2
                    || !descriptor.startsWith("L") || !descriptor.endsWith(";") || descriptor.contains("."))
                throw new IOException("Invalid project class descriptor");
            String name = descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
            if (!names.add(name)) throw new IOException("Duplicate project class: " + name);
        }
        verify(names);
        return (String.join("\n", names) + "\n").getBytes(StandardCharsets.US_ASCII);
    }

    public static Set<String> read(InputStream source) throws IOException {
        var names = new TreeSet<String>();
        var input = new BufferedInputStream(source);
        var line = new StringBuilder();
        for (int c; (c = input.read()) != -1;) {
            if (names.size() >= MAX_CLASSES) throw new IOException("Too many project classes");
            if (c == '\n') {
                String name = line.toString();
                if (!names.add(name)) throw new IOException("Duplicate project class: " + name);
                line.setLength(0);
            } else {
                if (c > 127 || line.length() >= MAX_NAME) throw new IOException("Invalid project class name");
                line.append((char) c);
            }
        }
        if (names.isEmpty() || line.length() != 0) throw new IOException("Incomplete project class inventory");
        verify(names);
        return Collections.unmodifiableSet(names);
    }
}
