package com.nekolaska.apk

import com.nekolaska.language.RunDiagnostic

internal enum class PackStep(val title: String) {
    SNAPSHOT("读取工程快照"), CONFIG("检查工程配置"), TEMPLATE("准备运行模板"),
    COMPILE("编译模块"), MERGE("合并应用资源"), SIGN("签名 APK"), VERIFY("校验 APK"), PUBLISH("保存 APK")
}

/** Main-thread transitions; confirmation grants exactly one run of this snapshot. */
internal class PackFlow {
    private enum class State { READING, CONFIRMING, BUILDING, CANCELLING, DONE }
    private var state = State.READING
    var step = PackStep.SNAPSHOT
        private set

    fun advance(next: PackStep): Boolean {
        if (next.ordinal != step.ordinal + 1) return false
        if (state != (if (next == PackStep.CONFIG) State.READING else State.BUILDING)) return false
        step = next
        return true
    }

    fun confirm(): Boolean {
        if (state != State.READING || step != PackStep.CONFIG) return false
        state = State.CONFIRMING
        return true
    }

    fun accept(): Boolean {
        if (state != State.CONFIRMING) return false
        state = State.BUILDING
        return true
    }

    fun cancel(): Boolean {
        if (state == State.DONE || state == State.CANCELLING) return false
        state = State.CANCELLING
        return true
    }

    fun complete() { state = State.DONE }

    fun failure(error: RunDiagnostic): String = "${step.title}\n${error.message()}" +
        recoveryHint(error, step == PackStep.CONFIG && state == State.READING)
}
