package com.nekolaska.apk

/** The four groups describe work order only. They carry no estimate of time remaining. */
internal class PackTimeline(private val clock: () -> Long) {
    enum class Group(val title: String) {
        CHECK("检查工程"), CODE("编译代码"), MERGE("合并资源"), SIGN("签名与验证")
    }

    private val PackStep.group get() = when (this) {
        PackStep.SNAPSHOT, PackStep.CONFIG, PackStep.TEMPLATE -> Group.CHECK
        PackStep.COMPILE -> Group.CODE
        PackStep.MERGE -> Group.MERGE
        PackStep.SIGN, PackStep.VERIFY, PackStep.PUBLISH -> Group.SIGN
    }
    private val elapsed = linkedMapOf<PackStep, Long>()
    private var started = 0L
    private var active: PackStep? = null
    val current get() = active?.group
    val last get() = active?.group ?: elapsed.keys.lastOrNull()?.group

    fun change(next: PackStep?) {
        val now = clock()
        active?.let { elapsed[it] = (now - started).coerceAtLeast(0) }
        active = next
        started = now
    }

    fun elapsed(group: Group): Long {
        val previous = elapsed.entries.sumOf { if (it.key.group == group) it.value else 0L }
        return previous + if (group == current) (clock() - started).coerceAtLeast(0) else 0L
    }

    /** Only public step durations can accompany a verified receipt across a process restart. */
    fun completedTimes(): LongArray? {
        if (active != null || elapsed.size != PackStep.entries.size) return null
        return LongArray(PackStep.entries.size) { elapsed.getValue(PackStep.entries[it]) }
    }

    fun restore(times: LongArray?) {
        if (times == null || times.size != PackStep.entries.size || active != null || elapsed.isNotEmpty()) return
        if (times.any { it !in 0L..Long.MAX_VALUE / times.size }) return
        for (step in PackStep.entries) elapsed[step] = times[step.ordinal]
    }

    fun log(): String = buildString {
        elapsed.forEach { (step, ms) -> append("${step.title}  $ms ms\n") }
        active?.let { append("${it.title}…") }
    }.trimEnd()
}
