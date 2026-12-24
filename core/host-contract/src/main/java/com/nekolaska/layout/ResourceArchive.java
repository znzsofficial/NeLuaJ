package com.nekolaska.layout;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One deterministic, bounded asset for the editor and packaged runtime. No filesystem extraction. */
public final class ResourceArchive {
    public final ResourceCatalog catalog;
    public final byte[] bytes;

    private ResourceArchive(ResourceCatalog catalog, byte[] bytes) {
        this.catalog = catalog;
        this.bytes = bytes;
    }
    public static final String NAME = "nelua.values";
    private static final int MAGIC = 0x4e525301;
    public static final int MAX_FILES = 128;

    public static ResourceArchive pack(Map<String,byte[]> files, Set<String> available) throws IOException {
        if (files.size() > MAX_FILES) throw new IllegalArgumentException("资源表超过 128 个");
        ResourceCatalog catalog = ResourceCatalog.parse(files);
        for (String path : catalog.images())
            if (!available.contains(path)) throw new IllegalArgumentException("缺少图片：" + path);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(MAGIC);
        out.writeInt(files.size());
        for (String path : new TreeSet<>(files.keySet())) {
            byte[] data = files.get(path);
            out.writeByte(path.length());
            out.writeBytes(path); // Catalog paths are ASCII.
            out.writeInt(data.length);
            out.write(data);
        }
        return new ResourceArchive(catalog, bytes.toByteArray());
    }

    public static ResourceCatalog read(InputStream input) throws IOException {
        DataInputStream in = new DataInputStream(input);
        if (in.readInt() != MAGIC) throw new IOException("Unsupported resource format");
        int count = in.readInt(), remaining = ResourceCatalog.MAX_TOTAL;
        if (count < 0 || count > MAX_FILES) throw new IOException("Invalid resource count");
        Map<String,byte[]> files = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            byte[] name = new byte[in.readUnsignedByte()];
            in.readFully(name);
            String path = new String(name, StandardCharsets.US_ASCII);
            int length = in.readInt();
            if (!ResourceCatalog.accepts(path) || files.containsKey(path) || length < 0 ||
                    length > ResourceCatalog.MAX_FILE || (remaining -= length) < 0)
                throw new IOException("Invalid resource entry: " + path);
            byte[] data = new byte[length];
            in.readFully(data);
            files.put(path, data);
        }
        if (in.read() != -1) throw new IOException("Trailing resource data");
        return ResourceCatalog.parse(files);
    }
}
