package com.nekolaska.apk

import com.reandroid.arsc.chunk.PackageBlock
import com.reandroid.arsc.coder.xml.XmlCoder
import com.reandroid.arsc.value.Entry
import com.reandroid.arsc.value.ResConfig
import com.reandroid.arsc.value.ValueType
import com.reandroid.xml.XMLElement
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.util.concurrent.CancellationException
import javax.xml.parsers.SAXParserFactory

/** Values and file resources share a package. Resolve references only after
 * all names have IDs. A failed pass invalidates this in-memory build. */
internal class AndroidValues(private val pkg: PackageBlock) {
    private data class Pending(val path: String, val type: String, val xml: XMLElement, val entry: Entry)
    private val pending = linkedMapOf<String, Pending>()
    private val owned = linkedSetOf<Pair<String, String>>()
    private val groups = linkedMapOf<String, LinkedHashSet<String>>()
    fun symbols(): Set<Pair<String, String>> = owned.toSet()
    /** Styleables describe R arrays, never actual resources. Preserve XML order here. */
    fun styleables(): Map<String, List<String>> = groups.mapValues { it.value.toList() }
    private var nodes = 0
    private var bytesRead = 0
    private var finished = false

    fun declare(path: String, bytes: ByteArray) = at(path) {
        check(!finished)
        val qualifiers = requireNotNull(file.matchEntire(path)) { "无效的 values 资源路径" }.groupValues[1]
        require(bytes.size in 1..262144 && bytesRead + bytes.size <= 2 * 1024 * 1024) { "values XML 超出读取限制" }
        bytesRead += bytes.size
        val config = ResConfig()
        if (qualifiers.isNotEmpty()) {
            val errors = config.parseQualifiers(qualifiers)
            require(errors.isNullOrEmpty() && config.qualifiers == qualifiers) { "无法识别或顺序错误的资源限定符 $qualifiers" }
        }
        // Decode exactly once. The SAX parser receives characters, so a
        // declaration cannot switch encodings to evade the DTD check.
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        require("<!DOCTYPE" !in text && "<!ENTITY" !in text && '\u0000' !in text) { "不支持 DTD、实体声明或二进制 XML" }
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(InputSource(StringReader(text)), Reader(path, config))
    }

    fun encode() {
        check(!finished)
        finished = true
        for ((group, names) in groups) for (name in names) {
            if (!name.startsWith("android:")) require(pkg.getResource("attr", name) != null) {
                "$group 引用了未声明的属性 $name"
            }
        }
        val coder = XmlCoder().VALUES_XML
        for ((key, item) in pending.entries.sortedBy { it.value.type != "attr" }) at("${item.path} $key") {
            val (_, type, xml, entry) = item
            if (type in bags) coder.encodeBag(xml, entry)
            else {
                coder.encodeScalar(xml, entry)
                val value = entry.valueType
                val valid = when {
                    value == ValueType.REFERENCE || value == ValueType.ATTRIBUTE || value == ValueType.NULL -> true
                    type == "string" -> value == ValueType.STRING
                    type == "integer" -> value == ValueType.DEC || value == ValueType.HEX
                    type == "bool" || type == "id" -> value == ValueType.BOOLEAN
                    type == "dimen" -> value == ValueType.DIMENSION
                    type == "fraction" -> value == ValueType.FRACTION
                    else -> value.isColor
                }
                require(valid) { "资源值与 $type 类型不匹配" }
            }
        }
    }

    private fun at(path: String, operation: () -> Unit) {
        if (Thread.currentThread().isInterrupted) throw CancellationException()
        try { operation() }
        catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { throw IllegalArgumentException("$path：${failure.message}", failure) }
    }

    private inner class Reader(val path: String, val config: ResConfig) : DefaultHandler() {
        private var depth = 0
        private lateinit var root: XMLElement
        private lateinit var current: XMLElement
        private lateinit var type: String
        private val value = StringBuilder()
        private val keys = hashSetOf<String>()
        private var group: LinkedHashSet<String>? = null
        private var attr: String? = null
        private var format: String? = null
        private var optionTag: String? = null

        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("不支持外部实体")

        override fun startElement(uri: String, local: String, qName: String, attrs: Attributes) {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
            require(uri.isEmpty() && ++nodes <= 8192 && attrs.length <= 8) { "不支持命名空间元素或资源节点过多" }
            val fields = mutableMapOf<String, String>()
            for (i in 0 until attrs.length) {
                val ns = attrs.getURI(i)
                if (ns == "http://schemas.android.com/tools") continue
                require(ns.isEmpty()) { "不支持属性 ${attrs.getQName(i)}" }
                fields[attrs.getLocalName(i)] = attrs.getValue(i)
            }
            when (++depth) {
                1 -> require(local == "resources") { "根元素必须是 resources" }
                2 -> when (local) {
                    "declare-styleable" -> {
                        val name = name(fields)
                        require(name !in groups) { "重复的 declare-styleable $name" }
                        group = linkedSetOf<String>().also { groups[name] = it }
                    }
                    "attr" -> attribute(fields)
                    else -> declareValue(local, fields)
                }
                3 -> when {
                    group != null -> {
                        require(local == "attr") { "declare-styleable 只接受 attr 子元素" }
                        attribute(fields)
                    }
                    attr != null -> option(local, fields)
                    else -> child(local, fields)
                }
                4 -> {
                    require(group != null && attr != null) { "不支持嵌套的资源内容" }
                    option(local, fields)
                }
                else -> error("不支持嵌套的资源内容")
            }
            require(fields.isEmpty()) { "不支持的属性 ${fields.keys.joinToString()}" }
            value.clear()
        }

        private fun name(fields: MutableMap<String, String>, platform: Boolean = false): String {
            val name = fields.remove("name")
            require(name != null && name.length <= 240 &&
                identifier.matches(if (platform) name.removePrefix("android:") else name)) { "资源名无效 $name" }
            return name
        }

        private fun attribute(fields: MutableMap<String, String>) {
            val key = name(fields, group != null)
            require(group?.add(key) != false) { "重复的 styleable 属性 $key" }
            attr = key
            format = fields.remove("format")
            optionTag = null
            keys.clear()
            root = XMLElement("attr")
            root.setAttribute("name", key)
            format?.let {
                val types = it.split('|').map { t -> t.trim() }.distinct()
                require(types.all { t -> t in formats }) { "不支持的 attr 格式 $it" }
                // ARSCLib's internal spellings differ from Android XML.
                val values = types.filterNot { t -> t == "enum" || t == "flags" }
                if (values.isNotEmpty()) root.setAttribute("formats", values.joinToString("|") { t ->
                    if (t == "boolean") "bool" else t
                })
            }
        }

        private fun option(tag: String, fields: MutableMap<String, String>) {
            require((tag == "enum" || tag == "flag") && (optionTag == null || optionTag == tag)) {
                "attr 仅接受同类 enum 或 flag 子元素"
            }
            optionTag = tag
            val key = name(fields)
            require(keys.add(key)) { "重复的属性选项 $key" }
            val number = fields.remove("value")
            require(number != null && (number.toIntOrNull() != null ||
                number.startsWith("0x") && number.drop(2).toUIntOrNull(16) != null)) { "属性选项需要整数值" }
            if (pkg.getResource("id", key) == null) {
                val id = XMLElement("id")
                id.setAttribute("name", key)
                register("id", key, id)
            }
            root.newElement(tag).apply {
                setAttribute("name", key)
                addText(number)
            }
        }

        private fun register(type: String, name: String, xml: XMLElement) {
            val symbol = "$type/$name"
            val key = "${config.qualifiers}:$symbol"
            require(pending.size < 2048) { "values 资源条目过多" }
            require(key !in pending) { "重复资源 $symbol，已在 ${pending[key]?.path} 声明" }
            if (owned.add(type to name)) require(pkg.getResource(type, name) == null) { "与底包资源冲突 $symbol" }
            val entry = pkg.getOrCreate(config, type, name)
            entry.ensureComplex(type in bags)
            pending[key] = Pending(path, type, xml, entry)
        }

        private fun declareValue(tag: String, fields: MutableMap<String, String>) {
            val name = name(fields)
            type = when (tag) {
                "integer-array", "string-array" -> "array"
                "item" -> fields.remove("type").orEmpty()
                else -> tag
            }
            require(type in scalars || tag != "item" && type in bags) { "不支持的资源类型 $type" }
            root = XMLElement(if (tag == "item") type else tag)
            current = root
            keys.clear()
            root.setAttribute("name", name)
            if (type == "style") {
                val parent = fields.remove("parent") ?: name.substringBeforeLast('.', "")
                if (parent.isNotEmpty()) root.setAttribute("parent", when {
                    parent.startsWith('@') -> parent
                    parent.startsWith("android:") -> "@android:style/" + parent.removePrefix("android:")
                    else -> "@style/$parent"
                })
            } else {
                for (metadata in listOf("translatable", "formatted")) fields.remove(metadata)?.let {
                    require(it == "true" || it == "false") { "$metadata 需要布尔值" }
                }
            }
            register(type, name, root)
        }

        private fun child(tag: String, fields: MutableMap<String, String>) {
            require(tag == "item" && type in setOf("array", "plurals", "style")) { "不支持 $type 的子元素 $tag" }
            current = root.newElement(tag)
            if (type == "array") return
            val key = if (type == "style") "name" else "quantity"
            val name = requireNotNull(fields.remove(key)) { "item 缺少 $key" }
            if (type == "style") require(name.length <= 248 && identifier.matches(name.removePrefix("android:"))) { "样式属性无效 $name" }
            else require(name in quantities) { "无效复数类别 $name" }
            require(keys.add(name)) { "重复的 $key $name" }
            current.setAttribute(key, name)
        }

        private fun content() = attr == null && group == null && (depth == 3 || depth == 2 && type !in bags)

        override fun characters(chars: CharArray, start: Int, length: Int) {
            if (content()) value.append(chars, start, length)
            else require((start until start + length).all { chars[it].isWhitespace() }) { "意外的资源文本" }
        }

        override fun endElement(uri: String, local: String, qName: String) {
            if (content()) {
                val raw = value.toString().trim()
                if (type == "id") require(raw.isEmpty()) { "id 只能声明名称" }
                else current.addText(raw)
            }
            if (local == "attr") {
                val key = requireNotNull(attr)
                if (format != null || optionTag != null) {
                    require(!key.startsWith("android:")) { "不能重定义框架属性 $key" }
                    require(format != "enum" && format != "flags" || optionTag != null) { "属性 $key 缺少选项" }
                    register("attr", key, root)
                } else require(group != null) { "attr 需要 format 或选项" }
                attr = null
            }
            if (local == "declare-styleable") group = null
            if (local == "plurals") require("other" in keys) { "plurals 缺少 other" }
            depth--
        }
    }

    private companion object {
        val file = Regex("""(?:res/)?values((?:-[a-zA-Z0-9+]+){0,24})/[a-zA-Z0-9_][a-zA-Z0-9_.-]*\.xml""")
        val identifier = Regex("""[A-Za-z_][A-Za-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)*""")
        val scalars = setOf("string", "color", "dimen", "integer", "bool", "fraction", "id", "drawable")
        val bags = setOf("array", "style", "plurals", "attr")
        val quantities = setOf("zero", "one", "two", "few", "many", "other")
        val formats = setOf("reference", "string", "integer", "boolean", "color", "float", "dimension", "fraction", "enum", "flags")
    }
}
