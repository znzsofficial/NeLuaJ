package org.luajvm.lib;

final class ExecutableDirectory {
    // Windows-only Lua path substitution does not apply on Android.
    static String expand(String path) { return path; }
}
