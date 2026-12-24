package com.nekolaska.config;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable build request shared by the editor, runner and packager. */
public final class ModuleSelection {
    public enum Mode { VM, EXPLICIT, AUTO, OWNER_AUTO }
    public final Mode mode;
    public final List<String> paths;
    // An empty JVM list selects VM on both kinds of page. Keep thread ownership separate.
    public final boolean owner;

    private ModuleSelection(Mode mode, List<String> paths, boolean owner) {
        this.mode = mode;
        this.owner = owner;
        this.paths = Collections.unmodifiableList(new ArrayList<>(paths));
    }

    public static final ModuleSelection VM = new ModuleSelection(Mode.VM, Collections.emptyList(), false);
    private static final ModuleSelection OWNER_VM = new ModuleSelection(Mode.VM, Collections.emptyList(), true);

    /** An absent list opts into selection. An explicitly empty list forces the VM. */
    public static ModuleSelection forPage(boolean owner, boolean hasList, List<String> paths) {
        if (!hasList && !paths.isEmpty()) throw new IllegalArgumentException("Conflicting module selection");
        if (!hasList) return new ModuleSelection(owner ? Mode.OWNER_AUTO : Mode.AUTO, paths, owner);
        if (paths.isEmpty()) return owner ? OWNER_VM : VM;
        if (owner) throw new IllegalArgumentException("原生页面不能手动指定 JVM 模块，请移除 jvmModules 以自动选择安全模块，或使用空数组保留 VM");
        return new ModuleSelection(Mode.EXPLICIT, paths, false);
    }

    public boolean automatic() { return mode == Mode.AUTO || mode == Mode.OWNER_AUTO; }
}
