package com.jonnyzzz.blood.tool

import com.intellij.openapi.util.io.NioFiles
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/**
 * A copy of the [source] folder in [target], which has the text of the editors instead of what is saved. `blood` reads only files, and no
 * links. Only what has changed is copied again. Before 0.0.23, `blood` adds a folder `.blood` for its next check, which stays.
 */
class Mirror(private val source: Path, val target: Path, private val maxFiles: Int = 10_000, private val maxBytes: Long = 200L shl 20) {
    private data class Stamp(val size: Long, val time: FileTime)

    /** `null` for a file with the text of an editor. */
    private val copied = HashMap<Path, Stamp?>()

    init {
        // Of an IDE that crashed
        NioFiles.deleteRecursively(target)
    }

    /** Says whether the copy is complete. It isn't if there is too much to copy. [texts] are by their paths in [source]. */
    @Throws(IOException::class)
    fun update(texts: Map<Path, String>): Boolean {
        val found = HashMap<Path, Stamp>()
        var bytes = 0L
        Files.walkFileTree(source, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(folder: Path, attributes: BasicFileAttributes): FileVisitResult {
                val name = folder.fileName?.toString().orEmpty()
                return if (folder != source && (name.startsWith(".") || name == "node_modules")) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                if (!attributes.isRegularFile) return FileVisitResult.CONTINUE
                found[source.relativize(file)] = Stamp(attributes.size(), attributes.lastModifiedTime())
                bytes += attributes.size()
                return if (found.size > maxFiles || bytes > maxBytes) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
            }

            // It may have been deleted right now
            override fun visitFileFailed(file: Path, problem: IOException): FileVisitResult = FileVisitResult.CONTINUE
        })
        if (found.size > maxFiles || bytes > maxBytes) return false
        for (gone in copied.keys - found.keys) {
            Files.deleteIfExists(target.resolve(gone))
            copied.remove(gone)
        }
        for ((path, stamp) in found) {
            val file = target.resolve(path)
            val text = texts[path]
            if (text != null) {
                Files.createDirectories(file.parent)
                Files.writeString(file, text)
                copied[path] = null
            } else if (copied[path] != stamp) {
                Files.createDirectories(file.parent)
                Files.copy(source.resolve(path), file, StandardCopyOption.REPLACE_EXISTING)
                copied[path] = stamp
            }
        }
        return true
    }
}
