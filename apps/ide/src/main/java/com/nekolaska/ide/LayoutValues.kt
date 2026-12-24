package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits.Node
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.config.JsonSyntax
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.layout.LayoutSpec.Property
import com.nekolaska.layout.ResourceCatalog
import java.io.File

/** Reuse the preview's immutable catalog. Never resolve a new disk revision from a dialog. */
internal class LayoutValues(private val catalog: ResourceCatalog?, private val locale: String) {
    /** A style may be valid in the catalog but illegal on this particular widget. */
    fun choices(node: Node, field: Property): List<String> {
        val resources = catalog ?: return emptyList()
        val type = field.resourceType() ?: return emptyList()
        return resources.references().filter { ref ->
            if (Property.referenceType(ref) != type) return@filter false
            try {
                resources.validate(ref, field)
                field != Property.style || resources.style(ref, locale, false).keys.all {
                    Property.named(it) in node.properties
                }
            } catch (_: IllegalArgumentException) { false }
        }
    }

    /** Jump to the default declaration. Qualifiers may supply different effective
     * values, but every valid resource has a default, including each style field. */
    fun target(root: File, overlays: Map<File, String>, ref: String): NeLuaRun.Location? {
        if (catalog == null || ref !in catalog.references()) return null
        val type = Property.referenceType(ref) ?: return null
        val theme = ref.startsWith('?')
        val file = root.resolve(catalog.defaultSource(ref) ?: return null)
        val observation = FileMutationEngine.inspect(file.path, null, ResourceCatalog.MAX_FILE, allowDirectory = false)
        val bytes = observation.bytes ?: return null
        val source = overlays[file] ?: FileMutationEngine.decodeUtf8(bytes) ?: return null
        val name = ref.substringAfter('/')
        var offset: Int? = null
        val result = JsonSyntax.check(source, { false }, ResourceCatalog.MAX_FILE, true) { key, start, _ ->
            val matches = when {
                theme -> key == "$type.$name"
                type == "style" -> key.startsWith("$name.")
                else -> key == name
            }
            if (matches && offset == null && source.getOrNull(start) == '"') offset = start
        }
        if (result?.line != 0) return null
        return NeLuaRun.Location(file.path, 1, observation.version, offset ?: return null).withDraft(overlays)
    }

    fun explain(node: Node, field: Property, value: String): String? {
        val resources = catalog ?: return null
        val ref = when (field) {
            Property.text, Property.hint, Property.description -> value
            else -> value.trim()
        }
        if (Property.referenceType(ref) == null) return null
        resources.validate(ref, field)
        fun display(property: Property, raw: Any, night: Boolean): String {
            val unit = property.resourceUnit().orEmpty()
            val resolved = if (raw is String && Property.referenceType(raw) != null)
                resources.resolve(raw, locale, night, property.resourceUnit()) else raw
            val text = resolved.toString()
            return if (text.length > 120) text.take(120).dropLastWhile { it.isHighSurrogate() } + "…"
                else text + if (resolved is Number) unit else ""
        }
        fun describe(night: Boolean): String {
            if (field != Property.style) return display(field, ref, night)
            val fields = resources.style(ref, locale, night).filterKeys { it !in node.values }
            return if (fields.isEmpty()) "已由控件属性覆盖" else fields.entries.joinToString("，") {
                it.key + " " + display(Property.valueOf(it.key), it.value, night)
            }
        }
        val day = describe(false)
        val night = describe(true)
        return if (day == night) "日夜相同  $day" else "日间  $day\n夜间  $night"
    }
}
