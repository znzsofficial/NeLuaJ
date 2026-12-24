package com.nekolaska.editor

import com.nekolaska.config.LibraryIndex
import com.nekolaska.layout.RuntimeProfile

/** Classfile references are evidence, not a dependency solver. A supertype must
 * resolve when the declaring class is loaded. Method-body references may be optional. */
internal data class LibraryLink(val name: String, val owner: String, val inherited: Boolean,
                                val required: RuntimeProfile?) {
    fun warning(profile: RuntimeProfile): String? = when {
        !inherited -> null
        required == null -> "未找到父类或接口，请核对本地库"
        profile.ordinal < required.ordinal -> "父类或接口需要 ${required.id} 或更高档位"
        else -> null
    }

    companion object {
        private val host = listOf("com.nekolaska.", "org.luajvm.", "dalvik.", "libcore.", "sun.", "j$.")
        private val androidX = listOf("kotlin.", "androidx.activity.", "androidx.lifecycle.")

        fun inspect(index: LibraryIndex, project: Set<String>): List<LibraryLink> {
            val parents = mutableMapOf<String, String>()
            for (type in index.types().values) {
                type.parent()?.let { parents.putIfAbsent(it, type.name()) }
                for (face in type.interfaces()) parents.putIfAbsent(face, type.name())
            }
            val external = index.missing { name ->
                RuntimeProfile.LITE.allowsClass(name) || name.substringBefore('$') in project ||
                    host.any(name::startsWith)
            }
            return external.asSequence().sortedBy { it !in parents }.take(256).map { name ->
                val required = when {
                    androidX.any(name::startsWith) -> RuntimeProfile.ANDROIDX
                    else -> RuntimeProfile.values().firstOrNull { it.allowsClass(name) }
                }
                LibraryLink(name, parents[name] ?: index.referencedBy(name), name in parents, required)
            }.toList()
        }
    }
}
