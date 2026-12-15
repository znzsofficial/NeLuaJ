package com.nekolaska.language;

import org.luajvm.core.LuaClosure;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaChunk;
import org.luajvm.vm.LuaPlatform;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Compile a validated IDE snapshot on the phone. No libraries, module execution or filesystem search. */
public final class PhoneBundle {
    private PhoneBundle() {}

    public static Map<String, byte[]> compile(Map<String, byte[]> snapshot) throws IOException {
        Map<String,byte[]> apk = new LinkedHashMap<>();
        Set<String> modules = new HashSet<>();
        StringBuilder index = new StringBuilder();
        int remaining = 2097152;
        var globals = LuaPlatform.bareGlobals();
        try {
            for (String path : new TreeSet<>(snapshot.keySet())) {
                byte[] bytes = snapshot.get(path);
                if (RunSnapshot.asset(path)) {
                    apk.put(path.equals("nelua.json") ? "assets/nelua.json" : path, bytes);
                    continue;
                }
                if (!path.endsWith(".lua") || path.startsWith("assets/") ||
                        path.length() > 240 || !path.matches("[A-Za-z_][A-Za-z_0-9]*(/[A-Za-z_][A-Za-z_0-9]*)*\\.lua"))
                    throw new IOException("Invalid source: " + path);
                String name = path.substring(0, path.length() - 4).replace('/', '.');
                if (name.endsWith(".init")) name = name.substring(0, name.length() - 5);
                if (!modules.add(name)) throw new IOException("Duplicate module: " + name);
                try {
                    LuaClosure fn = (LuaClosure) globals.loadBytes(bytes, "@" + path, "t", globals).arg1();
                    byte[] chunk = LuaChunk.dump(fn.p, false);
                    if (chunk.length > 131072 || (remaining -= chunk.length) < 0)
                        throw new IOException("Bytecode limit: " + path);
                    apk.put("assets/" + path + "c", chunk);
                    index.append(path).append('\n');
                } catch (LuaError | StackOverflowError e) {
                    throw new IOException(path + ": " + e.getMessage(), e);
                }
            }
        } finally { globals.close(); }
        if (!modules.contains("main")) throw new IOException("Missing main.lua");
        apk.put("assets/modules.list", index.toString().getBytes(StandardCharsets.US_ASCII));
        return Collections.unmodifiableMap(apk);
    }
}
