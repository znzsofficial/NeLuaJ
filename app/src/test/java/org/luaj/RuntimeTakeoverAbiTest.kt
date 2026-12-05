package org.luaj

import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes.ACC_PROTECTED
import org.objectweb.asm.Opcodes.ACC_PUBLIC
import org.objectweb.asm.Opcodes.ACC_STATIC
import org.objectweb.asm.tree.ClassNode
import java.util.zip.ZipFile

class RuntimeTakeoverAbiTest {
    private data class Member(val name: String, val descriptor: String, val method: Boolean)

    @Test fun sourceTakeoversPreserveTheBundledPublicAndProtectedMembers() {
        val baseline = checkNotNull(System.getProperty("neluaj.luaRuntimeBaseline"))
        val takeovers = checkNotNull(System.getProperty("neluaj.luaRuntimeTakeovers")).split(',')
        val problems = mutableListOf<String>()
        ZipFile(baseline).use { archive ->
            for (name in takeovers) {
                val path = "$name.class"
                val entry = archive.getEntry(path) ?: continue
                val original = archive.getInputStream(entry).use { it.readBytes() }
                val replacement = checkNotNull(javaClass.classLoader.getResourceAsStream(path)) { "Missing $path" }
                    .use { it.readBytes() }
                val current = members(replacement)
                for ((member, access) in members(original)) {
                    if ((access and (ACC_PUBLIC or ACC_PROTECTED)) == 0) continue
                    val actual = current[member]
                    val required = if ((access and ACC_PUBLIC) != 0) ACC_PUBLIC else ACC_PUBLIC or ACC_PROTECTED
                    if (actual == null || (actual and required) == 0 || (actual and ACC_STATIC) != (access and ACC_STATIC)) {
                        problems += "$name: ${member.name}${member.descriptor}"
                    }
                }
            }
        }
        assertTrue("Missing or incompatible runtime members:\n${problems.joinToString("\n")}", problems.isEmpty())
    }

    private fun members(bytes: ByteArray): Map<Member, Int> {
        val type = ClassNode()
        ClassReader(bytes).accept(type, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
        return buildMap {
            for (field in type.fields) put(Member(field.name, field.desc, false), field.access)
            for (method in type.methods) put(Member(method.name, method.desc, true), method.access)
        }
    }
}
