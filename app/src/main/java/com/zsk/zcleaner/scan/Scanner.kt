package com.zsk.zcleaner.scan

import android.app.Application
import android.content.pm.PackageManager
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.access.AutoTap
import com.zsk.zcleaner.access.Level
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class Scan(
    val index: Index,
    val groups: List<Group>,
    val apps: List<AppInfo>,
    val chats: List<ChatMedia>,
    val copies: List<DupeSet>,
    /** App cache that needs ADB, root or auto-tap. */
    val locked: Long,
) {
    fun group(kind: Kind) = groups.first { it.kind == kind }
    val large by lazy { large(index) }
    val types by lazy { byType(index.files) }
    val breakdown by lazy { breakdown(index, chats) }
}

class Scanner(private val app: Application, private val graph: Graph) {
    private fun asset(name: String) = app.assets.open("sdmaid/$name.json").bufferedReader().use { it.readText() }
    val rules by lazy { CacheRule.files.flatMap { (file, label) -> CacheRule.parse(label, asset(file)) } }
    val clutter by lazy { Clutter(asset("clutter")) }

    /** Every file this app may see now. ADB and root add the two folders Android hides. */
    suspend fun index(onFiles: (Int) -> Unit = {}): Index = withContext(Dispatchers.IO) {
        val roots = graph.roots()
        val index = Index.walk(roots, ChatApp.with(graph.store.settings.first().folders)) { n ->
            if (n % 200 == 0) {
                ensureActive()
                onFiles(n)
            }
        }
        if (!graph.access.elevated || graph.sandbox != null) return@withContext index
        val hidden = listOf("data", "obb").flatMap { graph.access.files("${roots.first().path}/Android/$it") }
        val seen = index.files.mapTo(HashSet()) { it.path }
        Index(index.roots, index.files + hidden.filter { it.path !in seen }, index.dirs, index.apps)
    }

    suspend fun scan(never: Set<String>, onFiles: (Int) -> Unit, onKind: suspend (Kind, Long) -> Unit): Scan = withContext(Dispatchers.IO) {
        val index = index(onFiles)
        val level = graph.access.level.value
        val installed = graph.apps.installed()
        val apps = graph.apps.list()
        val inside = if (level == Level.ROOT && graph.sandbox == null) parseInside(
            graph.access.run("sh", "-c", INSIDE, "sh", "${graph.access.user}", timeout = 180).text,
        ) else emptyMap()
        val groups = ArrayList<Group>()
        suspend fun add(kind: Kind, nodes: List<Node>) {
            ensureActive()
            val group = Group(kind, nodes.mapNotNull { it.without(never) })
            groups += group
            onKind(kind, group.size)
        }
        val caches = caches(index, rules, apps, level, AutoTap.on, inside, System.currentTimeMillis())
        // Android's prompt cannot leave one app out, so it is not offered when someone asked for that.
        add(Kind.CACHES, caches.nodes.filter { it.key != SHARED_ALL || never.none { n -> n.startsWith("pkg:") } })
        add(Kind.LEFTOVERS, leftovers(index, clutter, installed))
        add(Kind.APKS, installFiles(index))
        add(Kind.LOGS, logs(index) + systemLogs(level))
        val chats = chats(index)
        add(Kind.CHATS, oldChats(chats, System.currentTimeMillis()))
        val copies = graph.duplicates.exact(index)
        add(Kind.DUPLICATES, copies.map { it.node(index) })
        Scan(index, groups, apps, chats, copies, caches.locked)
    }

    private fun installFiles(index: Index): List<Node> =
        index.files.filter { it.ext == "apk" && !index.rel(it.path).startsWith("Android/", true) }.map { file ->
            val apk = app.packageManager.getPackageArchiveInfo(file.path, 0)
            val now = apk?.let {
                try { app.packageManager.getPackageInfo(it.packageName, 0) } catch (_: PackageManager.NameNotFoundException) { null }
            }
            @Suppress("DEPRECATION")
            val done = apk != null && now != null && now.versionCode >= apk.versionCode
            file.node(tick = done, detail = if (done) "Already installed" else if (now != null) "Newer than the installed app" else "Not installed")
        }.sortedByDescending { it.size }

    private suspend fun systemLogs(level: Level): List<Node> {
        if (level != Level.ROOT || graph.sandbox != null) return emptyList()
        val files = listOf("/data/tombstones", "/data/anr", "/data/system/dropbox").flatMap { graph.access.files(it) }
            .filter { it.path.count { c -> c == '/' } == it.path.substringBeforeLast('/').count { c -> c == '/' } + 1 }
        return if (files.isEmpty()) emptyList() else listOf(Node("system", "System crash reports", children = files.map { it.node() }))
    }

    private companion object {
        /** A fixed script; the user number is its only argument. */
        const val INSIDE = "for d in /data/user/\"\$1\"/*/cache /data/user/\"\$1\"/*/code_cache; do [ -L \"\$d\" ] || du -a -k -d 1 \"\$d\" 2>/dev/null; done"
    }
}
