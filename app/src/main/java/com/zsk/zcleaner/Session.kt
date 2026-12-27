package com.zsk.zcleaner

import com.zsk.zcleaner.clean.CleanResult
import com.zsk.zcleaner.scan.ChatApp
import com.zsk.zcleaner.scan.Group
import com.zsk.zcleaner.scan.oldChats
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.SHARED_ALL
import com.zsk.zcleaner.scan.Scan
import com.zsk.zcleaner.scan.Index
import com.zsk.zcleaner.scan.defaultPicks
import com.zsk.zcleaner.scan.stuck
import com.zsk.zcleaner.access.AutoTap
import com.zsk.zcleaner.widget.refreshWidgets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface Phase {
    data object Home : Phase
    data class Scanning(val files: Int, val expected: Long, val sizes: Map<Kind, Long>) : Phase
    data object Found : Phase
    data class Cleaning(val kind: Kind, val total: Long, val freed: Long) : Phase
    data class Done(val result: CleanResult) : Phase
}

/** One scan and one clean at a time, shared by the screens, widgets, tiles and the schedule. */
class Session(private val graph: Graph) {
    val phase = MutableStateFlow<Phase>(Phase.Home)
    val scan = MutableStateFlow<Scan?>(null)
    val picked = MutableStateFlow<Set<String>>(emptySet())
    private val gate = Mutex()
    private var job: Job? = null

    /** [quiet] looks without leaving the current screen, for Chats, Duplicates and the like. */
    fun start(quiet: Boolean = false) {
        if (job?.isActive == true) return
        job = graph.scope.launch {
            try {
                val expected = graph.store.settings.first().files
                if (!quiet) phase.value = Phase.Scanning(0, expected, emptyMap())
                look(slow = !quiet) { change ->
                    if (!quiet) phase.update { if (it is Phase.Scanning) change(it) else it }
                }
                if (!quiet) phase.value = Phase.Found
            } catch (e: CancellationException) {
                if (!quiet) phase.value = Phase.Home
                throw e
            }
        }
    }

    private suspend fun look(slow: Boolean, on: (((Phase.Scanning) -> Phase.Scanning)) -> Unit = {}): Scan = gate.withLock {
        graph.ready.join()
        val found = graph.scanner.scan(
            graph.store.settings.first().never,
            onFiles = { n -> on { it.copy(files = n) } },
            onKind = { kind, size ->
                on { it.copy(sizes = it.sizes + (kind to size)) }
                if (slow) delay(260) // long enough to see its bump grow
            },
        )
        // A look in the background must not tick again what someone just left out.
        val fresh = slow || scan.value == null
        scan.value = found
        // Android's own prompt asks before the shared caches go, so they can start ticked.
        val shared = found.groups.flatMap { it.root.leaves() }.filter { it.key == SHARED_ALL }.map { it.key }
        if (fresh) picked.value = defaultPicks(found.groups) + shared
        remember(found)
        graph.watch.note(found.index, found.apps)
        found
    }

    private suspend fun remember(found: Scan) {
        val safe = defaultPicks(found.groups)
        // Widgets and tiles promise only what one tap can really clear, so nothing that needs auto-tap.
        val never = graph.store.settings.first().never
        val bytes = found.groups.filter { it.kind.safe && it.kind != Kind.APKS }
            .sumOf { it.root.pickedSize(safe) - stuck(it.root, safe, never, graph.access.level.value, false) }
        graph.store.update { it.copy(safeBytes = bytes, files = found.index.files.size.toLong()) }
        refreshWidgets(graph.app)
    }

    fun stop() { job?.cancel() }

    fun home() { phase.value = Phase.Home }

    fun toggle(node: Node) = picked.update { node.toggle(it) }

    fun set(node: Node, on: Boolean) = picked.update { node.set(it, on) }

    /** [sharedFreed] is what Android's own cache prompt cleared just before. */
    fun clean(sharedFreed: Long = 0, only: Kind? = null) {
        val now = scan.value ?: return
        val groups = now.groups.filter { only == null || it.kind == only }
        if (job?.isActive == true) return
        job = graph.scope.launch {
            val never = graph.store.settings.first().never
            val total = groups.sumOf { it.root.pickedSize(picked.value) - stuck(it.root, picked.value, never, graph.access.level.value, AutoTap.on) }
            phase.value = Phase.Cleaning(only ?: Kind.CACHES, total, sharedFreed)
            val result = try {
                gate.withLock {
                    graph.cleaner.clean(
                        groups, picked.value, graph.store.settings.first().never, watched = true,
                        onKind = { kind -> phase.update { if (it is Phase.Cleaning) it.copy(kind = kind) else it } },
                        onFreed = { n -> phase.update { if (it is Phase.Cleaning) it.copy(freed = n + sharedFreed) else it } },
                    )
                }
            } catch (e: CancellationException) {
                scan.value = null // part of it is gone; only a new scan knows what is left
                phase.value = Phase.Home
                throw e
            }
            graph.watch.log(result)
            graph.watch.log("App caches", sharedFreed)
            drop(result.gone + if (sharedFreed > 0) setOf(SHARED_ALL) else emptySet())
            phase.value = Phase.Done(CleanResult(result.freed + sharedFreed, result.binned, result.gone, result.notes))
        }
    }

    /** Moves single files to the bin from Chats, Duplicates or Storage. */
    suspend fun bin(kind: Kind, nodes: List<Node>, what: String = kind.title): CleanResult = gate.withLock {
        graph.cleaner.clean(
            listOf(Group(kind, nodes)), nodes.mapTo(HashSet()) { it.key },
            graph.store.settings.first().never, watched = false,
        )
    }.also { graph.watch.log(it, what); drop(it.gone) }

    /** For widgets, tiles and the schedule: only the safe group, nothing that asks a question. */
    suspend fun quickClean(): CleanResult {
        val found = look(slow = false)
        val result = gate.withLock {
            graph.cleaner.clean(
                found.groups.filter { it.kind.safe && it.kind != Kind.APKS }, defaultPicks(found.groups),
                graph.store.settings.first().never, watched = false,
            )
        }
        graph.watch.log(result)
        drop(result.gone)
        return result
    }

    suspend fun quickLook(): Scan = look(slow = false)

    suspend fun neverClean(node: Node) {
        val key = node.pkg?.let { "pkg:$it" } ?: node.key.removeSuffix("/")
        graph.store.update { it.copy(never = it.never + key) }
        // Android's prompt clears every app, so it goes too once one app must stay.
        val never = if (node.pkg != null) setOf(key, SHARED_ALL) else setOf(key)
        picked.update { node.set(it, false) - never }
        scan.update { s -> s?.let { rebuilt(it, it.groups.map { g -> Group(g.kind, g.nodes.mapNotNull { n -> n.without(never) }) }, never) } }
        scan.value?.let { remember(it) }
    }

    /** Adds or removes a watched folder. Nothing is read again: the last scan already knows every file. */
    suspend fun watch(folder: String, on: Boolean) = gate.withLock {
        graph.store.update { s ->
            if (on) s.copy(folders = s.folders + folder)
            else s.copy(folders = s.folders - folder, rules = s.rules.filterTo(HashSet()) { Rule.parse(it)?.app != folder })
        }
        val settings = graph.store.settings.first()
        scan.update { s ->
            if (s == null) return@update null
            val index = Index(s.index.roots, s.index.files, s.index.dirs, ChatApp.with(settings.folders))
            val chats = com.zsk.zcleaner.scan.chats(index)
            // What is watched is no longer a leftover, which would be deleted without the bin.
            val mine = index.files.filter { f -> index.apps.any { it.own && it.owns(index.rel(f.path)) } }.mapTo(HashSet()) { it.path }
            val groups = s.groups.map { g ->
                when (g.kind) {
                    Kind.CHATS -> Group(g.kind, oldChats(chats, System.currentTimeMillis()).mapNotNull { it.without(settings.never) })
                    Kind.LEFTOVERS -> Group(g.kind, g.nodes.mapNotNull { it.without(mine) })
                    else -> g
                }
            }
            Scan(index, groups, s.apps, chats, s.copies, s.locked)
        }
    }

    private suspend fun drop(gone: Set<String>) {
        if (gone.isEmpty()) return
        scan.update { s -> s?.let { rebuilt(it, it.groups.map { g -> Group(g.kind, g.nodes.mapNotNull { n -> n.without(gone) }) }, gone) } }
        picked.update { it - gone }
        scan.value?.let { remember(it) }
    }

    private fun rebuilt(old: Scan, groups: List<Group>, without: Set<String>): Scan {
        val files = old.index.files.filter { it.path !in without }
        val index = if (files.size == old.index.files.size) old.index else Index(old.index.roots, files, old.index.dirs, old.index.apps)
        val copies = old.copies.map { set -> com.zsk.zcleaner.scan.DupeSet(set.files.filter { it.entry.path !in without }, set.match) }
            .filter { it.files.size > 1 }
        return Scan(index, groups, old.apps, com.zsk.zcleaner.scan.chats(index), copies, old.locked)
    }
}
