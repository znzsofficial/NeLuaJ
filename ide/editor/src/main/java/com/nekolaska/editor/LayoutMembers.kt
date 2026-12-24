package com.nekolaska.editor

import com.nekolaska.layout.LayoutClass
import com.nekolaska.layout.LayoutSpec.Property
import com.nekolaska.language.LuaToken
import com.nekolaska.rules.JavaSetterRules

/** Java-only attributes for native layout tables. No View construction or class initialization. */
internal object LayoutMembers {
    data class Item(val name: String, val detail: String, val event: Boolean,
                    val insertValue: String, val asyncAllowed: Boolean = false, val parameter: String? = null) {
        /** Completing only a key must not change or invalidate the existing value. */
        fun accepts(value: LuaAst.Expr, token: LuaToken): Boolean {
            if (event) return value is LuaAst.FunctionExpr && (!value.async || asyncAllowed)
            if (value !is LuaAst.Literal) return false
            return when (parameter) {
                "boolean" -> token.text == "true" || token.text == "false"
                "int", "long" -> token.kind == "number" && token.text.toIntOrNull() != null
                "float", "double" -> token.kind == "number" && token.text.toDoubleOrNull()?.isFinite() == true
                "java.lang.String", "java.lang.CharSequence" -> token.kind == "string"
                else -> false
            }
        }
    }

    private val common = listOf("title", "subtitle", "helperText", "error", "placeholderText",
        "prefixText", "suffixText", "counterEnabled", "counterMaxLength", "boxBackgroundMode",
        "max", "progress", "indeterminate", "onItemClick", "onItemLongClick", "dividerHeight", "itemsCanFocus",
        "radius", "strokeWidth", "cardElevation", "onMenuItemClick", "onItemSelected",
        "onClick", "onLongClick", "onCheckedChange", "alpha", "gravity", "elevation",
        "visibility", "maxLines", "minLines", "clickable", "focusable", "cornerRadius", "contentDescription")

    fun suggestions(type: LayoutClass, catalog: JavaCatalog = JavaCatalog()): List<Item> {
        if (catalog.widget(type.name) == null) return emptyList()
        val setters = catalog.members(type.name, false).filter {
            it.name.startsWith("set") && it.name.length > 3 && it.parameters?.size == 1
        }.groupBy { it.name }
        val choices = setters.mapNotNull { (setter, overloads) ->
            val property = JavaSetterRules.propertyKey(setter, false) ?: return@mapNotNull null
            val preview = type.attribute(property)
            val method = (if (preview != null)
                overloads.singleOrNull { it.parameters?.single() == preview.parameter.name }
                else overloads.singleOrNull()) ?: return@mapNotNull null
            val parameters = method.parameters ?: return@mapNotNull null
            if (!JavaSetterRules.instanceSetter(parameters.size, method.varargs, false, method.type == "void"))
                return@mapNotNull null
            val key = if (method.listenerSetter) JavaSetterRules.propertyKey(setter, true) ?: return@mapNotNull null
                else property
            if (Property.named(LayoutClass.canonical(key)) != null || key == "orientation" ||
                LuaAstParser.reserved(key)) return@mapNotNull null
            val parameter = parameters.single()
            if (method.listenerSetter) {
                if (!LayoutClass.extra(key, LayoutClass.Event(0))) return@mapNotNull null
                // AdapterView exposes a throwing setOnClickListener override.
                if (type.listPropertyError(key) != null) return@mapNotNull null
                val callback = catalog.members(parameter, false).singleOrNull { it.abstractMethod }
                    ?: return@mapNotNull null
                return@mapNotNull event(key, callback)
            }
            if (!LayoutClass.extra(key, 0) || (key.startsWith("on") && key.getOrNull(2)?.isUpperCase() == true) ||
                key.endsWith("Resource") ||
                key.endsWith("ResId") || key.endsWith("Appearance")) return@mapNotNull null
            val value = preview?.example ?: when (parameter) {
                "boolean" -> "true"
                "int", "long" -> if (key.endsWith("Lines") || key.endsWith("Ems")) "1" else "0"
                "float", "double" -> "1.0"
                "java.lang.String", "java.lang.CharSequence" -> "\"\""
                else -> return@mapNotNull null
            }
            val description = "$setter(${parameter.substringAfterLast('.')})" +
                (preview?.let { "　${it.hint}" } ?: "")
            Item(key, description, false, value, parameter = parameter)
        }
        return choices.sortedBy { common.indexOf(it.name).takeIf { i -> i >= 0 } ?: common.size }
    }

    private fun event(key: String, method: JavaCatalog.Member): Item? {
        if (method.type != "void" && method.type != "boolean") return null
        val params = method.parameters ?: return null
        val names = params.mapIndexed { i, type ->
            when {
                (key == "onItemClick" || key == "onItemLongClick") && params.size == 4 ->
                    listOf("parent", "view", "position", "id")[i]
                i == 0 && (type.startsWith("android.view.") || type.startsWith("android.widget.")) -> "view"
                i == 1 && key == "onCheckedChange" -> "checked"
                i == 1 && key == "onFocusChange" -> "focused"
                type == "android.view.MotionEvent" -> "event"
                else -> "arg${i + 1}"
            }
        }
        if (names.distinct().size != names.size) return null
        val async = method.type == "void"
        val body = if (async) "" else "return false"
        val signature = params.joinToString(", ", "(", ")") { it.substringAfterLast('.').substringAfterLast('$') }
        val rule = if (async) "可用 async" else "同步返回 Boolean"
        return Item(key, "${method.name}$signature　$rule", true,
            "function(${names.joinToString(", ")}) $body end", async)
    }
}
