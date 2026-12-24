package com.nekolaska.http;

import java.net.MalformedURLException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Frozen wire inputs. The URL origin and path always come from the project endpoint. */
final class HttpRequestSpec {
    private static final int MAX_BODY = 256 * 1024;
    private static final int MAX_QUERY = 4096;
    private static final String HEX = "0123456789ABCDEF";
    final URL url;
    final Map<String, String> headers;
    final byte[] body; // null means GET; an empty array still means POST.

    private HttpRequestSpec(URL url, Map<String, String> headers, byte[] body) {
        this.url = url;
        this.headers = headers;
        this.body = body;
    }

    static HttpRequestSpec get(URL url) {
        return new HttpRequestSpec(url, Collections.emptyMap(), null);
    }

    static HttpRequestSpec prepare(URL base, HttpOptions options) throws CharacterCodingException, MalformedURLException {
        boolean post = "POST".equals(options.method());
        if ((!post && !"GET".equals(options.method())) || (!post && options.body() != null)
                || options.headers() == null || options.headers().size() > 8
                || options.query() == null || options.query().size() > 32)
            throw new IllegalArgumentException();

        var headers = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        for (var entry : options.headers().entrySet()) {
            String key = entry.getKey(), value = entry.getValue();
            if (!allowed(key) || value == null || value.length() > 1024 || headers.put(key, value) != null)
                throw new IllegalArgumentException();
            for (int i = 0; i < value.length(); i++) {
                if (value.charAt(i) < 32 || value.charAt(i) > 126) throw new IllegalArgumentException();
            }
        }
        byte[] payload = null;
        if (post) {
            headers.putIfAbsent("Content-Type", "text/plain; charset=utf-8");
            String text = options.body() == null ? "" : options.body();
            ByteBuffer bytes = utf8(text, MAX_BODY);
            payload = new byte[bytes.remaining()];
            bytes.get(payload);
        }

        var sorted = new TreeMap<String,String>();
        for (var entry : options.query().entrySet()) {
            if (entry.getKey() == null || entry.getKey().isEmpty() || entry.getKey().length() > MAX_QUERY)
                throw new IllegalArgumentException();
            sorted.put(entry.getKey(), entry.getValue());
        }
        var query = new StringBuilder();
        for (var entry : sorted.entrySet()) {
            if (query.length() > 0) query.append('&');
            encode(query, entry.getKey());
            query.append('=');
            encode(query, entry.getValue());
        }
        if (base != null && query.length() > 0) {
            String existing = base.getQuery();
            String separator = existing == null ? "?" : existing.isEmpty() ? "" : "&";
            base = new URL(base.toExternalForm() + separator + query);
        }
        return new HttpRequestSpec(base, headers, payload);
    }

    private static boolean allowed(String key) {
        if (key == null || key.length() > 32) return false;
        for (int i = 0; i < key.length(); i++) if (key.charAt(i) > 127) return false;
        return "Accept".equalsIgnoreCase(key) || "Accept-Language".equalsIgnoreCase(key)
                || "Authorization".equalsIgnoreCase(key) || "Content-Type".equalsIgnoreCase(key)
                || "X-Api-Key".equalsIgnoreCase(key);
    }

    private static ByteBuffer utf8(String text, int limit) throws CharacterCodingException {
        if (text == null || text.length() > limit) throw new IllegalArgumentException();
        var bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
        if (bytes.remaining() > limit) throw new IllegalArgumentException();
        return bytes;
    }

    private static void encode(StringBuilder out, String value) throws CharacterCodingException {
        ByteBuffer bytes = utf8(value, MAX_QUERY - out.length());
        while (bytes.hasRemaining()) {
            int b = bytes.get() & 255;
            if (b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z' || b >= '0' && b <= '9'
                    || b == '-' || b == '.' || b == '_' || b == '~') out.append((char) b);
            else out.append('%').append(HEX.charAt(b >>> 4)).append(HEX.charAt(b & 15));
            if (out.length() > MAX_QUERY) throw new IllegalArgumentException();
        }
    }
}
