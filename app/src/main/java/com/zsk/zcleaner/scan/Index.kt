package com.zsk.zcleaner.scan

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

const val BIN_DIR = ".zcleaner-bin"

class FileEntry(val path: String, val size: Long, val time: Long) {
    val name get() = path.substringAfterLast('/')
    val ext get() = name.substringAfterLast('.', "").lowercase()

    fun node(tick: Boolean = true, pkg: String? = null, detail: String? = null, keep: String? = null) =
        Node(path, name, size, time = time, pkg = pkg, detail = detail, tick = tick, keep = keep)
}

/** Every file in shared storage, read once per scan. Links are never followed. */
class Index(val roots: List<String>, files: List<FileEntry>, val dirs: List<String>, val apps: List<ChatApp> = ChatApp.all) {
    val files = files.sortedBy { it.path }

    fun rel(path: String): String {
        val root = roots.first { path.startsWith("$it/") }
        return path.substring(root.length + 1)
    }

    fun under(dir: String): List<FileEntry> {
        val prefix = "$dir/"
        val at = files.binarySearch { it.path.compareTo(prefix) }
        val from = if (at < 0) -at - 1 else at
        var to = from
        while (to < files.size && files[to].path.startsWith(prefix)) to++
        return files.subList(from, to)
    }

    companion object {
        fun walk(roots: List<File>, apps: List<ChatApp> = ChatApp.all, onFile: (Int) -> Unit = {}): Index {
            val files = ArrayList<FileEntry>()
            val dirs = ArrayList<String>()
            for (root in roots) {
                val base = root.toPath()
                Files.walkFileTree(base, object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (dir == base) return FileVisitResult.CONTINUE
                        if (dir.parent == base && dir.fileName.toString() == BIN_DIR) return FileVisitResult.SKIP_SUBTREE
                        dirs += dir.toString()
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isRegularFile)
                            files += FileEntry(file.toString(), attrs.size(), attrs.lastModifiedTime().toMillis())
                        onFile(files.size)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, e: IOException) = FileVisitResult.CONTINUE

                    override fun postVisitDirectory(dir: Path, e: IOException?) = FileVisitResult.CONTINUE
                })
            }
            return Index(roots.map { it.path }, files, dirs, apps)
        }

        /** Reads `stat -c '%s %Y %n'` lines and drops anything outside [dir]. */
        fun parseStat(text: String, dir: String): List<FileEntry> = text.lineSequence().mapNotNull { line ->
            val a = line.indexOf(' ')
            val b = line.indexOf(' ', a + 1)
            if (a <= 0 || b <= a) return@mapNotNull null
            val path = line.substring(b + 1)
            val size = line.substring(0, a).toLongOrNull() ?: return@mapNotNull null
            val time = line.substring(a + 1, b).toLongOrNull() ?: return@mapNotNull null
            if (!path.startsWith("$dir/") || "/../" in path) null else FileEntry(path, size, time * 1000)
        }.toList()
    }
}

enum class Type(val title: String, private val exts: Set<String>) {
    PHOTO("Photos", setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "avif", "dng")),
    VIDEO("Videos", setOf("mp4", "mkv", "webm", "3gp", "mov", "avi", "m4v", "gif")),
    AUDIO("Audio", setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr")),
    DOCUMENT("Documents", setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "epub", "odt", "zip", "rar", "7z")),
    OTHER("Other files", emptySet());

    companion object {
        private val byExt = entries.flatMap { type -> type.exts.map { it to type } }.toMap()

        fun of(entry: FileEntry) = byExt[entry.ext] ?: OTHER
    }
}
