package org.luajvm.lib;

import java.nio.file.Path;

final class ExecutableDirectory {
    static String expand(String path) {
        if (path.indexOf(PackageLib.LUA_EXEC_DIR) < 0) return path;
        return path.replace(PackageLib.LUA_EXEC_DIR, executableDirectory());
    }

    private static String executableDirectory() {
        String command = ProcessHandle.current().info().command().orElse("");
        if (!command.isEmpty()) {
            try {
                Path parent = Path.of(command).toAbsolutePath().getParent();
                if (parent != null) return parent.toString();
            } catch (Exception ignored) {
            }
        }
        return Path.of(".").toAbsolutePath().normalize().toString();
    }
}
