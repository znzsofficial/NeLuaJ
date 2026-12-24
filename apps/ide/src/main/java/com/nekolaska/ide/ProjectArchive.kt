package com.nekolaska.ide

import com.nekolaska.home.ProjectContent
import com.nekolaska.home.LegacyProjectReview
import com.nekolaska.home.ProjectFileBudget
import com.nekolaska.home.ProjectInventory
import com.nekolaska.home.ProjectTree
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.io.FileMutationEngine
import com.nekolaska.io.ProjectEntryNames
import com.nekolaska.language.ApplicationModules
import com.nekolaska.language.RunSnapshot
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The caller owns both scratch files. No archive member is ever used as a filesystem path. */
internal object ProjectArchive {
    const val MAX_ZIP_BYTES = 20 * 1024 * 1024 + RunSnapshot.LIBRARY_TOTAL + RunSnapshot.ANDROID_RESOURCE_TOTAL

    /** Android may alias /data/user/0. Resolve only the platform-owned root. */
    fun scratchDirectory(cacheRoot: File): File {
        val dir = cacheRoot.toPath().toRealPath().resolve("project-zips").toFile()
        FileMutationEngine.rejectLinks(dir.toPath())
        check(dir.mkdir() || Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) { "无法创建导入导出缓存" }
        return dir
    }
    data class Summary(val files: Int, val skipped: Int)
    data class Restored(val root: File, val summary: Summary, val legacy: Boolean = false)
    enum class Verification { MATCH, DIFFERENT, UNAVAILABLE }

    /** Compare with the exact ZIP approved before launching SAF. Never read beyond the expected length + 1. */
    class Prepared(val summary: Summary, val size: Long, private val digest: ByteArray) {
        fun verify(cancelled: () -> Boolean, open: () -> InputStream?): Verification {
            active(cancelled)
            return try {
                val stream = open() ?: return Verification.UNAVAILABLE
                stream.use { input ->
                    val hash = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(32 * 1024)
                    var remaining = size
                    while (remaining > 0) {
                        active(cancelled)
                        val read = input.read(buffer, 0, minOf(remaining.toInt(), buffer.size))
                        if (read < 0) return Verification.DIFFERENT
                        if (read == 0) return Verification.UNAVAILABLE
                        hash.update(buffer, 0, read)
                        remaining -= read
                    }
                    active(cancelled)
                    if (input.read() == -1 && hash.digest().contentEquals(digest)) Verification.MATCH
                    else Verification.DIFFERENT
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                active(cancelled)
                Verification.UNAVAILABLE
            }
        }
    }

    private fun active(cancelled: () -> Boolean) {
        if (Thread.currentThread().isInterrupted || cancelled()) throw CancellationException("已取消传输")
    }

    fun export(root: File, target: File, cancelled: () -> Boolean): Summary =
        prepare(root, target, cancelled).summary

    fun prepare(root: File, target: File, cancelled: () -> Boolean): Prepared {
        active(cancelled)
        val source = AuthorizedProjectDirectory(root.path)
        val output = FileMutationEngine.path(target.path)
        require(!output.startsWith(source.root) && Files.isRegularFile(output, NOFOLLOW_LINKS)) { "导出缓存路径无效" }
        val inventory = ProjectInventory(source) { active(cancelled) }
        val digest = MessageDigest.getInstance("SHA-256")
        val versions = FileChannel.open(output, WRITE, NOFOLLOW_LINKS).use { channel ->
            require(channel.size() == 0L) { "导出缓存已被占用" }
            ZipOutputStream(DigestOutputStream(Channels.newOutputStream(channel), digest).buffered()).use { zip ->
                inventory.read { name, bytes, _ ->
                    ProjectContent.check(name, bytes)
                    zip.putNextEntry(ZipEntry(name))
                    for (offset in bytes.indices step 16384) {
                        active(cancelled)
                        zip.write(bytes, offset, minOf(16384, bytes.size - offset))
                    }
                    zip.closeEntry()
                }
            }
        }
        val skipped = inventory.skipped
        val size = Files.size(output)
        check(size in 1L..MAX_ZIP_BYTES.toLong()) { "导出文件超过 ZIP 限制" }
        check(inventory.read() == versions) { "导出期间工程已改变，请重试" }
        active(cancelled)
        return Prepared(Summary(versions.size, skipped), size, digest.digest())
    }

    fun importZip(archive: File, parent: File, folderName: String, cancelled: () -> Boolean): File =
        importZip(archive, AuthorizedProjectDirectory(parent.path), folderName, cancelled)

    fun importZip(archive: File, parent: AuthorizedProjectDirectory, folderName: String, cancelled: () -> Boolean): File =
        restore(archive, parent, folderName, cancelled).root

    fun restore(archive: File, parent: AuthorizedProjectDirectory, folderName: String, cancelled: () -> Boolean): Restored {
        active(cancelled)
        parent.requireActive()
        val input = FileMutationEngine.path(archive.path)
        require(Files.isRegularFile(input, NOFOLLOW_LINKS)) { "导入缓存不可用" }
        return FileChannel.open(input, READ, NOFOLLOW_LINKS).use { channel ->
            val members = ZipDirectory.read(channel) { active(cancelled) }
            val paths = destinations(members)
            val legacy = "nelua.json" !in paths.values
            val review = if (legacy) LegacyProjectReview() else null
            val root = ProjectTree.publish(parent, folderName, cancelled, legacy = legacy) { stage ->
                ZipInputStream(Channels.newInputStream(channel).buffered()).use { zip ->
                    for (entry in members) {
                        active(cancelled)
                        val bytes = readMember(zip, entry, cancelled)
                        val name = paths[entry.name] ?: continue
                        if (review != null) review.accept(name, bytes) else ProjectContent.check(name, bytes)
                        stage.write(name, bytes)
                    }
                    require(zip.nextEntry == null) { "ZIP 含未登记的文件" }
                }
            }
            Restored(root, Summary(paths.size, members.count { !it.directory } - paths.size), legacy)
        }
    }

    /** A single wrapper folder is optional. Check aliases and file/directory collisions even
     * in entries that will be skipped. Directories can be implicit or explicitly listed once. */
    private fun destinations(members: List<ZipDirectory.Member>): Map<String, String> {
        val declared = hashSetOf<String>()
        val nodes = hashMapOf<String, String>()
        for (member in members) {
            val name = member.name
            val raw = name.removeSuffix("/")
            require(raw.length in 1..481 && declared.add(name)) { "ZIP 路径无效或重复" }
            var end = 0
            for (part in raw.split('/')) {
                // Hidden names are filtered later, but . and .. must never become legal paths.
                require(ProjectEntryNames.valid(if (part.startsWith('.')) "x$part" else part) &&
                    part.toByteArray().size <= 255) { "ZIP 文件名无效" }
                end += part.length
                val path = raw.substring(0, end)
                val node = if (end < name.length) "$path/" else path
                val prior = nodes.putIfAbsent(path.lowercase(Locale.ROOT), node)
                require(prior == null || prior == node) { "ZIP 文件名或目录冲突：$path" }
                require(nodes.size <= ApplicationModules.MAX_ENTRIES) { "ZIP 目录过多" }
                end++
            }
        }
        fun configured(prefix: String) = prefix + "nelua.json" in declared || prefix + "init.lua" in declared
        val prefix = if ("main.lua" in declared && configured("")) "" else {
            val wrapper = declared.singleOrNull {
                it.count { c -> c == '/' } == 1 && it.endsWith("/main.lua") &&
                    ProjectEntryNames.valid(it.substringBefore('/')) &&
                    !ProjectEntryNames.ignored(it.substringBefore('/'), true) &&
                    configured(it.substringBefore('/') + "/")
            } ?: throw IllegalArgumentException("请选择单个工程的 ZIP，需要 main.lua 和 nelua.json 或旧版 init.lua")
            wrapper.removeSuffix("main.lua")
        }
        val paths = linkedMapOf<String, String>()
        val budget = ProjectFileBudget(legacy = prefix + "nelua.json" !in declared)
        for (member in members) {
            val name = member.name
            if (name == prefix) continue
            val relative = name.removePrefix(prefix).removeSuffix("/")
            val parts = relative.split('/')
            if (parts.indices.any { ProjectEntryNames.ignored(parts[it], it != parts.lastIndex || member.directory) })
                continue
            require(name.startsWith(prefix) && relative.length <= 240) { "ZIP 中有工程目录之外的内容或路径过长" }
            if (member.directory) continue
            budget.admit(relative, member.size.toLong())
            paths[name] = relative
        }
        return paths
    }

    private fun readMember(zip: ZipInputStream, meta: ZipDirectory.Member, cancelled: () -> Boolean): ByteArray {
        val local = requireNotNull(zip.nextEntry) { "ZIP 内容缺失" }
        require(local.name == meta.name && local.method == meta.method) { "ZIP 文件信息不一致" }
        val bytes = ByteArray(meta.size)
        var offset = 0
        while (offset < bytes.size) {
            active(cancelled)
            val count = zip.read(bytes, offset, minOf(16384, bytes.size - offset))
            require(count > 0) { "ZIP 内容不完整" }
            offset += count
        }
        // Reading to EOF also checks the data descriptor. Never drain an oversized stream.
        require(zip.read() == -1 && local.size == bytes.size.toLong() &&
            local.compressedSize == meta.compressed.toLong() && local.crc == meta.crc &&
            CRC32().apply { update(bytes) }.value == meta.crc) { "ZIP 长度或 CRC 不匹配：${meta.name}" }
        return bytes
    }
}

/** Preflight the small single-disk ZIP32 subset before opening any member. ZipInputStream
 * handles decompression and descriptors but by itself accepts missing central directories
 * and does not expose Unix symlink attributes. All offsets below are ZIP little-endian. */
private object ZipDirectory {
    data class Member(val name: String, val size: Int, val compressed: Int, val method: Int,
                      val flags: Int, val crc: Long, val offset: Int) {
        val directory get() = name.endsWith('/')
    }

    private const val END = 22
    private const val CENTRAL = 46
    private const val LOCAL = 30
    private const val BAD_ZIP = "ZIP 结构不完整或不支持"
    private fun ByteBuffer.u16(index: Int) = getShort(index).toInt() and 0xffff

    /** Absolute reads leave the channel positioned at the first local header for ZipInputStream. */
    private fun FileChannel.block(offset: Int, length: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(length).order(LITTLE_ENDIAN)
        while (buffer.hasRemaining()) require(read(buffer, offset.toLong() + buffer.position()) > 0) { BAD_ZIP }
        return buffer
    }

    fun read(channel: FileChannel, active: () -> Unit): List<Member> {
        val length = channel.size()
        require(length in END.toLong()..ProjectArchive.MAX_ZIP_BYTES.toLong()) { "ZIP 文件过大或不完整" }
        val start = maxOf(0, length.toInt() - END - 65535)
        val tail = channel.block(start, length.toInt() - start)
        val end = (tail.limit() - END downTo 0).firstOrNull {
            tail.getInt(it) == 0x06054b50 && it + END + tail.u16(it + 20) == tail.limit()
        } ?: throw IllegalArgumentException(BAD_ZIP)
        val count = tail.u16(end + 10)
        val size = tail.getInt(end + 12)
        val offset = tail.getInt(end + 16)
        require(tail.getInt(end + 4) == 0 && tail.u16(end + 8) == count &&
            count in 2..ApplicationModules.MAX_ENTRIES && size in count * CENTRAL..4 * 1024 * 1024 &&
            offset >= 0 && offset.toLong() + size == (start + end).toLong()) { BAD_ZIP }
        val central = channel.block(offset, size)
        val members = ArrayList<Member>(count)
        var p = 0
        var remaining = ApplicationModules.MAX_BYTES + RunSnapshot.TOTAL_ASSETS + RunSnapshot.TOTAL_JAVA +
            RunSnapshot.LIBRARY_TOTAL + RunSnapshot.ANDROID_RESOURCE_TOTAL
        repeat(count) {
            active()
            require(p + CENTRAL <= size && central.getInt(p) == 0x02014b50 && central.u16(p + 34) == 0) { BAD_ZIP }
            val nameSize = central.u16(p + 28)
            val next = p + CENTRAL + nameSize + central.u16(p + 30) + central.u16(p + 32)
            require(nameSize in 1..1536 && next <= size) { BAD_ZIP }
            val name = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(central.array(), p + CENTRAL, nameSize)).toString()
            val entry = Member(name, central.getInt(p + 24), central.getInt(p + 20), central.u16(p + 10),
                central.u16(p + 8), central.getInt(p + 16).toLong() and 0xffffffffL, central.getInt(p + 42))
            val type = central.u16(p + 40) and 0xf000
            require((type == 0 || type == (if (entry.directory) 0x4000 else 0x8000)) &&
                central.u16(p + 38) and 0x400 == 0) { "ZIP 不允许链接或特殊文件" }
            require(entry.flags and 0x080e == entry.flags &&
                (entry.method == ZipEntry.STORED || entry.method == ZipEntry.DEFLATED)) { "不支持加密或此压缩方式" }
            require(entry.size in 0..minOf(remaining, RunSnapshot.ASSET_BYTES) &&
                entry.compressed in 0..offset && (!entry.directory || entry.size == 0)) { "ZIP 解压大小无效或超限" }
            remaining -= entry.size
            members.add(entry)
            p = next
        }
        require(p == size) { BAD_ZIP }
        members.sortBy { it.offset }
        require(members.first().offset == 0) { BAD_ZIP }
        for ((i, entry) in members.withIndex()) {
            active()
            val next = members.getOrNull(i + 1)?.offset ?: offset
            require(entry.offset in 0..(offset - LOCAL) && next > entry.offset) { BAD_ZIP }
            val header = channel.block(entry.offset, LOCAL)
            require(header.getInt(0) == 0x04034b50 && header.u16(6) == entry.flags &&
                header.u16(8) == entry.method && header.u16(26) == entry.name.toByteArray().size) { BAD_ZIP }
            val streamed = entry.flags and 8 != 0
            fun matches(index: Int, expected: Int): Boolean {
                val value = header.getInt(index)
                return value == expected || streamed && value == 0
            }
            require(matches(14, entry.crc.toInt()) && matches(18, entry.compressed) &&
                matches(22, entry.size)) { BAD_ZIP }
            val dataEnd = entry.offset + LOCAL + header.u16(26) + header.u16(28) + entry.compressed
            val gap = next - dataEnd
            // Only the optional 12/16-byte descriptor may separate adjacent local records.
            require(if (!streamed) gap == 0 else gap == 12 || gap == 16) { BAD_ZIP }
            if (streamed) {
                val descriptor = channel.block(dataEnd, gap)
                val crcAt = gap - 12
                require((crcAt == 0 || descriptor.getInt(0) == 0x08074b50) &&
                    descriptor.getInt(crcAt) == entry.crc.toInt() &&
                    descriptor.getInt(crcAt + 4) == entry.compressed &&
                    descriptor.getInt(crcAt + 8) == entry.size) { BAD_ZIP }
            }
        }
        return members
    }
}
