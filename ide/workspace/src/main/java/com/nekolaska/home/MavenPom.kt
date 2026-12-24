package com.nekolaska.home

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.nio.ByteBuffer
import javax.xml.parsers.SAXParserFactory

/** Metadata only. Never interpret relativePath, repository URLs, plugins or local settings. */
internal class MavenPom private constructor(val name: String) {
    private val children = mutableListOf<MavenPom>()
    private val body = StringBuilder()
    val text: String get() {
        require(children.isEmpty()) { "POM $name 需要单个文本值" }
        return body.toString().trim()
    }
    operator fun get(tag: String): MavenPom? {
        val items = all(tag)
        require(items.size <= 1) { "POM 重复声明 $tag" }
        return items.firstOrNull()
    }
    fun all(tag: String) = children.filter { it.name == tag }
    fun properties() = buildMap<String, String> {
        for (child in children)
            require(size < 512 && put(child.name, child.text) == null) { "POM 属性重复或过多" }
    }

    companion object {
        fun parse(bytes: ByteArray): MavenPom {
            val xml = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            require("<!DOCTYPE" !in xml && "<!ENTITY" !in xml && '\u0000' !in xml) { "禁止 POM 文档类型和实体声明" }
            val document = MavenPom("")
            val stack = ArrayDeque<MavenPom>()
            stack.add(document)
            var elements = 0
            val factory = SAXParserFactory.newInstance().apply {
                isValidating = false
                isNamespaceAware = true
            }
            factory.newSAXParser().parse(InputSource(StringReader(xml)), object : DefaultHandler() {
                override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
                    throw SAXException("禁止 POM 外部实体")
                override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
                    require(stack.size <= 32 && ++elements <= 4096) { "POM 层级过深或节点过多" }
                    require(uri.isEmpty() || uri == "http://maven.apache.org/POM/4.0.0" ||
                        uri == "https://maven.apache.org/POM/4.0.0") { "不支持的 POM 命名空间" }
                    val item = MavenPom(localName)
                    stack.last().children.add(item)
                    stack.add(item)
                }
                override fun characters(ch: CharArray, start: Int, length: Int) {
                    stack.last().body.append(ch, start, length)
                }
                override fun endElement(uri: String, localName: String, qName: String) {
                    stack.removeLast()
                }
            })
            val project = requireNotNull(document["project"]) { "缺少 POM project" }
            require(project["modelVersion"]?.text == "4.0.0") { "仅支持 POM 4.0.0" }
            require(project["distributionManagement"]?.get("relocation") == null) { "请直接填写迁移后的坐标" }
            for (profile in project["profiles"]?.all("profile").orEmpty()) {
                require(profile["dependencies"] == null && profile["dependencyManagement"] == null &&
                    profile["properties"] == null) { "不支持通过 profile 改变依赖或属性" }
            }
            return project
        }
    }
}
