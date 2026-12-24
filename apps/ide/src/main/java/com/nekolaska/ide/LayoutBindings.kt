package com.nekolaska.ide

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nekolaska.editor.JavaCatalog
import com.nekolaska.editor.LayoutEdits
import com.nekolaska.editor.LayoutMembers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Source-only Java member editing. Never instantiate the control, call its
 * setters or register a listener here. The ordinary preview owns rendering. */
internal class LayoutBindings(
    private val screen: EditorActivity,
    private val draft: LayoutDraft,
    val available: () -> Boolean,
    private val jump: (Int) -> Unit,
    private val accept: (LayoutEdits.Edit) -> Unit
) {
    private val catalog = JavaCatalog(draft.profile::allowsClass)

    class Item(val name: String, val detail: String, val existing: LayoutEdits.Member?,
               val suggestion: LayoutMembers.Item?)

    suspend fun items(session: LayoutSession): List<Item> = withContext(Dispatchers.Default) {
        val node = session.selected
        val type = requireNotNull(node.widget)
        val options = if (draft.syncUi && draft.profile.allowsClass(type.name))
            LayoutMembers.suggestions(type, catalog).associateBy { it.name } else emptyMap()
        buildList {
            for (member in node.members.sortedByDescending { it.event }) {
                val detail = if (member.event) "已绑定事件，点按编辑源码"
                    else session.source.substring(member.start, minOf(member.end, member.start + 96))
                        .dropLastWhile { it.isHighSurrogate() }
                add(Item(member.name, detail, member, options[member.name]))
            }
            for (option in options.values.sortedByDescending {
                when {
                    type.attribute(it.name) != null -> 2
                    it.event -> 1
                    else -> 0
                }
            }) {
                if (option.name !in node.values) add(Item(option.name, option.detail, null, option))
            }
        }
    }

    fun locate(session: LayoutSession, item: Item) {
        if (draft.session !== session) return
        val member = item.existing ?: return screen.note("此成员尚未添加")
        jump(member.start)
    }

    fun choose(session: LayoutSession, item: Item) {
        if (draft.session !== session || !available()) return
        val existing = item.existing
        if (existing?.event == true) return locate(session, item)
        val option = item.suggestion
        val name = item.name
        if (option?.event == true && existing == null) {
            MaterialAlertDialogBuilder(screen).setTitle("添加 $name")
                .setMessage("${option.detail}\n\n${option.insertValue}\n\n应用后可在源码中编写回调，预览不会执行事件。")
                .setNegativeButton("取消", null)
                .setPositiveButton("加入预览") { _, _ ->
                    if (draft.session === session && available())
                        edit(session, item, option.insertValue, event = true)
                }.show()
            return
        }
        val value = if (existing != null) session.source.substring(existing.start, existing.end)
            else requireNotNull(option).insertValue
        if ('\n' in value || '\r' in value) return locate(session, item)
        val attribute = session.selected.widget?.attribute(name)
        val description = listOfNotNull(option?.detail ?: attribute?.hint, when {
            attribute == null -> "输入单个 Lua 字面量，字符串需加引号。扩展属性仅在运行时生效。"
            attribute.parameter == CharSequence::class.java -> "输入带引号的文字，可直接预览。"
            else -> "输入单个 Lua 字面量，可直接预览。"
        })
        Form(screen, name, "加入预览", description.joinToString("\n"), listOf(Input("属性值", value))) { form, fields ->
            if (draft.session !== session || !available()) form.close()
            else edit(session, item, fields.single(), form)
        }
    }

    private fun edit(session: LayoutSession, item: Item, raw: String, form: Form? = null, event: Boolean = false) {
        val name = item.name
        form?.busy(true)
        screen.operation("修改 $name", failure = { problem ->
            if (form == null) screen.note(problem.summary()) else form.error(problem.summary())
        }) {
            val edit = withContext(Dispatchers.Default) {
                session.model.editMember(session.selected, name, raw, event)
            }
            form?.close()
            if (draft.session === session && available()) accept(edit)
        }
    }
}
