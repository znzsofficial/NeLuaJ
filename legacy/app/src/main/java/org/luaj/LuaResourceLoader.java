package org.luaj;

import java.io.IOException;
import java.io.InputStream;

/** Closes streams opened by Globals.loadfile after the chunk has been loaded. */
final class LuaResourceLoader {
    private LuaResourceLoader() {}

    static LuaValue loadOwned(Globals globals, InputStream stream, String chunkName, String mode,
                              LuaValue environment) throws IOException {
        try (stream) {
            return globals.load(stream, chunkName, mode, environment);
        }
    }
}
