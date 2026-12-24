package com.nekolaska.io

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Model an existing project and a newly created replacement with distinct identities. */
internal fun createReplacementDirectory(project: Path): Path {
    val replacement = Files.createDirectory(project.resolveSibling("replacement"))
    val original = Files.readAttributes(project, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    // The Windows desktop provider can return null file keys and identical creation
    // times even after an intervening write. Exercise the timestamp fallback deterministically.
    if (original.fileKey() == null && System.getProperty("os.name").orEmpty().startsWith("Windows")) {
        val time = FileTime.fromMillis(original.creationTime().toMillis() - 10_000)
        Files.setAttribute(replacement, "basic:creationTime", time, NOFOLLOW_LINKS)
        check(Files.getAttribute(replacement, "basic:creationTime", NOFOLLOW_LINKS) != original.creationTime())
    }
    return replacement
}
