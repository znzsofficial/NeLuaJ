package com.nekolaska.ide

import com.nekolaska.language.ApplicationModules

internal fun EditorActivity.renameExport() {
    val id = revision
    fun ready() = current(id) && !pane.hasComposingText() && !pane.text.isInBatchEdit
    if (!ready()) return note("请先完成当前输入")
    val name = file?.relativeTo(root)?.invariantSeparatorsPath?.let(ApplicationModules::name)
        ?.takeUnless { it == "main" }.orEmpty()
    Form(this, "重命名导出函数", "预览",
        "修改模块的导出键与工程内静态引用，不改变对应的局部函数名。支持 local T = require('app.tasks') " +
            "后通过 T.load 访问。动态加载、别名或额外写入会阻止整批修改。",
        listOf(Input("模块名，例如 app.tasks", name), Input("原导出名"), Input("新导出名"))) { form, fields ->
        if (!ready()) return@Form form.error("编辑器已变化，请重新打开重构")
        val request = try { ExportRename(fields[0], fields[1], fields[2]).request() }
        catch (e: IllegalArgumentException) { return@Form form.error(e.summary()) }
        form.close()
        val before = buffer()
        operation("核对导出函数引用") {
            val plan = session.preview(before, request).await()
            if (ready()) ProjectEditPreview(this).show(plan, ::ready)
        }
    }
}
