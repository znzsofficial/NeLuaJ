package com.nekolaska.editor

import com.nekolaska.config.LibraryIndex
import com.nekolaska.config.ProjectClasses
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.RunSnapshot
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CancellationException
import javax.xml.parsers.SAXParserFactory

/** Source names only. Resource numbers belong exclusively to the final linker. */
internal class ProjectR private constructor(
    val name: String, private val root: File?, private val symbols: Set<Symbol>,
    private val libraries: LibraryIndex?
) {
    data class Symbol(val group: String, val field: String, val array: Boolean = false)

    fun members(owner: String): List<JavaSourceDeclarations.Member> {
        if (owner == name) return symbols.map { it.group }.distinct().sorted().map {
            JavaSourceDeclarations.Member(it, "$name\$$it", null, true)
        }
        val group = owner.removePrefix("$name\$")
        return symbols.filter { it.group == group }.sortedBy { it.field }.map {
            JavaSourceDeclarations.Member(it.field, if (it.array) "int[]" else "int", null, true)
        }
    }

    fun validate(drafts: Map<File, String>): Boolean {
        val root = root ?: return false
        if (libraries != null && !LibraryCache.validate(root, libraries)) return false
        if (libraries == null && LibraryCache.load(root) != null) return false
        return read(root, name, drafts, libraries, true)?.symbols == symbols
    }

    companion object {
        private const val XML_LIMIT = 256 * 1024
        private val identifier = Regex("[A-Za-z_][A-Za-z_0-9]*(?:[.][A-Za-z_][A-Za-z_0-9]*)*")
        private val types = setOf("string", "color", "dimen", "integer", "bool", "fraction", "id",
            "drawable", "array", "style", "plurals", "attr")
        private data class Cached(val stamp: BasicFileAttributes, val symbols: Set<Symbol>)
        private val cache = LinkedHashMap<File, Cached>(32, .75f, true)

        fun frozen(name: String, files: Map<String, ByteArray>, library: Set<Symbol>): ProjectR? {
            if (!ProjectClasses.accepts(name)) return null
            val symbols = library.toMutableSet()
            for ((path, bytes) in files) {
                if (Thread.currentThread().isInterrupted) throw CancellationException()
                symbols.addAll(declarations(path) {
                    if (bytes.size <= XML_LIMIT) bytes.decodeToString(throwOnInvalidSequence = true) else null
                })
                require(symbols.size <= 8192)
            }
            return if (symbols.isEmpty()) null else ProjectR(name, null, symbols, null)
        }

        fun read(root: File, name: String, drafts: Map<File, String>, libraries: LibraryIndex?,
                 verify: Boolean = false): ProjectR? {
            if (!ProjectClasses.accepts(name) || !name.endsWith(".R")) return null
            val source = FileMutationEngine.path(root.resolve("java/${name.replace('.', '/')}.java").path)
            if (!Files.notExists(source, NOFOLLOW_LINKS)) return null
            val symbols = mutableSetOf<Symbol>()
            if (libraries != null) symbols.addAll(LibraryCache.symbols(root, libraries) ?: return null)
            val folder = FileMutationEngine.path(root.resolve("res").path)
            var visited = 0
            var files = 0
            var bytes = 0L
            if (Files.isDirectory(folder, NOFOLLOW_LINKS)) Files.newDirectoryStream(folder).use { dirs ->
                for (dir in dirs) {
                    require(++visited <= ApplicationModules.MAX_ENTRIES)
                    if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) continue
                    Files.newDirectoryStream(dir).use { entries ->
                        for (path in entries) {
                            if (Thread.currentThread().isInterrupted) throw CancellationException()
                            require(++visited <= ApplicationModules.MAX_ENTRIES)
                            val key = "res/${dir.fileName}/${path.fileName}"
                            if (!RunSnapshot.androidResource(key)) continue
                            val info = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                            bytes += info.size()
                            require(info.isRegularFile && ++files <= RunSnapshot.ANDROID_RESOURCES &&
                                info.size() <= RunSnapshot.ANDROID_RESOURCE_LIMIT && bytes <= RunSnapshot.ANDROID_RESOURCE_TOTAL)
                            val file = path.toFile()
                            val draft = drafts[file]
                            val cached = if (draft == null && !verify) synchronized(cache) { cache[file] } else null
                            val names = if (cached != null && cached.stamp.fileKey() == info.fileKey() &&
                                cached.stamp.size() == info.size() && cached.stamp.lastModifiedTime() == info.lastModifiedTime())
                                cached.symbols else {
                                val result = declarations(key) { LuaDefinitions.read(file, XML_LIMIT, drafts)?.text }
                                if (draft == null) synchronized(cache) {
                                    cache[file] = Cached(info, result)
                                    if (cache.size > RunSnapshot.ANDROID_RESOURCES * 2) cache.remove(cache.keys.first())
                                }
                                result
                            }
                            symbols.addAll(names)
                            require(symbols.size <= 8192)
                        }
                    }
                }
            }
            return if (symbols.isEmpty()) null else ProjectR(name, root, symbols, libraries)
        }

        /** Called once per changed XML or decompressed archive. Never decode raw assets. */
        fun declarations(path: String, attributes: ((String?, String, String?) -> Unit)? = null,
                         read: () -> String?): Set<Symbol> {
            val type = path.substringAfter("res/").substringBefore('/').substringBefore('-')
            val found = linkedSetOf<Symbol>()
            val pending = mutableListOf<Triple<String?, String, String?>>()
            fun add(group: String, name: String?, array: Boolean = false) {
                if (name == null || name.length !in 1..240 || !identifier.matches(name)) return
                val field = name.replace('.', '_')
                if (!LuaAstParser.reserved(field)) found.add(Symbol(group, field, array))
                require(found.size <= 8192)
            }
            if (type != "values") add(type, path.substringAfterLast('/').substringBefore('.'))
            if (type == "raw" || !path.endsWith(".xml")) return found
            return try {
                val text = read()?.removePrefix("\uFEFF") ?: return emptySet()
                require(text.length <= XML_LIMIT && "<!DOCTYPE" !in text && "<!ENTITY" !in text && '\u0000' !in text)
                val handler = object : DefaultHandler() {
                    var depth = 0
                    var elements = 0
                    var styleable: String? = null
                    override fun startElement(uri: String, local: String, q: String, attrs: Attributes) {
                        require(++depth <= 64 && ++elements <= 4096 && attrs.length <= 128)
                        if (type != "values") {
                            for (i in 0 until attrs.length) {
                                val value = attrs.getValue(i)
                                if (value.startsWith("@+id/")) add("id", value.substring(5))
                            }
                            return
                        }
                        if (depth == 1) require(local == "resources")
                        val key = attrs.getValue("name") ?: return
                        if (attributes != null && local == "attr" && uri.isEmpty() &&
                            (depth == 2 || depth == 3 && styleable != null) &&
                            key.length in 1..96 && identifier.matches(key) && '.' !in key) {
                            val format = attrs.getValue("format")?.takeIf { it.length <= 128 }
                            pending.add(Triple(styleable, key, format))
                        }
                        if (depth == 2) when (local) {
                            "declare-styleable" -> {
                                styleable = key.takeIf { it.length in 1..96 && identifier.matches(it) }
                                add("styleable", key, true)
                            }
                            "string-array", "integer-array" -> add("array", key)
                            "item" -> attrs.getValue("type")?.takeIf { it in types }?.let { add(it, key) }
                            in types -> add(local, key)
                        } else if (depth == 3 && local == "attr" && styleable != null) {
                            add("styleable", "${styleable}_${key.replace(':', '_')}")
                            if (attrs.getValue("format") != null) add("attr", key)
                        }
                    }
                    override fun endElement(uri: String, local: String, q: String) {
                        if (depth-- == 2) styleable = null
                    }
                }
                SAXParserFactory.newInstance().apply { isNamespaceAware = true }
                    .newSAXParser().parse(InputSource(StringReader(text)), handler)
                if (attributes != null) for ((owner, key, format) in pending) attributes(owner, key, format)
                found
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptySet() }
        }
    }
}
