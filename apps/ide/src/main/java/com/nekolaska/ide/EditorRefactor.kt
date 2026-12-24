package com.nekolaska.ide

internal fun EditorActivity.refactorProject() {
    val id = revision
    fun ready() = current(id) && !pane.hasComposingText() && !pane.text.isInBatchEdit
    if (!ready()) return note("请先完成当前输入")
    Form(this, "重定向 require", "预览",
        "请输入两个已存在的工程模块名，例如 app.tasks。只改写与原名完全一致的静态引用，保留引号。" +
            "跳过动态调用、同名歧义和无法确认作用域的文件。不会移动文件。",
        listOf(Input("原模块名"), Input("新模块名"))) { form, fields ->
        if (!ready()) return@Form form.error("编辑器已变化，请重新打开重构")
        val request = try { RequireRedirect(fields[0], fields[1]).request() }
        catch (e: IllegalArgumentException) { return@Form form.error(e.summary()) }
        form.close()
        val before = buffer()
        operation("查找静态 require") {
            val plan = session.preview(before, request).await()
            if (!ready()) return@operation
            if (plan.groups.isEmpty()) note("没有可安全重定向的静态 require")
            else ProjectEditPreview(this).show(plan, ::ready)
        }
    }
}
