package com.nekolaska.ui;

import android.app.Application;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import org.json.JSONObject;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One immutable application image. A Runner session never replaces another page's modules. */
final class LuaProject {
    final LuaRuntime runtime;
    final Map<String,String> pages, endpoints;
    final boolean trustedJava;
    final String session, preferences;
    final ProjectText text;

    static LuaProject packaged(Application app) throws Exception {
        ModuleBundle.Assets assets = app.getAssets()::open;
        return new LuaProject(app, ModuleBundle.packaged(assets), assets, false);
    }

    static LuaProject editor(Application app, Map<String,byte[]> snapshot) throws Exception {
        Map<String,byte[]> resources = new HashMap<>(), sources = new HashMap<>();
        for (Map.Entry<String,byte[]> entry : snapshot.entrySet()) {
            String path = entry.getKey();
            if (path.startsWith("assets/")) resources.put(path.substring(7), entry.getValue());
            else if (path.endsWith(".lua")) sources.put(path, entry.getValue());
        }
        if (snapshot.containsKey("nelua.json")) resources.put("nelua.json", snapshot.get("nelua.json"));
        ModuleBundle bundle = new ModuleBundle(path -> new ByteArrayInputStream(sources.get(path)),
                sources.keySet().toArray(new String[0]));
        return new LuaProject(app, bundle, path -> {
            byte[] raw = resources.get(path);
            if (raw == null) throw new FileNotFoundException(path);
            return new ByteArrayInputStream(raw);
        }, true);
    }

    private LuaProject(Application app, ModuleBundle modules, ModuleBundle.Assets assets, boolean editor)
            throws Exception {
        text = new ProjectText(assets);
        JSONObject config;
        try { config = new JSONObject(text.configuration()); }
        catch (FileNotFoundException absent) { config = new JSONObject(); }
        pages = entries(config, "pages", false);
        endpoints = entries(config, "endpoints", true);
        Object java = config.opt("trustedJava");
        if (java != null && !(java instanceof Boolean))
            throw new IOException("nelua.json: trustedJava must be a boolean");
        trustedJava = Boolean.TRUE.equals(java);
        session = editor ? UUID.randomUUID().toString() : null;
        String id = config.optString("packageName", "default");
        preferences = editor ? "run-" + UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)) : null;
        runtime = new LuaRuntime(modules, app.getClassLoader());
    }

    private static Map<String,String> entries(JSONObject config, String section, boolean http) throws Exception {
        if (!config.has(section)) return Collections.emptyMap();
        JSONObject map = config.getJSONObject(section);
        if (map.length() > 128) throw new IOException("Too many " + section);
        Map<String,String> result = new HashMap<>();
        for (Iterator<String> it = map.keys(); it.hasNext();) {
            String name = it.next();
            if (name.isEmpty() || name.length() > 128 || !(map.get(name) instanceof String value))
                throw new IOException("Invalid " + section + " entry");
            if (http) {
                URI uri = new URI(value);
                if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                        uri.getUserInfo() != null || uri.getFragment() != null || value.length() > 2048)
                    throw new IOException("Expected HTTPS endpoint " + name);
            } else if (value.length() > 240 || !value.matches("[a-zA-Z_][a-zA-Z_0-9]*(\\.[a-zA-Z_][a-zA-Z_0-9]*)*"))
                throw new IOException("Expected module name for " + name);
            result.put(name, value);
        }
        return Collections.unmodifiableMap(result);
    }

}
