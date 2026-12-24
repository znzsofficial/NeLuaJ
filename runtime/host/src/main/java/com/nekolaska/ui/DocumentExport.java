package com.nekolaska.ui;

import com.nekolaska.host.LuaTaskHost.Reply;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/** Single-use text, owned by the request that opened the system save dialog. */
final class DocumentExport {
    static final int MAX_BYTES = 256 * 1024;
    private final Reply owner;
    private final byte[] bytes;
    private final AtomicReference<Runnable> release = new AtomicReference<>();
    private static final Runnable CANCELLED = () -> {};

    private DocumentExport(Reply owner, byte[] bytes) {
        this.owner = owner;
        this.bytes = bytes;
    }

    static DocumentExport prepare(String name, String text, Reply owner) {
        if (name.length() > 128 || name.trim().isEmpty() || name.equals(".") || name.equals("..") ||
                name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.chars().anyMatch(Character::isISOControl)) {
            owner.success(null, "arguments");
            return null;
        }
        if (text.length() <= MAX_BYTES) {
            try {
                var buffer = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
                if (buffer.remaining() <= MAX_BYTES) {
                    byte[] data = new byte[buffer.remaining()];
                    buffer.get(data);
                    return new DocumentExport(owner, data);
                }
            } catch (CharacterCodingException invalid) {
                owner.success(null, "encoding");
                return null;
            }
        }
        owner.success(null, "limit");
        return null;
    }

    boolean start(Reply reply, Runnable cancel) {
        return owner == reply && owner.isActive() && release.compareAndSet(null, cancel);
    }

    void cancel() {
        Runnable stop = release.getAndSet(CANCELLED);
        if (stop != null && stop != CANCELLED) stop.run();
    }

    interface Destination { OutputStream open() throws IOException; }

    void write(Destination destination) {
        if (!active()) return;
        String failure = null;
        try (OutputStream out = destination.open()) {
            for (int i = 0; i < bytes.length; i += 8192) {
                if (!active()) return;
                out.write(bytes, i, Math.min(8192, bytes.length - i));
            }
        } catch (SecurityException denied) {
            failure = "denied";
        } catch (IOException | RuntimeException error) {
            failure = "unavailable";
        }
        // Some providers only report failure on close.
        if (release.getAndSet(CANCELLED) == CANCELLED || !owner.isActive()) return;
        if (failure == null) owner.success(true);
        else owner.success(null, failure);
    }

    private boolean active() { return release.get() != CANCELLED && owner.isActive(); }
}
