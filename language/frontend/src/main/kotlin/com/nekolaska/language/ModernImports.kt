package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstParser

/** Single-class imports are declarations. Only VM execution can call the host's trusted bridge. */
internal object ModernImports {
    private val segment = Regex("[A-Za-z_$][A-Za-z0-9_$]*")
    private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val hostNames = setOf("_ENV", "_G", "java", "require", "ui", "res", "await", "import", "print") +
        TaskApi.namespaces + ApplicationNames.nativePage

    fun emit(tokens: List<LuaToken>, imports: List<Import>, edits: MutableMap<Int, String>) {
        for (node in imports) {
            val path = node.paths.single().start
            val alias = node.alias?.start
            val name = alias?.let { tokens[it].text } ?: (tokens[path].literal as String).substringAfterLast('.')
            edits[node.start] = "local $name = java.bind("
            edits[path] = tokens[path].text + ");"
            if (alias != null) {
                edits[alias - 1] = ""
                edits[alias] = ""
            }
        }
    }

    fun prepare(parsed: ModernLua.Parsed, imports: List<Import>, projection: StringBuilder): ModernLua.Issue? {
        val tokens = parsed.tokens
        val names = hashSetOf<String>()
        fun issue(at: Int, message: String) = ModernLua.Issue(tokens[at].start, message)
        for ((index, node) in imports.withIndex()) {
            if (parsed.tree.statements.getOrNull(index) !== node)
                return issue(node.start, "Java 导入须放在模块开头，位于可执行语句之前")
            val path = node.paths.single().start
            val token = tokens[path]
            val cls = token.literal as? String
            if (cls == null || cls.length > 256 || '.' !in cls || cls.split('.').any { !segment.matches(it) } ||
                token.text !in setOf("\"$cls\"", "'$cls'"))
                return issue(path, "请用引号指定单个完整 Java 类名，不支持通配符或转义")
            val id = node.alias?.start ?: path
            val name = if (id == path) cls.substringAfterLast('.') else tokens[id].text
            if (name.length > 128 || !identifier.matches(name) || LuaAstParser.reserved(name) ||
                name in hostNames || ScopeFunctions.contains(name))
                return issue(id, "Java 类名不可用，请用 as 指定其他名称")
            if (!names.add(name)) return issue(id, "重复的 Java 导入名 $name，请用 as 区分")
            if (name in parsed.typeImports || name in parsed.exportedTypes)
                return issue(id, "Java 导入名与类型声明 $name 冲突，请用 as 区分")
            if (node.alias != null) {
                // Preserve the alias token's original offset and all line breaks in the IDE.
                val start = tokens[node.start].start
                projection.replace(start, tokens[node.start].end, "local ")
                for (i in path until id) {
                    for (p in tokens[i].start until tokens[i].end) projection[p] = ' '
                }
            }
        }
        for (statement in parsed.tree.statements) {
            val declarations = when (statement) {
                is Local -> statement.names
                is FunctionDecl -> listOfNotNull(statement.target as? Name)
                else -> continue
            }
            for (id in declarations) if (tokens[id.start].text in names)
                return issue(id.start, "声明与 Java 导入名冲突，请使用其他名称")
        }
        return null
    }
}
