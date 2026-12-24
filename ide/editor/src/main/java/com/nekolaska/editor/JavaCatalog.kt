package com.nekolaska.editor

import java.lang.reflect.Modifier
import com.nekolaska.layout.LayoutClass
import com.nekolaska.rules.JavaSetterRules

/** Public signatures only. Never consult a project loader, read a field or invoke inspected code. */
internal class JavaCatalog private constructor(private val available: (String) -> Boolean,
                                              private val delegate: JavaCatalog?,
                                              private val project: ProjectJavaMembers? = null) {
    constructor(available: (String) -> Boolean = { true }) : this(available, null)

    /** Keep project visibility outside the shared reflection cache. A denied
     * query never resolves a class, even if another project warmed the cache. */
    fun restricted(project: ProjectJavaMembers? = null, allow: (String) -> Boolean) =
        JavaCatalog(allow, this, project)
    data class Member(
        val name: String,
        val type: String,
        val parameters: List<String>?,
        val varargs: Boolean = false,
        val listenerSetter: Boolean = false,
        val abstractMethod: Boolean = false,
        val element: String? = null,
    )

    private class Metadata(
        val statics: List<Member> = emptyList(),
        val instances: List<Member> = emptyList(),
        val constructors: List<Member> = emptyList(),
        val isInterface: Boolean = false,
        val collectionKeys: Boolean = false,
        val charSequence: Boolean = false,
    ) {
        // Only signatures are cached. Never read a field or invoke a getter during analysis.
        val getters by lazy {
            if (collectionKeys) return@lazy emptyMap<String, Member>()
            val names = instances.mapTo(hashSetOf()) { it.name }
            val staticNames = statics.mapTo(hashSetOf()) { it.name }
            val methods = instances.filter { it.parameters != null }.mapTo(hashSetOf()) { it.name }
            val staticMethods = statics.filter { it.parameters != null }.mapTo(hashSetOf()) { it.name }
            buildMap {
                for (m in instances) {
                    if (m.parameters?.isEmpty() != true || m.type == "void" || m.name in staticMethods) continue
                    val key = JavaSetterRules.getterKey(m.name) ?: continue
                    if (key in names || key in staticNames || key == "new") continue
                    // JavaObject looks up getX by name first, even if it needs arguments.
                    val get = JavaSetterRules.getterName(key, false)
                    if (m.name != get && (get in methods || get in staticMethods)) continue
                    put(key, m)
                }
            }
        }
    }

    private val cache by lazy { LinkedHashMap<String, Metadata>(16, 0.75f, true) }

    fun members(name: String, static: Boolean): List<Member> {
        val metadata = lookup(name)
        return if (static) metadata.statics else metadata.instances
    }

    fun constructors(name: String): List<Member> = lookup(name).constructors
    fun getters(name: String): Map<String, Member> = lookup(name).getters

    fun getter(name: String, key: String): Member? {
        val metadata = lookup(name)
        metadata.getters[key]?.let { return it }
        if (key.firstOrNull()?.isUpperCase() != true || metadata.instances.any { it.name == key } ||
            metadata.statics.any { it.name == key }) return null
        val alias = JavaSetterRules.getterKey(JavaSetterRules.getterName(key, false) ?: return null) ?: return null
        return metadata.getters[alias]
    }

    fun getterResult(method: Member): String {
        val type = method.type
        return if ('.' in type && lookup(type).charSequence) "java.lang.String" else type
    }
    fun resourceGroup(name: String) = project?.resourceGroup(name) == true
    fun widget(name: String): LayoutClass? = LayoutClass.resolve(name) ?: project?.widget(name)
    fun allowsWidget(name: String) = available(name) || project?.widget(name) != null

    @Synchronized
    private fun lookup(name: String): Metadata {
        if (name.length !in 1..256 || !binaryName.matches(name)) return empty
        // Source signatures belong to this query only. They must never enter the
        // shared reflection cache or trigger a class lookup on the host.
        if (!trusted(name)) {
            val source = project ?: return empty
            return cache.getOrPut(name) {
                source.library(name)?.let { return@getOrPut indexed(source, it) }
                val rows = source.read(name)
                if (rows.size > EditorCompletion.MAX_CHOICES) return@getOrPut empty
                val simple = name.substringAfterLast('.')
                fun member(row: JavaSourceDeclarations.Member) = Member(
                    if (row.name == "<init>") simple else row.name,
                    if (row.type == simple) name else row.type, row.params, row.varargs, element = row.element)
                Metadata(normalize(rows.filter { it.static }.map(::member)),
                    normalize(rows.filter { !it.static && it.name != "<init>" }.map(::member)),
                    normalize(rows.filter { it.name == "<init>" }.map(::member)))
            }
        }
        if (!available(name)) return empty
        if (delegate != null) return delegate.lookup(name)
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

    /** Indexed class bytes never enter reflection. Only the host's allowed platform
     * ancestors are queried there, preserving overrides from the archive. */
    private fun indexed(source: ProjectJavaMembers, type: ProjectJavaMembers.Indexed): Metadata {
        val statics = mutableListOf<Member>()
        val instances = mutableListOf<Member>()
        val constructors = mutableListOf<Member>()
        for (row in type.members) {
            val parameters = row.parameters().takeIf { row.method() }
            val listener = parameters != null && JavaSetterRules.listenerCandidate(row.name(), parameters.size,
                row.varargs(), row.isStatic(), row.type() == "void") && indexedInterface(source, parameters[0])
            if (row.name() == "<init>") {
                constructors += Member(type.type.name().substringAfterLast('.'), row.type(), parameters, row.varargs())
            } else {
                val target = if (row.isStatic()) statics else instances
                target += Member(row.name(), row.type(), parameters, row.varargs(), listener, row.isAbstract())
            }
        }
        val declared = instances.mapTo(mutableSetOf()) { it.name to it.parameters }
        var collectionKeys = false
        var charSequence = false
        for (name in type.externalParents) {
            if (!trusted(name)) continue
            val parent = lookup(name)
            collectionKeys = collectionKeys || parent.collectionKeys
            charSequence = charSequence || parent.charSequence
            for (member in parent.instances) {
                if ((member.name to member.parameters) in declared) continue
                if (instances.size >= EditorCompletion.MAX_CHOICES) return empty
                instances += member
            }
        }
        return Metadata(normalize(statics), normalize(instances), normalize(constructors), type.type.isInterface(),
            collectionKeys, charSequence)
    }

    private fun indexedInterface(source: ProjectJavaMembers, parameter: String): Boolean {
        if (trusted(parameter)) return lookup(parameter).isInterface
        val face = source.library(parameter) ?: return false
        // A missing parent could add a second callback method.
        return face.type.isInterface() && face.externalParents.all { trusted(it) && lookup(it).isInterface }
    }

    private fun inspect(type: Class<*>): Metadata {
        if (!Modifier.isPublic(type.modifiers) || type.isSynthetic) return empty
        val fields = type.fields
        val methods = type.methods
        val constructors = type.constructors
        if (fields.size + methods.size + constructors.size > EditorCompletion.MAX_CHOICES) return empty

        val statics = mutableListOf<Member>()
        val instances = mutableListOf<Member>()
        fun target(modifiers: Int) = if (Modifier.isStatic(modifiers)) statics else instances
        for (field in fields) {
            if (field.isSynthetic) continue
            target(field.modifiers).add(Member(field.name, signatureType(field.type), null))
        }
        for (method in methods) {
            if (method.isSynthetic || method.isBridge) continue
            val parameters = method.parameterTypes
            val listener = JavaSetterRules.listenerCandidate(method.name, parameters.size, method.isVarArgs,
                Modifier.isStatic(method.modifiers), method.returnType == Void.TYPE) && parameters[0].isInterface
            target(method.modifiers).add(Member(method.name, signatureType(method.returnType),
                parameters.map(::signatureType), method.isVarArgs, listener, Modifier.isAbstract(method.modifiers)))
        }
        val initializers = if (Modifier.isAbstract(type.modifiers)) emptyList() else {
            constructors.filterNot { it.isSynthetic }.map {
                Member(type.simpleName, type.name, it.parameterTypes.map(::signatureType), it.isVarArgs)
            }
        }
        return Metadata(normalize(statics), normalize(instances), normalize(initializers), type.isInterface,
            Map::class.java.isAssignableFrom(type) || List::class.java.isAssignableFrom(type),
            CharSequence::class.java.isAssignableFrom(type))
    }

    private fun signatureType(type: Class<*>): String =
        if (type.isArray) signatureType(requireNotNull(type.componentType)) + "[]" else type.name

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
            NativeCompletionCatalog.platformClass(name) || name.startsWith("androidx.") ||
            name.startsWith("com.google.android.material.")
    }
}
