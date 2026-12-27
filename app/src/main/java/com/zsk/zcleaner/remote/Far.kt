package com.zsk.zcleaner.remote

import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.access.Out
import com.zsk.zcleaner.clean.CleanResult
import com.zsk.zcleaner.clean.Safety
import com.zsk.zcleaner.scan.BIN_DIR
import com.zsk.zcleaner.scan.CacheRule
import com.zsk.zcleaner.scan.Clutter
import com.zsk.zcleaner.scan.DupePhoto
import com.zsk.zcleaner.scan.DupeSet
import com.zsk.zcleaner.scan.Duplicates
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Group
import com.zsk.zcleaner.scan.Index
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Match
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.PRIVATE
import com.zsk.zcleaner.scan.bestFirst
import com.zsk.zcleaner.scan.binned
import com.zsk.zcleaner.scan.caches
import com.zsk.zcleaner.scan.chats
import com.zsk.zcleaner.scan.large
import com.zsk.zcleaner.scan.leftovers
import com.zsk.zcleaner.scan.logs
import com.zsk.zcleaner.scan.oldChats
import java.io.IOException
import org.json.JSONArray

/** Android empties the inner caches of all apps or of none. */
const val ALL_INSIDE = PRIVATE + "all"

class Facts(val name: String, val android: String, val tv: Boolean, val free: Long, val total: Long, val memoryUsed: Long, val memoryTotal: Long)

class FarApp(val info: AppInfo, /** It must stay on. */ val needed: Boolean, /** Why other people turn it off. */ val note: String?)

class FarApps(val list: List<FarApp>, /** Uninstalled, but still in the system image. */ val removed: List<FarApp>, /** Everything the device knows of, so nothing of a hidden app counts as left over. */ val known: Set<String>)

/**
 * Another phone or TV. Finding and judging files is the same code as on this phone; only the commands travel.
 * shortcut: the main user's built-in storage only, add SD cards and USB drives when someone cleans those from afar.
 */
class Far(private val shell: Shell, private val root: String = "/storage/emulated/0") {
    private val bin = "$root/$BIN_DIR"
    /** Android measures caches once a day, so the old number would come back right after a clean. */
    private var trimmed = false

    private suspend fun run(vararg args: String, timeout: Int = 60): Out = shell.run(line(*args), timeout)
    private suspend fun script(text: String, vararg args: String, timeout: Int = 60) = run("sh", "-c", text, "sh", *args, timeout = timeout)

    /** Runs a fixed script over many paths and returns the ones it printed. */
    private suspend fun over(text: String, paths: List<String>, vararg first: String, timeout: Int = 120): List<String> =
        batches(paths).flatMap { script(text, *first, *it.toTypedArray(), timeout = timeout).text.lines() }

    suspend fun facts(): Facts = parseFacts(script(FACTS).text)

    suspend fun apps(label: (String) -> String, notes: Map<String, String>): FarApps {
        val cells = script(APPS, timeout = 90).text.split("\n=====\n")
        fun names(i: Int) = cells.getOrNull(i).orEmpty().lineSequence().map { it.trim() }.filter { it.startsWith("package:") }.mapTo(HashSet()) { it.substring(8) }
        val all = names(0)
        // With half a list, folders of apps that are there would look left behind.
        if (cells.size != 7 || "android" !in all) throw IOException("no app list")
        val mine = names(1)
        val off = names(2)
        val homes = cells[4].lineSequence().map { it.trim() }.filter { '/' in it && ' ' !in it }.map { it.substringBefore('/') }.toSet()
        val keyboards = cells[5].split(':', '\n').filter { '/' in it }.map { it.trim().substringBefore('/') }
        val needed = if (homes.isEmpty()) emptySet() else homes + keyboards
        val sizes = parseDisk(cells[6])
        val list = all.map { pkg ->
            val (size, cache) = sizes[pkg] ?: (0L to 0L)
            val system = pkg !in mine
            FarApp(AppInfo(pkg, label(pkg), system, pkg in off, size, cache, 0, 0), Protected.keeps(pkg, needed, system), notes[pkg])
        }.sortedWith(compareByDescending<FarApp> { it.info.size }.thenBy { it.info.label.lowercase() })
        val removed = (names(3) - all).sorted().map { FarApp(AppInfo(it, label(it), true, false, 0, 0, 0, 0, removed = true), false, notes[it]) }
        return FarApps(list, removed, all + names(3))
    }

    /** Every file in shared storage, except its bin. */
    suspend fun files(): List<FileEntry> = Index.parseStat(script(FILES, root, bin, timeout = 600).text, root)

    suspend fun scan(apps: FarApps, rules: List<CacheRule>, clutter: Clutter, now: Long, onStep: (String) -> Unit = {}): List<Group> {
        onStep("Reading files")
        val files = files()
        val dirs = script(DIRS, root, bin, timeout = 300).text.lines().filter { it.startsWith("$root/") }
        val index = Index(listOf(root), files, dirs)
        onStep("Sorting ${files.size} files")
        val caches = caches(index, rules, apps.list.map { it.info }, Level.NORMAL, false, emptyMap(), now)
        val inside = if (trimmed) emptyList()
        else listOf(Node(ALL_INSIDE, "Inside the apps", caches.locked, detail = "All apps together, Android does not do it one by one"))
        val groups = listOf(
            Group(Kind.CACHES, inside + caches.nodes),
            Group(Kind.LEFTOVERS, leftovers(index, clutter, apps.known)),
            // Whether it is installed already cannot be told from afar, so none is ticked.
            Group(Kind.APKS, files.filter { it.ext == "apk" && !index.rel(it.path).startsWith("Android/", true) }.sortedByDescending { it.size }.map { it.node(tick = false, detail = index.rel(it.path).substringBeforeLast('/', "Main storage")) }),
            Group(Kind.LOGS, logs(index)),
            Group(Kind.CHATS, oldChats(chats(index), now)),
            Group(Kind.LARGE, large(index)),
        )
        onStep("Comparing copies")
        // Last, so the copy that stays is looked for after everything else has gone.
        return groups + Group(Kind.DUPLICATES, copies(index).map { it.node(index) })
    }

    private suspend fun copies(index: Index): List<DupeSet> {
        val likely = Duplicates.candidates(index).groupBy { it.size }.values.filter { it.size > 1 }.flatten()
        val sums = over("md5sum -- \"\$@\" 2>/dev/null", likely.map { it.path }, timeout = 900)
            .filter { it.length > 34 }.associate { it.substring(32).trimStart(' ', '*') to it.substring(0, 32) }
        return likely.filter { it.path in sums }.groupBy { it.size to sums[it.path] }.values.filter { it.size > 1 }
            .map { set -> DupeSet(set.map { DupePhoto(it) }.sortedWith(bestFirst), Match.EXACT) }
            .sortedByDescending { set -> set.files.drop(1).sumOf { it.entry.size } }
    }

    /** The same gate as on this phone, with a fresh list of apps. Own files go to a bin on that device. */
    suspend fun clean(groups: List<Group>, picked: Set<String>, known: Set<String>, now: Long, onKind: (Kind) -> Unit = {}): CleanResult {
        val gone = HashSet<String>()
        val notes = ArrayList<String>()
        var freed = 0L
        var binned = 0L
        var refused = 0
        for (group in groups) {
            val leaves = group.root.leaves().filter { it.key in picked && it.key !in gone && it.key != group.kind.name }.toList()
            if (leaves.isEmpty()) continue
            onKind(group.kind)
            val kept = leaves.mapNotNull { it.keep }.distinct()
            val there = if (kept.isEmpty()) emptySet() else over("for p; do [ -f \"\$p\" ] && printf '%s\\n' \"\$p\"; done", kept).toSet()
            val files = leaves.filter { it.key != ALL_INSIDE }
            val ok = files.filter { Safety.allowed(it.key, group.kind, listOf(root), known) && (it.keep == null || it.keep in there) }
            val done = (if (group.kind.binned) over(BIN, ok.map { it.key }, root, "$bin/far-$now") else over(REMOVE, ok.map { it.key })).toSet()
            val sum = ok.filter { it.key in done }.sumOf { it.size }
            if (group.kind.binned) binned += sum else freed += sum
            ok.mapNotNullTo(gone) { it.key.takeIf { key -> key in done } }
            refused += files.size - ok.count { it.key in done }
            if (leaves.size > files.size) {
                val before = facts().free
                run("pm", "trim-caches", "999999999999999", timeout = 180)
                trimmed = true
                gone += ALL_INSIDE
                freed += (facts().free - before).coerceAtLeast(0)
            }
        }
        if (refused > 0) notes += "$refused ${if (refused == 1) "item was" else "items were"} left alone because they changed or are protected."
        return CleanResult(freed, binned, gone, notes)
    }

    suspend fun binSize(): Long = script("du -sk \"\$1\"/far-* 2>/dev/null", bin).text.lines().sumOf { it.substringBefore('\t').trim().toLongOrNull() ?: 0 } * 1024

    /** Puts everything back where it was. A file whose place is taken stays in the bin. Returns how many went back. */
    suspend fun restore(): Int = script(RESTORE, root, bin, timeout = 300).text.lines().count { it == "+" }

    suspend fun emptyBin() { script("rm -rf -- \"\$1\"/far-*", bin, timeout = 300) }

    /** Android picks which ones may go: nothing that is playing, showing or working. Returns the memory that came back. */
    suspend fun closeIdle(): Long {
        val before = facts().memoryUsed
        run("am", "kill-all")
        return (before - facts().memoryUsed).coerceAtLeast(0)
    }

    suspend fun stop(app: FarApp) = !app.needed && run("am", "force-stop", "--user", "0", app.info.pkg).ok

    suspend fun freeze(app: FarApp, on: Boolean): Boolean = when {
        !on -> run("pm", "enable", "--user", "0", app.info.pkg).ok
        app.needed -> false
        else -> run("pm", "disable-user", "--user", "0", app.info.pkg).ok
    }

    suspend fun uninstall(app: FarApp): Boolean =
        !app.needed && run("pm", "uninstall", "--user", "0", app.info.pkg).text.contains("Success")

    /** Gives a file that has fully arrived its name, unless something has it by now. */
    suspend fun name(part: String, path: String): Boolean =
        run("sh", "-c", "[ ! -e \"\$2\" ] && mv \"\$1\" \"\$2\"", "sh", part, path).ok

    suspend fun drop(part: String) { run("rm", "-f", part) }

    /** The slow way, for a device where the helper cannot run. */
    suspend fun press(key: String): Boolean =
        if (key.startsWith("t")) run("input", "text", key.drop(1).replace(" ", "%s")).ok else run("input", "keyevent", key).ok

    suspend fun restart() { run("reboot") }
    suspend fun turnOff(tv: Boolean) { if (tv) run("input", "keyevent", "223") else run("sh", "-c", "reboot -p || svc power shutdown") }

    suspend fun bringBack(app: FarApp): Boolean =
        run("cmd", "package", "install-existing", "--user", "0", app.info.pkg).text.contains("installed for user")

    companion object {
        /** One command line in which every argument arrives exactly as it is, whatever a file is called. */
        fun line(vararg args: String) = args.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }

        /** Linux takes 128 KB for one argument, and old TVs take less over ADB. */
        fun batches(paths: List<String>): List<List<String>> {
            val out = ArrayList<ArrayList<String>>()
            var room = 0
            for (path in paths) {
                // Quoted twice, and other scripts take up to four bytes a letter.
                val need = path.toByteArray().size + path.count { it == '\'' } * 12 + 9
                if (need > room || out.isEmpty()) { out += ArrayList<String>(); room = 30_000 }
                out.last() += path
                room -= need
            }
            return out
        }

        private const val FACTS = "getprop ro.product.manufacturer; getprop ro.product.model; getprop ro.build.version.release; " +
            "getprop ro.build.characteristics; pm list features | grep -c leanback; df -k /data | tail -n 1; grep -E '^Mem(Total|Available):' /proc/meminfo; echo \"name=\$(settings get global device_name)\""
        private const val APPS = "s() { echo; echo =====; }; pm list packages --user 0; s; pm list packages --user 0 -3; s; pm list packages --user 0 -d; s; pm list packages -u; s; " +
            "cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME; s; settings get secure enabled_input_methods; s; dumpsys diskstats"
        private const val FILES = "find \"\$1\" -path \"\$2\" -prune -o -type f -exec stat -c '%s %Y %n' {} + 2>/dev/null"
        private const val DIRS = "find \"\$1\" -path \"\$2\" -prune -o -type d -print 2>/dev/null"

        /** Skips a path when a folder on the way is a link, which could lead anywhere. */
        private const val PLACE = "d=\"\${p%/}\"; d=\"\${d%/*}\"; ok=1; while [ -n \"\$d\" ]; do [ -L \"\$d\" ] && ok=0; d=\"\${d%/*}\"; done; [ \$ok = 1 ] || continue; "
        const val REMOVE = "for p; do $PLACE case \"\$p\" in */) rmdir \"\$p\" ;; *) [ -d \"\$p\" ] || rm -f -- \"\$p\" ;; esac 2>/dev/null; " +
            "[ ! -e \"\$p\" ] && printf '%s\\n' \"\$p\"; done"
        const val BIN = "r=\"\$1\"; b=\"\$2\"; shift 2; for p; do $PLACE [ -f \"\$p\" ] || continue; t=\"\$b/\${p#\"\$r\"/}\"; [ -e \"\$t\" ] && continue; " +
            "mkdir -p \"\${t%/*}\" && mv \"\$p\" \"\$t\" 2>/dev/null && [ -f \"\$t\" ] && [ ! -e \"\$p\" ] && printf '%s\\n' \"\$p\"; done"
        const val RESTORE = "r=\"\$1\"; for b in \"\$2\"/far-*; do [ -d \"\$b\" ] || continue; find \"\$b\" -type f | while IFS= read -r f; do " +
            "t=\"\$r/\${f#\"\$b\"/}\"; [ -e \"\$t\" ] && continue; mkdir -p \"\${t%/*}\" && mv \"\$f\" \"\$t\" && echo +; done; " +
            "find \"\$b\" -depth -type d -exec rmdir {} \\; 2>/dev/null; done"

        fun parseFacts(text: String): Facts {
            val lines = text.lines().map { it.trim() }
            if (lines.size < 7) throw IOException("no facts")
            val maker = lines[0].replaceFirstChar { it.uppercase() }
            val model = lines[1]
            val disk = lines[5].split(Regex("\\s+"))
            // The name of the disk can be a number too, so three in a row are looked for.
            val at = (1..disk.size - 3).firstOrNull { i -> (i..i + 2).all { disk[it].toLongOrNull() != null } } ?: throw IOException("no disk")
            fun memory(name: String) = (lines.firstOrNull { it.startsWith(name) }?.filter { it.isDigit() }?.toLongOrNull() ?: 0) * 1024
            // What its owner called it, such as Living room TV.
            val given = lines.firstOrNull { it.startsWith("name=") }?.substring(5)?.takeIf { it.isNotBlank() && it != "null" }
            return Facts(
                given ?: if (model.startsWith(maker, true)) model else "$maker $model".trim(), lines[2], "tv" in lines[3] || lines[4] != "0",
                disk[at + 2].toLong() * 1024, disk[at].toLong() * 1024, memory("MemTotal") - memory("MemAvailable"), memory("MemTotal"),
            )
        }

        /** Android's own daily record: app to its size and cache. */
        fun parseDisk(text: String): Map<String, Pair<Long, Long>> {
            fun row(name: String) = text.lineSequence().firstOrNull { it.trim().startsWith("$name: [") }?.substringAfter(": ")
                ?.let { runCatching { JSONArray(it) }.getOrNull() }
            val names = row("Package Names") ?: return emptyMap()
            val code = row("App Sizes")
            val data = row("App Data Sizes")
            val cache = row("Cache Sizes")
            return (0 until names.length()).associate { i ->
                names.getString(i) to ((code?.optLong(i) ?: 0) + (data?.optLong(i) ?: 0) to (cache?.optLong(i) ?: 0))
            }
        }
    }
}
