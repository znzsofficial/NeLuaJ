package com.nekolaska.http;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Frozen before a cold request leaves its Lua state. No VM references or credentials in logs. */
public record HttpOptions(String endpoint, String method, Map<String,String> query,
                          Map<String,String> headers, String body) {
    public HttpOptions {
        query = Collections.unmodifiableMap(new LinkedHashMap<>(query));
        headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }

    public static HttpOptions invalid() {
        return new HttpOptions(null, null, Collections.emptyMap(), Collections.emptyMap(), null);
    }

    @Override public String toString() { return "HttpOptions[redacted]"; }
}
