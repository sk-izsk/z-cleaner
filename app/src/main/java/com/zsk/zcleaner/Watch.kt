package com.zsk.zcleaner

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.zsk.zcleaner.access.AppInfo
import com.zsk.zcleaner.clean.CleanResult
import com.zsk.zcleaner.scan.ChatApp
import com.zsk.zcleaner.scan.ChatFile
import com.zsk.zcleaner.scan.ChatMedia
import com.zsk.zcleaner.scan.Index
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Type
import com.zsk.zcleaner.scan.isNever
import java.time.LocalDate
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

private const val KEEP_DAYS = 40
private const val TOTAL = "total"
/** Marks a day on which app sizes could be read, so allowing that later does not look like growth. */
private const val USAGE = "usage"

/** One size on one day. */
@Entity(primaryKeys = ["day", "name"])
data class Measured(val day: Long, val name: String, val bytes: Long)

/** One line of the clean history. [binned] bytes are not free until the bin lets them go. */
@Entity
data class Cleaned(@PrimaryKey(autoGenerate = true) val id: Long = 0, val time: Long, val what: String, val bytes: Long, val binned: Boolean)

/** A photo or video someone swiped to keep, so it is not asked about again. */
@Entity
data class Kept(@PrimaryKey val path: String)

@Dao
interface WatchDao {
    @Query("SELECT DISTINCT day FROM Measured ORDER BY day") fun days(): Flow<List<Long>>
    @Query("SELECT * FROM Measured WHERE day = :day") suspend fun sizes(day: Long): List<Measured>
    @Query("DELETE FROM Measured WHERE day = :day OR day < :before") suspend fun forget(day: Long, before: Long)
    @Insert suspend fun add(sizes: List<Measured>)
    @Transaction suspend fun save(day: Long, sizes: List<Measured>) { forget(day, day - KEEP_DAYS); add(sizes) }

    @Query("SELECT * FROM Cleaned ORDER BY time DESC, id DESC") fun history(): Flow<List<Cleaned>>
    @Insert suspend fun log(item: Cleaned)

    @Query("SELECT path FROM Kept") suspend fun kept(): List<String>
    @Upsert suspend fun keep(item: Kept)
    @Query("DELETE FROM Kept WHERE path = :path") suspend fun unkeep(path: String)
}

/**
 * Sizes by app and by folder. Android/data and Android/obb are left out on purpose: they are part of each
 * app's own size, and seeing them only while ADB is connected would look like growth.
 */
fun measure(index: Index, apps: List<AppInfo>, hasUsage: Boolean, used: Long): Map<String, Long> {
    val sizes = HashMap<String, Long>()
    fun add(name: String, bytes: Long) { sizes.merge(name, bytes, Long::plus) }
    add(TOTAL, used)
    val installed = apps.mapTo(HashSet()) { it.pkg }
    if (hasUsage) {
        add(USAGE, 1)
        apps.forEach { add("app:${it.pkg}", it.size) }
    }
    // Only the main storage: taking a card out is not cleaning.
    for (file in index.under(index.roots.first())) {
        val rel = index.rel(file.path)
        val parts = rel.split('/')
        if (parts[0].equals("Android", true)) {
            if (parts.size < 4 || !parts[1].equals("media", true)) continue
            // Android counts this folder as part of the app.
            if (!hasUsage || parts[2] !in installed) add("app:${parts[2]}", file.size)
            continue
        }
        val chat = ChatApp.all.firstOrNull { it.owns(rel) }
        val owner = chat?.pkgs?.firstOrNull { it in installed }
        when {
            owner != null -> add("app:$owner", file.size)
            chat != null -> add("chat:${chat.name}", file.size)
            parts.size == 1 -> add("dir:", file.size)
            parts.size > 2 && parts[0] in setOf("DCIM", "Pictures", "Movies", "Music") -> add("dir:${parts[0]}/${parts[1]}", file.size)
            else -> add("dir:${parts[0]}", file.size)
        }
    }
    return sizes
}

class Grew(val name: String, val by: Long, val now: Long)

fun grew(old: Map<String, Long>, now: Map<String, Long>): List<Grew> {
    val apps = (USAGE in old) == (USAGE in now)
    return (old.keys + now.keys).filter { it != TOTAL && it != USAGE && (apps || !it.startsWith("app:")) }
        .map { Grew(it, (now[it] ?: 0) - (old[it] ?: 0), now[it] ?: 0) }
        .filter { abs(it.by) >= 1_000_000 }.sortedByDescending { it.by }
}

/** The day to compare the newest one with: [back] days before it, or the oldest there is. */
fun baseDay(days: List<Long>, back: Int): Long? {
    val last = days.lastOrNull() ?: return null
    return days.lastOrNull { it <= last - back } ?: days.first().takeIf { it < last }
}

/** Chat files of these types go to the bin once they are this old. */
data class Rule(val app: String, val types: Set<Type>, val days: Int) {
    override fun toString() = "$app|${types.joinToString(",") { it.name }}|$days"

    fun due(chats: List<ChatMedia>, never: Set<String>, now: Long): List<ChatFile> {
        val chat = chats.find { it.app.name == app } ?: return emptyList()
        if ("chat:$app" in never || chat.app.pkgs.any { "pkg:$it" in never }) return emptyList()
        // A file without a real date cannot be called old.
        return chat.files.filter { it.type in types && it.entry.time > 0 && it.entry.time < now - days * 86_400_000L && !isNever(never, it.entry.path) }
    }

    companion object {
        fun parse(text: String): Rule? {
            val cells = text.split('|')
            if (cells.size != 3) return null
            val types = cells[1].split(',').mapNotNullTo(LinkedHashSet()) { name -> Type.entries.find { it.name == name } }
            return Rule(cells[0], types, cells[2].toIntOrNull()?.takeIf { it > 0 } ?: return null).takeIf { types.isNotEmpty() }
        }
    }
}

/** What the app remembers over time. All of it works without ADB or root. */
class Watch(private val graph: Graph, val dao: WatchDao) {
    val days = dao.days()
    val history = dao.history()

    private val today get() = LocalDate.now().toEpochDay()

    suspend fun note(index: Index, apps: List<AppInfo>) {
        val disk = android.os.StatFs(android.os.Environment.getDataDirectory().path)
        val sizes = measure(index, apps, graph.apps.hasUsage, disk.totalBytes - disk.availableBytes)
        dao.save(today, sizes.map { Measured(today, it.key, it.value) })
    }

    class Change(val since: Long, val total: Long, val list: List<Grew>, val apps: Boolean)

    /** Null until there are two days to compare. */
    suspend fun change(back: Int): Change? {
        val days = days.first()
        val base = baseDay(days, back) ?: return null
        val old = dao.sizes(base).associate { it.name to it.bytes }
        val now = dao.sizes(days.last()).associate { it.name to it.bytes }
        return Change(base, (now[TOTAL] ?: 0) - (old[TOTAL] ?: 0), grew(old, now), USAGE in old && USAGE in now)
    }

    suspend fun log(what: String, bytes: Long, binned: Boolean = false) {
        if (bytes > 0) dao.log(Cleaned(time = System.currentTimeMillis(), what = what, bytes = bytes, binned = binned))
    }

    suspend fun log(result: CleanResult, what: String? = null) = result.kinds.forEach { (kind, sizes) ->
        log(what ?: kind.title, sizes.first)
        log(what ?: kind.title, sizes.second, binned = true)
    }

    /** Once a day: measure, then carry out the chat rules. Returns what went to the bin, by chat app. */
    suspend fun daily(): Map<String, Long> {
        // Not the last measured day: a scan measures too, and would keep the rules from ever running.
        if (graph.store.settings.first().watched == today) return emptyMap()
        graph.ready.join()
        val index = graph.scanner.index()
        note(index, graph.apps.list())
        return rules(index).also { graph.store.update { it.copy(watched = today) } }
    }

    suspend fun rules(index: Index): Map<String, Long> {
        val settings = graph.store.settings.first()
        val chats = com.zsk.zcleaner.scan.chats(index)
        return settings.rules.mapNotNull(Rule::parse).associate { rule ->
            val title = index.apps.find { it.name == rule.app }?.title ?: rule.app
            val nodes = rule.due(chats, settings.never, System.currentTimeMillis()).map { it.entry.node() }
            title to if (nodes.isEmpty()) 0L else graph.session.bin(Kind.CHATS, nodes, "$title rule").binned
        }.filterValues { it > 0 }
    }
}
