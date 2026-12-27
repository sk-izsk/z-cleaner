package com.zsk.zcleaner.scan

import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.access.Level

/** Android's own prompt clears the shared caches of every app at once. */
const val SHARED_ALL = "shared:all"
const val PRIVATE = "private:"

class Caches(val nodes: List<Node>, /** Cache this phone cannot reach yet. */ val locked: Long)

fun caches(
    index: Index,
    rules: List<CacheRule>,
    apps: List<AppInfo>,
    level: Level,
    autoTap: Boolean,
    /** Root only: the top folders inside each app's private cache. */
    inside: Map<String, List<FileEntry>>,
    now: Long,
): Caches {
    val names = apps.associate { it.pkg to it.label }
    val parts = HashMap<String?, HashMap<String, ArrayList<Node>>>()
    fun add(pkg: String?, part: String, node: Node) {
        parts.getOrPut(pkg) { HashMap() }.getOrPut(part) { ArrayList() } += node
    }
    for (file in index.files) {
        val rel = index.rel(file.path)
        val (area, path) = when {
            rel.startsWith("Android/data/", true) -> Area.PUBLIC_DATA to rel.substring(13)
            rel.startsWith("Android/media/", true) -> Area.PUBLIC_MEDIA to rel.substring(14)
            rel.startsWith("Android/", true) -> continue
            else -> Area.SDCARD to rel
        }
        val pkg = path.substringBefore('/')
        if (area != Area.SDCARD && pkg !in names) continue
        // Install files have their own group, which knows whether they are still needed and uses the bin.
        if (area == Area.SDCARD && file.ext == "apk") continue
        // A file written a moment ago may still be in use.
        if (now - file.time in 0..60_000) continue
        if (area == Area.PUBLIC_DATA && path.startsWith("$pkg/cache/", true)) {
            add(pkg, "Cache files", file.node(pkg = pkg))
            continue
        }
        val rule = rules.firstOrNull { it.matches(area, path, names.keys) } ?: continue
        val owner = if (area == Area.SDCARD) rule.owner(names.keys) else pkg
        add(owner, rule.label, file.node(pkg = owner))
    }
    var locked = 0L
    for (app in apps) {
        if (level == Level.ROOT) inside[app.pkg]?.forEach { add(app.pkg, "Inside the app", it.node(pkg = app.pkg)) }
        else if (app.privateCache >= 50_000) {
            if (level == Level.ADB || autoTap)
                add(app.pkg, "", Node(PRIVATE + app.pkg, "Inside the app", app.privateCache, pkg = app.pkg))
            else locked += app.privateCache
        }
    }
    val nodes = parts.map { (pkg, byPart) ->
        val children = byPart.flatMap { (part, nodes) ->
            if (part.isEmpty()) nodes
            else listOf(Node("cache:$pkg:$part", part, children = nodes.sortedByDescending { it.size }, pkg = pkg))
        }.sortedByDescending { it.size }
        Node("cache:$pkg", names[pkg] ?: "Shared folders", children = children, pkg = pkg)
    }.sortedByDescending { it.size }.toMutableList()
    val shared = apps.sumOf { it.sharedCache }
    if (level == Level.NORMAL && shared > 0)
        nodes.add(0, Node(SHARED_ALL, "Shared caches of all apps", shared, detail = "Android asks you first"))
    return Caches(nodes, locked)
}

/**
 * Picked bytes that will stay. Without ADB or root only auto-tap reaches inner caches. Over ADB, Android clears inner caches of all apps or of none,
 * so leaving one app out keeps them all, unless auto-tap goes app by app.
 */
fun stuck(root: Node, picked: Set<String>, never: Set<String>, level: Level, autoTap: Boolean): Long =
    if (level == Level.ROOT || autoTap || level == Level.ADB && root.state(picked) == true && never.none { it.startsWith("pkg:") }) 0
    else root.leaves().filter { it.key.startsWith(PRIVATE) && it.key in picked }.sumOf { it.size }

/** Reads `du -a -k -d 1` lines for private cache folders. */
fun parseInside(text: String): Map<String, List<FileEntry>> = text.lineSequence().mapNotNull { line ->
    val cells = line.split('\t', limit = 2)
    val parts = cells.getOrNull(1)?.split('/') ?: return@mapNotNull null
    // "", data, user, 0, package, cache, name
    if (parts.size != 7 || parts[5] !in setOf("cache", "code_cache")) return@mapNotNull null
    parts[4] to FileEntry(cells[1], (cells[0].trim().toLongOrNull() ?: return@mapNotNull null) * 1024, 0)
}.filter { it.second.size > 0 }.groupBy({ it.first }, { it.second })
