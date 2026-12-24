package com.nekolaska.editor

import com.nekolaska.language.LuaToken
import com.nekolaska.language.ModernLua
import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.SemanticChecks
import com.nekolaska.layout.LayoutClass
import com.nekolaska.layout.LayoutSpec.Kind
import com.nekolaska.layout.LayoutSpec.Property

/** Structural hints only. Never load a module or evaluate a field expression. */
object LayoutAssistance {
    private val properties = Property.values()
    private data class Widget(val kind: Kind, val parent: Kind?, val keys: Map<String, LuaAst.Field>,
                              val hole: LuaAst.Expr?, val typeIndex: Int, val parentIndex: Int,
                              val widget: LayoutClass?) {
        fun allows(property: Property): Boolean = property.allowed(kind, parent, widget)
        fun visible(catalog: JavaCatalog?) = widget == null || catalog == null || catalog.allowsWidget(widget.name)
    }
    private val dimensions = setOf(Property.width, Property.height)

    private fun widgets(ast: ModernLua.Parsed, hole: Int, catalog: JavaCatalog? = null,
                        issue: ((LuaToken, String) -> Unit)? = null): List<Widget> {
        if (ast.tree.statements.dropLast(1).any { it !is LuaAst.Import }) return emptyList()
        val statement = ast.tree.statements.lastOrNull() as? LuaAst.Return ?: return emptyList()
        val imports = LayoutImports.resolve(ast, catalog)
        val root = statement.values.singleOrNull() as? LuaAst.Table ?: return emptyList()
        val widgets = mutableListOf<Widget>()
        val tokens = ast.tokens
        fun visit(node: LuaAst.Table, parent: Kind?, depth: Int, parentIndex: Int = -1): Boolean {
            if (depth > 24 || widgets.size >= 256 || node.fields.size > 272) return false
            val first = node.fields.firstOrNull { it.key == null }?.value ?: return false
            val widget = if (first is LuaAst.Name) imports[tokens[first.start].text] ?: return false else null
            var kind = when (first) {
                is LuaAst.Name -> widget?.kind
                is LuaAst.Literal -> Kind.named(tokens[first.start].literal)
                else -> null
            } ?: return false
            val keys = linkedMapOf<String, LuaAst.Field>()
            val children = mutableListOf<LuaAst.Table>()
            var target: LuaAst.Expr? = null
            for (field in node.fields) {
                if (field.computed) return false
                val key = field.key
                when {
                    key == null && field.value === first -> continue
                    key == null && LayoutClass.canContain(kind, widget) ->
                        children.add(field.value as? LuaAst.Table ?: return false)
                    key == null && widget != null -> {
                        issue?.invoke(tokens[field.start], "${widget.name} 不能添加布局子项")
                        return false
                    }
                    key !is LuaAst.Name -> return false
                    key.start == hole -> target = field.value
                    else -> {
                        val name = tokens[key.start].text
                        val property = if (widget == null) name else LayoutClass.canonical(name)
                        if (field.value !is LuaAst.Literal && !(widget != null && field.value is LuaAst.FunctionExpr &&
                                LayoutClass.extra(property, LayoutClass.Event(0)))) return false
                        if (keys.put(property, field) != null) {
                            if (widget != null) issue?.invoke(tokens[key.start], "布局属性 $property 重复")
                            return false
                        }
                    }
                }
            }
            if (widget != null) keys["orientation"]?.let {
                try { kind = widget.oriented(literal(tokens[it.value.start]), "layout") }
                catch (_: IllegalArgumentException) { /* Report against the value in inspect(). */ }
            }
            widgets.add(Widget(kind, parent, keys, target, first.start, parentIndex, widget))
            val firstChild = widgets.size
            if (!children.all { visit(it, kind, depth + 1, first.start) }) return false
            if (widget?.textField() == true && (children.size != 1 || widgets[firstChild].kind != Kind.Input)) {
                val offending = children.getOrNull(1) ?: children.firstOrNull()
                issue?.invoke(tokens[offending?.start ?: first.start], LayoutClass.FIELD_CHILD)
            }
            return true
        }
        return if (visit(root, null, 1)) widgets else emptyList()
    }

    /** Null means dynamic or ambiguous. An empty static layout has no named views. */
    private fun bindings(ast: ModernLua.Parsed, nodes: List<Widget>): Map<String, Kind>? {
        if (nodes.isEmpty()) return null
        val ids = linkedMapOf<String, Kind>()
        for (node in nodes) {
            val field = node.keys["id"] ?: continue
            val name = ast.tokens[field.value.start].literal as? String ?: return null
            if (name.length !in 1..64 || ids.put(name, node.kind) != null) return null
        }
        return ids
    }

    internal fun missing(ast: ModernLua.Parsed, hole: Int, catalog: JavaCatalog?,
                         extra: (LayoutClass, LuaAst.Expr, Set<String>) -> Unit): Map<String, String>? {
        val nodes = widgets(ast, hole, catalog)
        val widget = nodes.singleOrNull { it.hole != null } ?: return null
        if (!widget.visible(catalog)) return null
        val inputSlot = nodes.any { it.typeIndex == widget.parentIndex && it.widget?.textField() == true }
        val fields = properties.filter { widget.allows(it) && it.name !in widget.keys }
            .associate {
                val detail = if (widget.parent != null && (it == Property.width || it == Property.height)) {
                    val weight = if ("weight" in widget.keys) 1 else 0
                    it.detail + "，默认 " + if (inputSlot && it == Property.width) "match"
                        else widget.parent.defaultSize(it == Property.width, weight)
                } else it.detail
                it.name to detail
            }.toMutableMap()
        if (widget.widget != null) {
            if (widget.kind.linear() && !widget.widget.appBar() && "orientation" !in widget.keys)
                fields["orientation"] = "vertical / horizontal"
            for (key in listOf("width", "height", "weight")) fields[key]?.let { fields["layout_$key"] = it }
            extra(widget.widget, requireNotNull(widget.hole), widget.keys.keys)
        }
        return fields
    }

    private val prefix = Regex("[@?][A-Za-z_0-9]*(?:/[A-Za-z_0-9]*)?$")
    internal fun resourcePrefix(text: String, caret: Int): String? {
        val tail = text.substring(maxOf(0, caret - 96), caret)
        val at = maxOf(tail.lastIndexOf('@'), tail.lastIndexOf('?'))
        if (at < 1 || tail[at - 1] !in "\"'") return null
        return tail.substring(at).takeIf(prefix::matches)
    }

    internal fun resources(text: String, caret: Int, names: () -> Set<String>): EditorCompletion.Result? {
        val typed = resourcePrefix(text, caret) ?: return null
        val start = caret - typed.length
        val quote = text[start - 1]
        // Only replace the prefix of a direct, complete field. Repair a missing
        // closing quote in the private parse when typing before a delimiter.
        val suffix = when (text.getOrNull(caret)) {
            quote -> ""
            ',', ';', '}' -> quote.toString()
            null -> "$quote}"
            else -> return null
        }
        val ast = NeLuaSource.analyze(text.replaceRange(caret, caret, suffix)).parsed ?: return null
        for (widget in widgets(ast, -1)) for ((key, field) in widget.keys) {
            val token = ast.tokens[field.value.start]
            if (token.start != start - 1 || token.literal != typed) continue
            val prop = Property.named(key) ?: return null
            if (!widget.allows(prop)) return null
            val type = prop.resourceType() ?: return null
            val rows = names().asSequence().filter {
                it.startsWith("${typed.first()}$type/") && it.startsWith(typed) && it != typed
            }.sorted().take(EditorCompletion.MAX_CHOICES).map {
                val insertion = it + suffix.take(1)
                EditorCompletion.Row(it, "$key　$type", insertion, insertion.length)
            }.toList()
            return if (rows.isEmpty()) null else EditorCompletion.Result(start, rows)
        }
        return null
    }

    internal fun references(parsed: ModernLua.Parsed, includeBindings: Boolean,
                            visit: (Property, String, Int) -> Unit): Map<String, Kind>? {
        val nodes = widgets(parsed, -1)
        for (widget in nodes) for ((key, field) in widget.keys) {
            val prop = Property.named(key) ?: continue
            val token = parsed.tokens[field.value.start]
            val value = token.literal as? String ?: continue
            if (Property.referenceType(value) != null) visit(prop, value, token.line)
        }
        return if (includeBindings) bindings(parsed, nodes) else null
    }

    private fun accepts(prop: Property, value: Any?): Boolean {
        val type = (value as? String)?.let { Property.referenceType(it) }
        return if (type == null) prop.accepts(value) else type == prop.resourceType()
    }

    private fun literal(token: LuaToken): Any? = when (token.kind) {
        "number" -> token.text.toIntOrNull()
        "string" -> token.literal
        else -> token.text.toBooleanStrictOrNull()
    }

    internal fun layoutFile(path: String) = ("/" + path.replace('\\', '/')).contains("/res/layout/")

    /** A tap replaces an entire token, never just the prefix to the left of the caret. */
    internal fun choices(text: String, caret: Int, tap: Boolean, catalog: JavaCatalog? = null): List<NativeCompletion.Row> {
        var start = caret
        while (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '_')) start--
        var end = caret
        while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '_')) end++
        if (start == end || end - start > 64) return emptyList()
        val quote = text.getOrNull(start - 1)?.takeIf { it == '"' || it == '\'' }
        val prefix = text.substring(start, caret)
        val typed = text.substring(start, end)
        var previous = start - if (quote == null) 1 else 2
        while (previous >= 0 && text[previous].isWhitespace()) previous--
        val before = text.getOrNull(previous)
        val className = quote == null && before == '{' && "import" in text
        val widgetName = quote != null && before == '{'
        val bool = quote == null && before == '=' && listOf("true", "false").any { it.startsWith(typed) }
        if (!tap && !widgetName && !className && !(before == '=' && (quote != null || bool))) return emptyList()
        val close = quote != null && text.getOrNull(end) != quote
        if (close && text.getOrNull(end) !in listOf(',', ';', '}', null)) return emptyList()
        // Repair only the target token in a private parse. Column is a
        // container placeholder so existing children stay visible.
        val sample = when {
            className -> "\"Column\""
            widgetName -> "Column"
            bool -> "true"
            else -> typed
        } + if (close) quote.toString() else ""
        val source = text.replaceRange(start, end, sample) + if (end == text.length) "}" else ""
        val parsed = ModernLua.analyze(source).parsed ?: return emptyList()
        val token = parsed.tokens.indexOfFirst { it.start == if (quote == null) start else start - 1 }
        if (token < 0) return emptyList()
        fun rows(values: List<String>, detail: String) = values.filter {
            (it != typed || close) && (tap || it.startsWith(prefix, true))
        }.map {
            val insert = if (close) it + quote else it
            NativeCompletion.Row(it, "field", detail,
                replacement = NativeCompletion.Replacement(start, end, insert, start + insert.length))
        }
        val nodes = widgets(parsed, -1, catalog)
        for (node in nodes) {
            val inputSlot = token == node.typeIndex &&
                nodes.any { it.typeIndex == node.parentIndex && it.widget?.textField() == true }
            if (className && token == node.typeIndex) {
                val children = nodes.filter { it.parentIndex == token }
                return LayoutImports.resolve(parsed, catalog).mapNotNull { (alias, candidate) ->
                    if (alias == typed || !tap && !alias.startsWith(prefix, true)) return@mapNotNull null
                    if (inputSlot && candidate.kind != Kind.Input) return@mapNotNull null
                    if (candidate.textField() && children.singleOrNull()?.kind != Kind.Input) return@mapNotNull null
                    if (children.isNotEmpty() && !LayoutClass.canContain(candidate.kind, candidate)) return@mapNotNull null
                    node.keys["orientation"]?.let {
                        try { candidate.oriented(literal(parsed.tokens[it.value.start]), "layout") }
                        catch (_: IllegalArgumentException) { return@mapNotNull null }
                    }
                    if (node.keys.keys.any { key ->
                            val prop = Property.named(LayoutClass.canonical(key))
                            prop != null && !prop.allowed(candidate.kind, node.parent, candidate)
                        }) return@mapNotNull null
                    NativeCompletion.Row(alias, "class", candidate.name, valueType = candidate.name,
                        replacement = NativeCompletion.Replacement(start, end, alias, start + alias.length))
                }
            }
            if (widgetName && token == node.typeIndex) {
                val children = nodes.filter { it.parentIndex == token }
                if ("style" in node.keys || children.any { "style" in it.keys }) return emptyList()
                return rows(Kind.values().filter { kind ->
                    if (inputSlot && kind != Kind.Input) return@filter false
                    children.all { child ->
                        kind.container() && child.keys.keys.all {
                            Property.named(it)?.allowed(child.kind, kind, child.widget) == true
                        }
                    } && node.keys.keys.all {
                        Property.named(it)?.allowed(kind, node.parent) == true
                    }
                }.map { it.name }, "布局控件")
            }
            for ((name, field) in node.keys) {
                if ((field.value.start == token || field.key?.start == token) &&
                    !node.visible(catalog)) return emptyList()
                val prop = Property.named(name)
                if (node.widget != null && node.kind.linear() && name == "orientation" &&
                    field.value.start == token && quote != null)
                    return if (node.widget.appBar()) rows(listOf("vertical"), "AppBarLayout 排列方向")
                        else rows(listOf("vertical", "horizontal"), "LinearLayout 排列方向")
                if (tap && field.key?.start == token && quote == null && prop != Property.id && prop != Property.style) {
                    val value = literal(parsed.tokens[field.value.start]) ?: return emptyList()
                    return rows(properties.filter {
                        it != Property.id && it.name !in node.keys && node.allows(it) &&
                            accepts(it, if (node.widget == null) value else LayoutClass.normalize(it, value))
                    }.sortedWith(compareByDescending<Property> { it.name.startsWith(name, true) }
                        .thenByDescending { near(name, it.name) }).map { it.name }, "${node.kind} 替换属性")
                }
                if (field.value.start != token || prop == null || !node.allows(prop)) continue
                val values = when {
                    bool && prop.accepts(true) -> listOf("true", "false")
                    quote == null -> continue
                    prop == Property.scale -> listOf("fit", "crop", "center")
                    prop in dimensions && node.widget != null -> listOf("match_parent", "wrap_content", "match", "wrap")
                    prop == Property.width || prop == Property.height -> listOf("match", "wrap")
                    else -> continue
                }
                return rows(values, "${node.kind}　$name")
            }
        }
        return emptyList()
    }

    @JvmStatic fun inspect(path: String, parsed: ModernLua.Parsed?): List<SemanticChecks.Finding> {
        if (parsed == null || !layoutFile(path)) return emptyList()
        return inspect(parsed)
    }

    internal fun inspect(parsed: ModernLua.Parsed): List<SemanticChecks.Finding> {
        val issues = mutableListOf<SemanticChecks.Finding>()
        val ids = hashSetOf<String>()
        fun issue(token: LuaToken, message: String, fix: String? = null) {
            if (issues.size < 32) issues.add(SemanticChecks.Finding(SemanticChecks.Kind.FIELD,
                token.start, token.end, if (fix == null) "" else token.text, message, fix))
        }
        val nodes = widgets(parsed, -1) { token, message -> issue(token, message) }
        for (widget in nodes) {
            for ((key, field) in widget.keys) {
                val prop = Property.named(key)
                val token = parsed.tokens[field.value.start]
                val raw = literal(token)
                val type = widget.widget
                val value = if (type != null && prop != null) LayoutClass.normalize(prop, raw) else raw
                if (key == "orientation" && type != null) {
                    try { type.oriented(raw, "layout") }
                    catch (_: IllegalArgumentException) {
                        issue(token, if (type.appBar()) "AppBarLayout 只支持垂直排列"
                            else "orientation 仅适用于 LinearLayout，使用 vertical、horizontal、1 或 0")
                    }
                } else if (type?.listPropertyError(key) != null) {
                    issue(parsed.tokens[field.start], requireNotNull(type.listPropertyError(key)))
                } else if (type?.attribute(key) != null) {
                    val attribute = requireNotNull(type.attribute(key))
                    val scalar = raw ?: if (token.kind == "number") token.text.toDoubleOrNull() else null
                    if (!attribute.accepts(scalar)) issue(token, "$key 需要${attribute.hint}")
                    else if (attribute == LayoutClass.Attribute.progress) {
                        val limit = widget.keys["max"]?.let { literal(parsed.tokens[it.value.start]) as? Int }
                        val mode = widget.keys["indeterminate"]?.let { literal(parsed.tokens[it.value.start]) }
                        if (mode == true) issue(token, "不确定进度模式不能设置 progress")
                        else if (limit != null && scalar is Int && scalar > limit) issue(token, "progress 不能大于 max")
                    }
                } else if (type != null && prop == null && LayoutClass.extra(key, when {
                    field.value is LuaAst.FunctionExpr -> LayoutClass.Event(0)
                    token.kind == "number" -> token.text.toDoubleOrNull()
                    else -> value
                })) {
                    // Additional setters are resolved by the runtime, not the static schema.
                    continue
                } else if (prop == null || !widget.allows(prop)) {
                    val fix = if (prop == null && key.length <= 32) properties.singleOrNull {
                        it.name !in widget.keys && widget.allows(it) &&
                            accepts(it, value) && near(key, it.name)
                    } else null
                    issue(parsed.tokens[field.start], "${widget.kind} 在此处不支持属性 $key", fix?.name)
                } else if (!accepts(prop, value)) {
                    val expected = prop.resourceType()?.let { " 或 @$it/名称" }.orEmpty()
                    issue(token, "$key 需要 ${prop.detail}$expected")
                } else if (prop == Property.id && !ids.add(value as String)) {
                    issue(token, "布局 id 重复")
                }
            }
        }
        return issues
    }

    private fun near(a: String, b: String): Boolean {
        if (a.length < b.length) return near(b, a)
        if (a.length > b.length + 1) return false
        val i = a.commonPrefixWith(b).length
        return a.substring(i + 1) == b.substring(if (a.length == b.length) i + 1 else i)
    }
}
