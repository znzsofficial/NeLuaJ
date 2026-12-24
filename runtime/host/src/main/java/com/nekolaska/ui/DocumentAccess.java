package com.nekolaska.ui;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;

/** Selection belongs to the originating page. An identical URI picked again has new content. */
final class DocumentAccess implements AutoCloseable {
    private final LinkedHashMap<String, Long> selected = new LinkedHashMap<>();
    private final List<Read> active = new ArrayList<>();
    private long revision;
    private boolean closed;

    boolean remember(String uri) {
        if (uri == null || !uri.startsWith("content://") || uri.length() > 8192) return false;
        List<Read> revoked;
        synchronized (this) {
            if (closed) return false;
            Long old = selected.remove(uri);
            if (selected.size() == 16) old = selected.remove(selected.keySet().iterator().next());
            selected.put(uri, ++revision);
            if (old == null) return true;
            revoked = revoke(old);
        }
        for (Read read : revoked) read.cancel.run();
        return true;
    }

    synchronized long id(String uri) { return selected.getOrDefault(uri, 0L); }

    synchronized String lookup(long id) {
        for (var entry : selected.entrySet()) if (entry.getValue() == id) return entry.getKey();
        return null;
    }

    /** A stream can outlive selection. Claim the result only if its revision
     * still belongs to the page, even when a provider ignores cancellation. */
    final class Read {
        private final long id;
        private final Runnable cancel;
        final String uri;

        private Read(long id, String uri, Runnable cancel) {
            this.id = id;
            this.uri = uri;
            this.cancel = cancel;
        }

        boolean finish() {
            synchronized (DocumentAccess.this) { return active.remove(this); }
        }
    }

    synchronized Read begin(long id, Runnable cancel) {
        String uri = lookup(id);
        if (uri == null) throw new SecurityException("Document no longer selected");
        Read read = new Read(id, uri, cancel);
        active.add(read);
        return read;
    }

    private List<Read> revoke(long id) {
        List<Read> revoked = new ArrayList<>();
        for (Read read : active) if (read.id == id) revoked.add(read);
        active.removeAll(revoked);
        return revoked;
    }

    static String text(InputStream input) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(
                ByteBuffer.wrap(ProjectText.readLimited(input, 256 * 1024))).toString();
    }

    @Override public void close() {
        List<Read> revoked;
        synchronized (this) {
            closed = true;
            selected.clear();
            revoked = new ArrayList<>(active);
            active.clear();
        }
        // Do not hold the selection lock while cancelling or closing provider streams.
        for (Read read : revoked) read.cancel.run();
    }
}
