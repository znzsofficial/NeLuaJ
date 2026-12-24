package com.nekolaska.apk

import com.nekolaska.config.ModuleSelection
import com.nekolaska.config.ProjectConfig
import com.nekolaska.compiler.PhoneBuild
import com.nekolaska.language.RunDiagnostic

internal fun platformSummary(config: ProjectConfig): String {
    val direction = when (config.orientation) {
        "portrait" -> "竖屏"
        "landscape" -> "横屏"
        else -> "跟随系统"
    }
    val edge = when {
        config.edgeToEdge -> "已请求全面屏"
        config.targetSdk >= 35 -> "系统可能强制全面屏"
        else -> "默认窗口"
    }
    return "最低 API ${config.minSdk}，目标 API ${config.targetSdk}\n页面方向：$direction，$edge"
}

internal fun compilationPlan(selection: ModuleSelection): String = when (PhoneBuild.effectiveMode(selection)) {
    ModuleSelection.Mode.VM -> if (selection.automatic()) "全 VM（当前 IDE 未内置 D8）" else "全 VM"
    ModuleSelection.Mode.EXPLICIT -> {
        require(PhoneBuild.hasD8()) { "指定 AOT 模块需要内置 D8 的 IDE" }
        "指定 ${selection.paths.size} 个模块使用 AOT"
    }
    ModuleSelection.Mode.AUTO -> "自动选择 AOT 模块，其余使用 VM"
    ModuleSelection.Mode.OWNER_AUTO -> "原生页面自动 AOT，其余使用 VM"
}

internal fun recoveryHint(error: RunDiagnostic, checkingConfig: Boolean): String = when {
    error.module() != null -> "\n\n源码位置  ${error.module()}:${error.line()}"
    checkingConfig -> "\n\n工程配置  nelua.json 及其引用文件"
    else -> ""
}
