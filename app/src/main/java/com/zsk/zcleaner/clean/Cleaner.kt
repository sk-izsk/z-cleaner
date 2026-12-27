package com.zsk.zcleaner.clean

import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.access.AutoTap
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.scan.ChatApp
import com.zsk.zcleaner.scan.Group
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.PRIVATE
import com.zsk.zcleaner.scan.SHARED_ALL
import com.zsk.zcleaner.scan.binned
import com.zsk.zcleaner.scan.isNever
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class CleanResult(
    /** Bytes that are really free again. */
    val freed: Long,
    val binned: Long,
    val gone: Set<String>,
    val notes: List<String>,
    /** Freed and binned bytes of each kind, for the history. */
    val kinds: Map<Kind, Pair<Long, Long>> = emptyMap(),
)

/** Every deletion in the app goes through [clean]. */
class Cleaner(private val graph: Graph) {
    suspend fun clean(
        groups: List<Group>,
        picked: Set<String>,
        never: Set<String>,
        /** Someone is watching, so auto-tap may take over the screen. */
        watched: Boolean,
        onKind: (Kind) -> Unit = {},
        onFreed: (Long) -> Unit = {},
    ): CleanResult = withContext(Dispatchers.IO) {
        val roots = graph.roots().map { it.path }
        val installed = graph.apps.installed()
        val apps = ChatApp.with(graph.store.settings.first().folders)
        val gone = HashSet<String>()
        val notes = ArrayList<String>()
        var freed = 0L
        var binned = 0L
        var refused = 0
        val kinds = LinkedHashMap<Kind, Pair<Long, Long>>()
        for (group in groups) {
            onKind(group.kind)
            val before = freed to binned
            val hidden = ArrayList<Node>()
            val leaves = group.root.leaves().filter { it.key in picked && it.key != group.kind.name && !isNever(never, it.key, it.pkg) }.toList()
            for (node in leaves) {
                ensureActive()
                if (node.key == SHARED_ALL || node.key.startsWith(PRIVATE)) continue
                val root = roots.firstOrNull { node.key.startsWith("$it/") }
                if (!Safety.allowed(node.key, group.kind, roots, installed, apps) || node.keep != null && !stillThere(node.keep)) {
                    refused++
                    continue
                }
                val file = File(node.key)
                when {
                    root == null -> hidden += node
                    file.exists() && !Safety.isInPlace(node.key, root) -> refused++
                    group.kind.binned -> if (graph.bin.move(node.key, node.size)) {
                        binned += node.size
                        gone += node.key
                    } else refused++
                    // delete() on a folder only works while it is empty.
                    file.delete() -> {
                        freed += node.size
                        gone += node.key
                        onFreed(freed)
                    }
                    else -> hidden += node
                }
            }
            if (hidden.isNotEmpty() && graph.access.elevated) {
                val real = graph.access.remove(hidden.filter { !it.key.endsWith("/") }.map { it.key })
                hidden.filter { it.key in real }.forEach { freed += it.size; gone += it.key }
                refused += hidden.size - real.size
            } else refused += hidden.size
            onFreed(freed)
            if (group.kind == Kind.LEFTOVERS) dropEmptyParents(gone, roots)
            if (group.kind == Kind.CACHES) {
                val locked = leaves.filter { it.key.startsWith(PRIVATE) }
                if (locked.isNotEmpty() && graph.sandbox == null) {
                    val all = group.root.state(picked) == true && never.none { it.startsWith("pkg:") }
                    val cleared = clearInside(locked, all, watched, notes)
                    freed += cleared.values.sum()
                    gone += cleared.keys
                    onFreed(freed)
                }
            }
            kinds[group.kind] = freed - before.first to binned - before.second
        }
        if (refused > 0) notes += "$refused ${if (refused == 1) "item was" else "items were"} left alone because they changed or are protected."
        CleanResult(freed, binned, gone, notes, kinds)
    }

    private suspend fun stillThere(path: String) =
        File(path).isFile || graph.access.elevated && graph.access.run("ls", "-d", "--", graph.access.map(path)).ok

    /**
     * Android's trim hits every app, so it only runs when every app is picked.
     * Its answer is not trusted: only a smaller cache afterwards counts.
     */
    private suspend fun clearInside(nodes: List<Node>, all: Boolean, watched: Boolean, notes: MutableList<String>): Map<String, Long> {
        val cleared = HashMap<String, Long>()
        fun check(node: Node) {
            val now = graph.apps.privateCache(node.pkg!!) ?: return
            if (now < node.size * 9 / 10) cleared[node.key] = node.size - now
        }
        if (all && graph.access.level.value == Level.ADB) {
            graph.access.run("pm", "trim-caches", "999999999999999", timeout = 90)
            delay(3_000)
            nodes.forEach(::check)
        }
        val left = nodes.filter { it.key !in cleared }.sortedByDescending { it.size }
        if (left.isNotEmpty() && watched && AutoTap.on) {
            val names = graph.apps.list().associate { it.pkg to it.label }
            for (node in left) {
                currentCoroutineContext().ensureActive()
                if (AutoTap.clear(node.pkg!!, names[node.pkg] ?: continue)) {
                    delay(700)
                    check(node)
                }
            }
            AutoTap.returnTo(graph.app)
        }
        val kept = nodes.count { it.key !in cleared }
        if (kept > 0) notes += when {
            !all && !AutoTap.on -> "$kept ${if (kept == 1) "app" else "apps"} kept the inner cache. Android clears those all together, or one by one with auto-tap."
            else -> "Android kept the inner cache of $kept ${if (kept == 1) "app" else "apps"}."
        }
        return cleared
    }

    private fun dropEmptyParents(gone: Set<String>, roots: List<String>) {
        gone.mapNotNull { File(it).parentFile }.distinct().sortedByDescending { it.path.length }.forEach { start ->
            var dir: File? = start
            while (dir != null) {
                val root = roots.firstOrNull { dir.path.startsWith("$it/") } ?: break
                val rel = dir.path.substring(root.length + 1)
                if (Safety.isProtected(rel) || !dir.delete()) break
                dir = dir.parentFile
            }
        }
    }
}
