package com.zsk.zcleaner.scan

/** Safe kinds are ticked after a scan. The others hold personal files and start empty. */
enum class Kind(val title: String, val safe: Boolean) {
    CACHES("App caches", true),
    LEFTOVERS("Left by removed apps", true),
    APKS("Install files", true),
    LOGS("Logs and empty folders", true),
    CHATS("Old chat media", false),
    DUPLICATES("Exact copies", false),
    LARGE("Large files", false),
}

/** Install files go to the bin too: the app is installed, but the file may be the only copy. */
val Kind.binned get() = !safe || this == Kind.APKS

/** One line in any "choose what to clean" list. Only leaves are ever cleaned. */
class Node(
    val key: String,
    val title: String,
    size: Long = 0,
    val children: List<Node> = emptyList(),
    val time: Long = 0,
    val pkg: String? = null,
    val detail: String? = null,
    /** Ticked by default when its kind is safe. */
    val tick: Boolean = true,
    /** The copy that must still exist when this one is removed. */
    val keep: String? = null,
) {
    val size: Long = if (children.isEmpty()) size else children.sumOf { it.size }
    val isLeaf get() = children.isEmpty()

    fun leaves(): Sequence<Node> =
        if (isLeaf) sequenceOf(this) else children.asSequence().flatMap { it.leaves() }

    fun pickedSize(picked: Set<String>): Long =
        if (isLeaf) (if (key in picked) size else 0) else children.sumOf { it.pickedSize(picked) }

    /** null means only a part is picked. */
    fun state(picked: Set<String>): Boolean? {
        if (isLeaf) return key in picked
        var any = false
        var all = true
        for (child in children) {
            when (child.state(picked)) {
                true -> any = true
                false -> all = false
                null -> return null
            }
            if (any && !all) return null
        }
        return any
    }

    fun toggle(picked: Set<String>): Set<String> = set(picked, state(picked) != true)

    fun set(picked: Set<String>, on: Boolean): Set<String> {
        val next = HashSet(picked)
        leaves().forEach { if (on) next += it.key else next -= it.key }
        return next
    }

    /** What is left after the never-clean list, or null when nothing is. */
    fun without(never: Set<String>): Node? {
        if (isNever(never, key, pkg)) return null
        if (isLeaf) return this
        val kept = children.mapNotNull { it.without(never) }
        return if (kept.isEmpty()) null
        else Node(key, title, 0, kept, time, pkg, detail, tick, keep)
    }
}

class Group(val kind: Kind, val nodes: List<Node>) {
    val root = Node(kind.name, kind.title, 0, nodes)
    val size get() = if (nodes.isEmpty()) 0 else root.size
}

fun isNever(never: Set<String>, path: String, pkg: String? = null): Boolean {
    if (never.isEmpty()) return false
    if (pkg != null && "pkg:$pkg" in never) return true
    if (path in never) return true
    var end = path.lastIndexOf('/')
    while (end > 0) {
        if (path.substring(0, end) in never) return true
        end = path.lastIndexOf('/', end - 1)
    }
    return false
}

fun defaultPicks(groups: List<Group>): Set<String> =
    groups.filter { it.kind.safe }.flatMap { it.root.leaves() }.filter { it.tick && it.key != SHARED_ALL }
        .mapTo(HashSet()) { it.key }
