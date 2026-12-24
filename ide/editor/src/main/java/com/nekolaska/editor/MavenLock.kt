package com.nekolaska.editor

import com.nekolaska.language.RunSnapshot
import java.security.MessageDigest

/** Content pins for an explicitly imported batch. Never interpreted as a request to download. */
internal object MavenLock {
    const val LIMIT = 32 * 1024
    const val COUNT = 32
    private val path = Regex("libs/maven-[a-f0-9]{64}\\.lock")
    private val digest = Regex("[a-f0-9]{64}")
    private val coordinate = Regex("[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+")
    private const val HEX = "0123456789abcdef"

    fun isPath(name: String) = path.matches(name)

    fun hash(data: ByteArray) = buildString(64) {
        for (byte in MessageDigest.getInstance("SHA-256").digest(data)) {
            append(HEX[(byte.toInt() ushr 4) and 15])
            append(HEX[byte.toInt() and 15])
        }
    }

    fun create(repository: String, entries: Map<String, Pair<String, String>>): Pair<String, ByteArray> {
        require(repository == "CENTRAL" || repository == "GOOGLE") { "未知的 Maven 仓库" }
        require(entries.size in 1..RunSnapshot.LIBRARIES) { "Maven 依赖数量无效" }
        val bytes = buildString {
            append("nelua-maven-1\t").append(repository).append('\n')
            for ((file, pin) in entries.toSortedMap()) {
                require(RunSnapshot.library(file) && coordinate.matches(pin.first) && digest.matches(pin.second)) {
                    "无效的 Maven 依赖记录：$file"
                }
                append(file).append('\t').append(pin.first).append('\t').append(pin.second).append('\n')
            }
        }.encodeToByteArray()
        require(bytes.size <= LIMIT) { "Maven 锁文件过大" }
        return "maven-${hash(bytes)}.lock" to bytes
    }

    /** Verify against the exact binaries frozen for compilation or staged for publication. */
    fun verify(locks: Map<String, ByteArray>, files: Map<String, ByteArray>): Map<String, String> {
        require(locks.size <= COUNT) { "Maven 锁文件过多" }
        val names = mutableMapOf<String, String>()
        val hashes = mutableMapOf<String, String>()
        val modules = mutableMapOf<String, Pair<String, String>>()
        for ((lock, bytes) in locks) {
            val error = "Maven 锁文件无效或已改变：$lock"
            require(bytes.size <= LIMIT && lock == "libs/maven-${hash(bytes)}.lock") { error }
            val text = bytes.decodeToString()
            require(text.endsWith('\n') && text.count { it == '\n' } in 2..(RunSnapshot.LIBRARIES + 1)) { error }
            val lines = text.dropLast(1).split('\n')
            val pins = lines.drop(1).associate { line ->
                val parts = line.split('\t', limit = 3)
                require(parts.size == 3) { error }
                parts[0] to (parts[1] to parts[2])
            }
            val (_, canonical) = create(lines.first().substringAfter('\t'), pins)
            require(bytes.contentEquals(canonical)) { error }
            for ((file, pin) in pins) {
                val (gav, expected) = pin
                val module = gav.substringBeforeLast(':')
                require(modules.getOrPut(module) { pin } == pin && names.getOrPut(file) { gav } == gav) {
                    "Maven 依赖版本或路径冲突：$gav"
                }
                val data = requireNotNull(files[file]) { "缺少已锁定的 $file，请按 $gav 重新导入" }
                require(hashes.getOrPut(file) { hash(data) } == expected) { "$file 与 $gav 的 SHA-256 不符，请恢复原文件" }
            }
        }
        return names
    }
}
