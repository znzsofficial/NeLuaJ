package com.nekolaska.files;

import com.nekolaska.host.LuaTaskHost;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

/**
 * One page's requests. The host owns the private root and its ancestors.
 * All pages share a bounded serial I/O lane so quota checks, writes and
 * deletes are ordered. No process-external writer may mutate this tree.
 */
public final class AppFiles implements LuaTaskHost.Operations, AutoCloseable {
    private static final int FILE_BYTES = 1024 * 1024, MAX_ENTRIES = 1024, DEPTH = 16;
    private static final long TOTAL_BYTES = 16L * FILE_BYTES;
    private static final String STAGE = ".nelua-stage-";
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), r -> {
                Thread thread = new Thread(r, "NeLua-AppFiles");
                thread.setDaemon(true);
                return thread;
            });
    private final Path root;
    private final Set<Job> live = new HashSet<>();
    private boolean closed;

    public AppFiles(File root) {
        this.root = root.toPath().toAbsolutePath().normalize();
        if (this.root.getParent() == null) throw new IllegalArgumentException("Expected private app directory");
    }

    private static final class Problem extends IOException {
        Problem(String reason) { super(reason); }
    }

    @Override public Runnable register(String key, Object[] args, LuaTaskHost.Reply reply) {
        Objects.requireNonNull(reply);
        String reason;
        try {
            Job job = new Job(key, args, reply);
            synchronized (live) {
                if (closed) reason = "closed";
                else {
                    live.add(job);
                    try {
                        IO.execute(job);
                        return job::cancel;
                    } catch (RejectedExecutionException full) {
                        live.remove(job);
                        reason = "busy";
                    }
                }
            }
        } catch (Problem failure) { reason = failure.getMessage(); }
        if (reply.isActive()) reply.success(null, reason);
        return () -> {};
    }

    @Override public void close() {
        synchronized (live) {
            closed = true;
            for (Job job : live) IO.remove(job);
            live.clear();
        }
    }

    private final class Job implements Runnable {
        final LuaTaskHost.Reply reply;
        final String key;
        final String[] parts;
        final Object payload;
        int entriesLeft;
        long bytesLeft;

        Job(String key, Object[] args, LuaTaskHost.Reply reply) throws Problem {
            this.key = key;
            this.reply = reply;
            if (key == null || args == null || args.length < 1 || !(args[0] instanceof String path))
                throw new Problem("arguments");
            switch (key) {
                case "appfile.write" -> {
                    if (args.length != 2 || !(args[1] instanceof String text)) throw new Problem("arguments");
                    if (text.length() > FILE_BYTES) throw new Problem("limit");
                    payload = text;
                }
                case "appfile.writeBytes" -> {
                    if (args.length != 2 || !(args[1] instanceof byte[] bytes)) throw new Problem("arguments");
                    if (bytes.length > FILE_BYTES) throw new Problem("limit");
                    payload = bytes.clone();
                }
                case "appfile.read", "appfile.readBytes", "appfile.delete", "appfile.list", "appfile.exists" -> {
                    if (args.length != 1) throw new Problem("arguments");
                    payload = null;
                }
                default -> throw new Problem("arguments");
            }
            if (path.length() > 240 || !UTF_8.newEncoder().canEncode(path)) throw new Problem("path");
            parts = path.isEmpty() && key.equals("appfile.list") ? new String[0] : path.split("/", -1);
            if (parts.length > DEPTH) throw new Problem("path");
            for (String part : parts) {
                if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ") ||
                        part.indexOf('\\') >= 0 || part.indexOf(':') >= 0 ||
                        part.regionMatches(true, 0, STAGE, 0, STAGE.length()) ||
                        part.getBytes(UTF_8).length > 255) throw new Problem("path");
                for (int i=0; i<part.length(); i++)
                    if (Character.isISOControl(part.charAt(i))) throw new Problem("path");
            }
        }

        void cancel() {
            synchronized (live) {
                if (live.remove(this)) IO.remove(this);
            }
        }

        void check() {
            if (!reply.isActive()) throw new CancellationException();
            synchronized (live) {
                if (!live.contains(this)) throw new CancellationException();
            }
        }

        @Override public void run() {
            Object result = null;
            String reason = null;
            boolean deliver;
            try {
                check();
                result = perform();
            } catch (CancellationException cancelled) { return; }
            catch (Problem e) { reason = e.getMessage(); }
            catch (CharacterCodingException e) { reason = "encoding"; }
            catch (NoSuchFileException e) { reason = "missing"; }
            catch (InvalidPathException e) { reason = "path"; }
            catch (IOException | SecurityException | DirectoryIteratorException | UnsupportedOperationException e) {
                reason = "io";
            } finally {
                synchronized (live) { deliver = live.remove(this); }
            }
            if (deliver && reply.isActive()) {
                if (reason == null) reply.success(result);
                else reply.success(null, reason);
            }
        }

        Object perform() throws IOException {
            BasicFileAttributes attr = inspect(root);
            if (attr != null && !attr.isDirectory()) throw new Problem("path");
            if (attr == null && (payload != null || parts.length == 0)) {
                Files.createDirectories(root);
                attr = inspect(root);
            }
            Path path = root;
            int missing = 0;
            for (String part : parts) {
                if (attr != null && !attr.isDirectory()) throw new Problem("path");
                path = path.resolve(part);
                attr = attr == null ? null : inspect(path);
                if (attr == null) missing++;
            }
            if (key.equals("appfile.exists")) return attr != null;
            if (attr == null && payload == null) throw new Problem("missing");
            if (key.equals("appfile.list")) {
                if (!attr.isDirectory()) throw new Problem("path");
                var names = new ArrayList<String>();
                try (var entries = Files.newDirectoryStream(path)) {
                    int count = 0;
                    for (Path entry : entries) {
                        check();
                        if (++count > MAX_ENTRIES) throw new Problem("limit");
                        String name = entry.getFileName().toString();
                        if (!name.startsWith(STAGE) && !Files.isSymbolicLink(entry)) names.add(name);
                    }
                }
                Collections.sort(names);
                return names.toArray(new String[0]);
            }
            if (attr != null && attr.isDirectory()) throw new Problem("directory");
            if (payload != null) {
                ByteBuffer data = payload instanceof byte[] bytes ? ByteBuffer.wrap(bytes)
                        : UTF_8.newEncoder().encode(CharBuffer.wrap((String)payload));
                if (data.remaining() > FILE_BYTES) throw new Problem("limit");
                entriesLeft = MAX_ENTRIES - missing;
                bytesLeft = TOTAL_BYTES - data.remaining();
                count(root, path, 0);
                write(path, data);
                return true;
            }
            if (key.equals("appfile.delete")) {
                check();
                Files.delete(path);
                return true;
            }
            try (var channel = Files.newByteChannel(path, StandardOpenOption.READ, NOFOLLOW_LINKS)) {
                long size = channel.size();
                if (size > FILE_BYTES) throw new Problem("limit");
                ByteBuffer data = ByteBuffer.allocate((int)size);
                while (data.hasRemaining()) {
                    check();
                    if (channel.read(data) < 0) throw new Problem("io");
                }
                if (key.equals("appfile.readBytes")) return data.array();
                data.flip();
                return UTF_8.newDecoder().decode(data).toString();
            }
        }

        void count(Path dir, Path replacing, int depth) throws IOException {
            if (depth > DEPTH) throw new Problem("limit");
            try (var entries = Files.newDirectoryStream(dir)) {
                for (Path entry : entries) {
                    check();
                    if (--entriesLeft < 0) throw new Problem("limit");
                    BasicFileAttributes attr = Files.readAttributes(entry, BasicFileAttributes.class, NOFOLLOW_LINKS);
                    if (attr.isDirectory()) count(entry, replacing, depth + 1);
                    else if (!entry.equals(replacing) && (bytesLeft -= attr.size()) < 0) throw new Problem("limit");
                }
            }
        }

        void write(Path path, ByteBuffer data) throws IOException {
            Path stage = Files.createTempFile(root, STAGE, ".tmp");
            try {
                try (var channel = Files.newByteChannel(stage, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                    while (data.hasRemaining()) {
                        check();
                        channel.write(data);
                    }
                }
                check();
                Files.createDirectories(path.getParent());
                check();
                Files.move(stage, path, ATOMIC_MOVE, REPLACE_EXISTING);
            } finally { Files.deleteIfExists(stage); }
        }
    }

    private static BasicFileAttributes inspect(Path path) throws IOException {
        try {
            var attr = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!attr.isDirectory() && !attr.isRegularFile()) throw new Problem("path");
            return attr;
        } catch (NoSuchFileException missing) { return null; }
    }
}
