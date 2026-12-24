package com.nekolaska.ide

import com.nekolaska.editor.NeLuaRun
import com.nekolaska.editor.ProjectResources
import com.nekolaska.layout.ResourceCatalog
import java.io.File
import java.util.concurrent.CancellationException

/** Index only what the normal resource reader admitted. Keep the version of each
 * table even when malformed JSON prevents creation of the resolved catalog. */
internal class ResourceIndex(
    private val root: File,
    private val overlays: Map<File, String>,
    locale: String,
    night: Boolean,
    images: List<String>
) {
    enum class Kind(val label: String, val mark: String) {
        TEXT("文本", "Aa"), COLOR("颜色", "色"), SIZE("尺寸", "dp"), STYLE("样式", "样"),
        THEME("主题", "主"), DRAWABLE("图片引用", "@"), IMAGE("图片", "图"), TABLE("资源表", "{}")
    }

    data class Item(val kind: Kind, val key: String, val detail: String, val color: String? = null) {
        val title get() = if (kind == Kind.TABLE || kind == Kind.IMAGE) key.substringAfterLast('/') else key
    }

    private val tables = mutableMapOf<String, NeLuaRun.Location>()
    private val layout: LayoutValues
    val issue: String?
    val items: List<Item>

    init {
        var problem: String? = null
        val catalog = try {
            ProjectResources.load(root, overlays = overlays) { path, version ->
                tables[path] = NeLuaRun.Location(root.resolve(path).path, 1, version).withDraft(overlays)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = e.summary()
            null
        }
        issue = problem
        layout = LayoutValues(catalog, locale)
        items = buildList {
            if (catalog != null) for (key in catalog.references()) {
                add(describe(catalog, key, locale, night))
            }
            for (path in tables.keys.sorted()) {
                val snapshot = if (tables.getValue(path).draft != null) "\n编辑器快照" else ""
                add(Item(Kind.TABLE, path, path.substringBeforeLast('/') + snapshot))
            }
            for (path in images.sorted()) add(Item(Kind.IMAGE, path, path.substringBeforeLast('/')))
        }
    }

    private fun describe(catalog: ResourceCatalog, key: String, locale: String, night: Boolean): Item {
        val kind = when (key.substringBefore('/')) {
            "@string" -> Kind.TEXT
            "@color" -> Kind.COLOR
            "@dimen" -> Kind.SIZE
            "@style" -> Kind.STYLE
            "@drawable" -> Kind.DRAWABLE
            else -> Kind.THEME
        }
        fun value(dark: Boolean) = if (kind == Kind.STYLE)
            catalog.style(key, locale, dark).entries.joinToString("，") { "${it.key} ${it.value}" }
        else catalog.display(key, locale, dark)
        val day = value(false)
        val dark = value(true)
        val detail = if (day == dark) day.ifEmpty { "空字符串" } else "日间 $day\n夜间 $dark"
        val color = if (key.startsWith("@color/") || key.startsWith("?color/")) {
            if (night) dark else day
        } else null
        return Item(kind, key, detail, color)
    }

    fun search(query: String, kind: Kind?): List<Item> {
        val term = query.trim()
        return items.filter {
            (kind == null || kind == it.kind) && (term.isEmpty() || it.key.contains(term, true) ||
                it.detail.contains(term, true) || it.kind.label.contains(term))
        }
    }

    /** Resolve a single declaration off the UI thread. Refuse to jump into
     * replacement disk contents between opening the browser and selecting a row. */
    fun target(item: Item): NeLuaRun.Location? {
        if (item.kind == Kind.TABLE) return tables[item.key]
        if (item.kind == Kind.IMAGE) return null
        val target = layout.target(root, overlays, item.key) ?: return null
        val original = tables[File(target.path).relativeTo(root).invariantSeparatorsPath] ?: return null
        return target.takeIf {
            it.version == original.version && it.draft == original.draft
        }
    }
}
