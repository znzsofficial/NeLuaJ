package com.nekolaska.editor

import java.lang.reflect.Modifier

/** Public signatures only. Never consult a project loader, read a field or invoke inspected code. */
internal class JavaCatalog {
    data class Member(
        val name: String,
        val type: String,
        val parameters: List<String>?,
        val varargs: Boolean = false,
    )

    private class Metadata(
        val statics: List<Member> = emptyList(),
        val instances: List<Member> = emptyList(),
        val constructors: List<Member> = emptyList(),
    )

    private val cache = LinkedHashMap<String, Metadata>(16, 0.75f, true)

    fun members(name: String, static: Boolean): List<Member> {
        val metadata = lookup(name)
        return if (static) metadata.statics else metadata.instances
    }

    fun constructors(name: String): List<Member> = lookup(name).constructors

    @Synchronized
    private fun lookup(name: String): Metadata {
        if (name.length !in 1..256 || !trusted(name) || !binaryName.matches(name)) return empty
        cache[name]?.let { return it }
        val metadata = try {
            inspect(Class.forName(name, false, JavaCatalog::class.java.classLoader))
        } catch (_: ClassNotFoundException) {
            empty
        } catch (_: LinkageError) {
            // A public signature may depend on a class missing on this Android version.
            empty
        } catch (_: SecurityException) {
            empty
        }
        if (cache.size >= 32) cache.remove(cache.keys.first())
        cache[name] = metadata
        return metadata
    }

    private fun inspect(type: Class<*>): Metadata {
        if (!Modifier.isPublic(type.modifiers) || type.isSynthetic) return empty
        val fields = type.fields
        val methods = type.methods
        val constructors = type.constructors
        if (fields.size + methods.size + constructors.size > 4096) return empty

        val statics = mutableListOf<Member>()
        val instances = mutableListOf<Member>()
        fun target(modifiers: Int) = if (Modifier.isStatic(modifiers)) statics else instances
        for (field in fields) {
            if (field.isSynthetic) continue
            target(field.modifiers).add(Member(field.name, field.type.name, null))
        }
        for (method in methods) {
            if (method.isSynthetic || method.isBridge) continue
            target(method.modifiers).add(Member(method.name, method.returnType.name,
                method.parameterTypes.map { it.name }, method.isVarArgs))
        }
        val initializers = if (Modifier.isAbstract(type.modifiers)) emptyList() else {
            constructors.filterNot { it.isSynthetic }.map {
                Member(type.simpleName, type.name, it.parameterTypes.map { p -> p.name }, it.isVarArgs)
            }
        }
        return Metadata(normalize(statics), normalize(instances), normalize(initializers))
    }

    // Multiple interfaces can expose the same signature. Drop conflicting types rather
    // than letting reflection order decide which one is suggested to the editor.
    private fun normalize(members: List<Member>): List<Member> =
        members.distinct().groupBy { it.name to it.parameters }.values
            .mapNotNull { it.singleOrNull() }.sortedWith(order)

    private companion object {
        val empty = Metadata()
        val binaryName = Regex("""[A-Za-z_$][A-Za-z0-9_$]*(?:\.[A-Za-z_$][A-Za-z0-9_$]*)+""")
        val order = compareBy<Member>({ it.name }, { it.parameters?.size ?: -1 },
            { it.parameters?.joinToString(",") })

        fun trusted(name: String) = name == "com.androlua.LuaActivity" ||
            name.startsWith("java.") || name.startsWith("javax.") ||
            name.startsWith("android.") || name.startsWith("androidx.") ||
            name.startsWith("org.json.") || name.startsWith("com.google.android.material.")
    }
}
