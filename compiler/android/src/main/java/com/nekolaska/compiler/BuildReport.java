package com.nekolaska.compiler;

import com.nekolaska.language.PhoneBundle;

/** Product builds observe one compilation only. No replay, profiling or shadow selection. */
final class BuildReport {
    private BuildReport() {}

    static String vm(PhoneBundle.VmBuild vm) {
        return "\nVM 编译 " + vm.compiled() + "，复用 " + vm.reused()
                + (vm.reused() > 0 ? "（省绑定与发射）" : "") + "\n总耗时 " + duration(vm.totalNanos())
                + "\n缓存查询 " + duration(vm.lookupNanos()) + "\n绑定 " + duration(vm.bindNanos())
                + "\n发射 " + duration(vm.emitNanos());
    }

    static void mixed(StringBuilder out, MixedPack.Result result, int whole, boolean automatic, boolean java) {
        var lua = result.lua();
        // Normal builds route every VM-only module through the cache, including misses
        // and late dependency demotions. Companions bypass it and count separately.
        int vm = lua.compiled() + lua.reused();
        int selected = whole + lua.partialModules();
        out.append("\nLua AOT 覆盖 ").append(selected).append('/').append(selected + vm)
                .append(" 个模块\n整模块 ").append(whole)
                .append("\n部分模块 ").append(lua.partialModules())
                .append("（提取 ").append(lua.extractedFunctions()).append(" 个函数）")
                .append("\n纯 VM ").append(vm);
        out.append("\nLua 编译 ").append(duration(lua.totalNanos()));
        if (java) out.append("\nJava 编译 ").append(duration(result.javaNanos()));
        out.append("\nVM 复用 ").append(result.vmReused());
        if (result.vmReused() > 0) out.append(automatic ? "（仅省发射）" : "（省绑定与发射）");
        if (result.dex() != null) {
            out.append(result.dexReused() ? "\nD8 复用（Class 输入未变）" : "\nD8 已编译")
                    .append("  ").append(duration(result.dexNanos()))
                    .append("\n").append(java && selected > 0 ? "合并 DEX " : java ? "Java DEX " : "DEX ")
                    .append(result.dex().length).append(" B");
        }
        if (selected > 0) out.append("\n运行收益未知，需与同工程全 VM 实测对照");
    }

    private static String duration(long nanos) {
        if (nanos == 0) return "0 ms";
        return nanos < 1_000_000 ? "<1 ms" : nanos / 1_000_000 + " ms";
    }
}
