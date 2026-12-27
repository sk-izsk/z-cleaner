package com.zsk.zcleaner.remote

import java.io.File
import java.io.IOException

/** A file or folder, here or on another device. */
data class Entry(val path: String, val name: String, val folder: Boolean, val size: Long, val time: Long, val link: Boolean = false)

/** The device or this phone said no, and the connection is fine. [message] is for the person. */
class Refused(override val message: String) : IOException(message)

/** Folders first and hidden ones last, then by name as people read them. */
fun List<Entry>.inOrder() = sortedWith(compareBy<Entry>({ !it.folder }, { it.name.startsWith(".") }).thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })

/** What this phone has in [path]. */
fun here(path: String): List<Entry> = File(path).listFiles().orEmpty()
    .map { Entry(it.path, it.name, it.isDirectory, if (it.isDirectory) 0 else it.length(), it.lastModified()) }.inOrder()

/** [name], or "name (1)" and so on when it is [taken], so that a copy never replaces anything. */
fun freeName(name: String, taken: (String) -> Boolean): String {
    if (!taken(name)) return name
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return generateSequence(1) { it + 1 }.map { "${name.take(dot)} ($it)${name.drop(dot)}" }.first { !taken(it) }
}

/** Safe as one folder or file name on this phone, whatever another device calls it. */
fun plainName(name: String): String = name.map { if (it in "/\\:*?\"<>|" || it < ' ') '_' else it }.joinToString("").trim().ifEmpty { "_" }
    .let { if (it.all { c -> c == '.' }) "_" else it }
