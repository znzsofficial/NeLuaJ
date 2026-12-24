package com.nekolaska.apk

import com.nekolaska.language.RunSnapshot
import com.reandroid.apk.ApkModule
import com.reandroid.archive.ByteInputSource
import com.reandroid.arsc.chunk.PackageBlock
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.value.ResConfig
import com.reandroid.xml.XMLFactory
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.zip.CRC32

/** Link into the actual template so its DEX resource constants keep their original IDs. */
object AndroidResources {
    data class FileInfo(val size: Long, val crc: Long)

    /** A resource-only APK uses an independent package ID, never the IDE's 0x7f. */
    data class Preview(val linked: Linked, val bytes: ByteArray)

    @JvmStatic
    fun preview(packageName: String, sources: Map<String, ByteArray>, check: Runnable): Preview {
        ApkModule().use { apk ->
            val table = TableBlock()
            table.newPackage(0x7e, packageName)
            apk.tableBlock = table
            val linked = link(apk, sources, emptySet()) { check.run() }
            apk.refreshTable()
            check.run()
            return Preview(linked, apk.writeApkBytes())
        }
    }
    private data class FileEntry(val path: String, val type: String, val name: String, val config: ResConfig,
                                 val bytes: ByteArray, val xml: String?)

    class Linked(
        val files: Map<String, FileInfo>,
        private val ids: Map<Pair<String, String>, Int>,
        val styleables: Map<String, IntArray> = emptyMap(),
        indices: Map<String, Int> = emptyMap()
    ) {
        val symbols = ids.keys.groupBy { it.first }.mapValues { (_, names) ->
            names.associate { it.second to ids.getValue(it) }
        } + if (indices.isEmpty()) emptyMap() else mapOf("styleable" to indices)
        fun verify(table: TableBlock) {
            val pkg = table.pickOne()
            for ((key, id) in ids) {
                require(pkg.getResource(key.first, key.second)?.resourceId == id) {
                    "资源链接校验失败 ${key.first}/${key.second}"
                }
            }
        }
    }

    fun link(apk: ApkModule, sources: Map<String, ByteArray>, reserved: Set<String>, check: () -> Unit): Linked {
        if (sources.isEmpty()) return Linked(emptyMap(), emptyMap())
        val pkg = apk.tableBlock.pickOne()
        val values = AndroidValues(pkg)
        val files = mutableListOf<FileEntry>()
        val ids = mutableSetOf<String>()
        val refs = mutableSetOf<Pair<String, String>>()
        val names = mutableSetOf<Triple<String, String, String>>()
        for ((path, bytes) in sources.toSortedMap()) {
            check()
            require(RunSnapshot.androidResource(path) && path !in reserved) { "无效或冲突的 Android 资源 $path" }
            val dir = path.split('/')[1]
            val type = dir.substringBefore('-')
            if (type == "values") {
                values.declare(path, bytes)
                continue
            }
            val name = path.substringAfterLast('/').substringBefore('.')
            val config = ResConfig()
            val unknown = config.parseQualifiers(dir.removePrefix(type))
            require(unknown.isNullOrEmpty()) { "不支持的资源限定 $path" }
            require(names.add(Triple(type, name, config.qualifiers))) { "资源重名 $path" }
            val xml = if (type != "raw" && path.endsWith(".xml")) at(path) {
                inspect(bytes, ids, refs)
            } else null
            files.add(FileEntry(path, type, name, config, bytes, xml))
        }
        if (files.any { it.xml != null } || sources.keys.any { it.startsWith("res/values") })
            apk.initializeAndroidFramework(36)
        val linked = mutableMapOf<Pair<String,String>,Int>()
        for (file in files) {
            val key = file.type to file.name
            require(key in linked || pkg.getResource(file.type, file.name) == null) { "资源与已有定义冲突 ${file.path}" }
            val entry = pkg.getOrCreate(file.config, file.type, file.name)
            entry.setValueAsString(file.path)
            linked[key] = entry.resourceId
        }
        for (name in ids.sorted()) {
            if (pkg.getResource("id", name) == null)
                pkg.getOrCreate("", "id", name).setValueAsBoolean(false)
        }
        pkg.refreshFull()
        for ((type, name) in refs) require(pkg.getResource(type, name) != null) { "缺少资源 @$type/$name" }
        check()
        values.encode()
        for ((type, name) in values.symbols() + ids.map { "id" to it }) {
            linked[type to name] = requireNotNull(pkg.getResource(type, name)) { "资源未生成 $type/$name" }.resourceId
        }
        val indices = mutableMapOf<String, Int>()
        val arrays = values.styleables().mapValues { (style, attrs) ->
            val members = attrs.map { attr ->
                val table = if (attr.startsWith("android:")) apk.tableBlock.getPackageBlockById(1) else pkg
                val name = attr.substringAfter(':')
                val id = table?.getResource("attr", name)?.resourceId
                    ?: apk.tableBlock.getResource("android", "attr", name)?.resourceId
                    ?: error("未声明的属性 $style/$attr")
                attr to id
            }.sortedBy { it.second }
            members.forEachIndexed { index, (attr, _) ->
                val field = style + "_" + attr.replace(':', '_')
                require(indices.put(field, index) == null) { "重复 styleable 字段 $field" }
            }
            members.map { it.second }.toIntArray()
        }
        val added = mutableMapOf<String, FileInfo>()
        var total = 0L
        for (file in files) {
            check()
            val data = if (file.xml == null) file.bytes else at(file.path) { binaryXml(pkg, file.xml) }
            total += data.size
            require(total <= 16L * 1024 * 1024) { "编译后资源超过 16 MiB" }
            apk.add(ByteInputSource(data, file.path))
            added[file.path] = FileInfo(data.size.toLong(), CRC32().apply { update(data) }.value)
        }
        return Linked(added, linked, arrays, indices)
    }

    private inline fun <T> at(path: String, action: () -> T): T = try {
        action()
    } catch (e: Exception) {
        throw IllegalArgumentException("$path：${e.message}", e)
    }

    private val id = Regex("@[+]id/([a-zA-Z_][a-zA-Z_0-9]*)")
    private val reference = Regex("@([a-z]+)/([a-zA-Z_][a-zA-Z_0-9.]*)")

    private fun inspect(bytes: ByteArray, ids: MutableSet<String>, refs: MutableSet<Pair<String,String>>): String {
        require(bytes.size <= 256 * 1024) { "XML 超过 256 KiB" }
        val text = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        require("<!DOCTYPE" !in text && "<!ENTITY" !in text && '\u0000' !in text) { "不支持 DTD 或二进制 XML" }
        val parser = XMLFactory.newPullParser(StringReader(text))
        var nodes = 0
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType != XmlPullParser.START_TAG) continue
            require(++nodes <= 4096 && parser.depth <= 64 && parser.attributeCount <= 128) { "XML 超出结构限制" }
            for (i in 0 until parser.attributeCount) {
                val value = parser.getAttributeValue(i)
                id.matchEntire(value)?.let { ids.add(it.groupValues[1]) }
                reference.matchEntire(value)?.let { refs.add(it.groupValues[1] to it.groupValues[2]) }
            }
            require(ids.size <= 4096 && refs.size <= 8192) { "资源引用数量超限" }
        }
        require(nodes > 0) { "缺少 XML 根节点" }
        return text
    }

    private fun binaryXml(pkg: PackageBlock, xml: String): ByteArray {
        val document = ResXmlDocument()
        document.packageBlock = pkg
        document.parse(XMLFactory.newPullParser(StringReader(xml)))
        document.refreshFull()
        return document.bytes
    }
}
