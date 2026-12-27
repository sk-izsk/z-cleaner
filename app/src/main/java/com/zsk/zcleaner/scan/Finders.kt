package com.zsk.zcleaner.scan

import com.zsk.zcleaner.clean.Safety

private const val DAY = 86_400_000L

fun leftovers(index: Index, clutter: Clutter, installed: Set<String>): List<Node> {
    val found = ArrayList<Node>()
    fun add(dir: String, owner: String) {
        // A folder inside may belong to an app that is still here, or be one people keep files in.
        val others = index.dirs.filter {
            it.startsWith("$dir/") && index.rel(it).let { rel -> Safety.isProtected(rel) || clutter.claims(rel).isNotEmpty() && clutter.removedOwner(rel, installed) == null }
        }
        val files = index.under(dir).filter { file -> others.none { file.path.startsWith("$it/") } && index.apps.none { it.own && it.owns(index.rel(file.path)) } }
        if (files.isEmpty()) return
        // A removed app's folder can still hold someone's own photos, documents or chat backups.
        val personal = files.any { Type.of(it) != Type.OTHER || it.ext == "apk" || index.rel(it.path).let { rel -> !rel.startsWith("Android/", true) && isMessages(rel) } }
        found += Node(
            dir, dir.substringAfterLast('/'), children = files.map { it.node(tick = !personal) },
            detail = if (personal) "$owner, has media, documents, backups or install files" else owner,
        )
    }
    var last = "\u0000"
    for (dir in index.dirs.sorted()) {
        if (dir.startsWith("$last/")) continue
        val rel = index.rel(dir)
        if (rel.startsWith("Android/", true) || Safety.isProtected(rel)) continue
        val owner = clutter.removedOwner(rel, installed) ?: continue
        last = dir
        add(dir, owner)
    }
    for (root in index.roots) for (area in listOf("data", "obb"))
        index.under("$root/Android/$area").map { it.path.removePrefix("$root/Android/$area/").substringBefore('/') }
            .distinct().filter { '.' in it && it !in installed }.forEach { add("$root/Android/$area/$it", it) }
    return found.sortedByDescending { it.size }
}

fun logs(index: Index): List<Node> {
    val junkNames = setOf(".ds_store", "thumbs.db", "desktop.ini")
    val junk = index.files.filter {
        val rel = index.rel(it.path)
        if (rel.startsWith("Android/", true)) return@filter false
        // LOST.DIR holds what Android rescued from a broken card: possibly the only copy.
        val own = listOf("Documents/", "Download/", "LOST.DIR/").any { d -> rel.startsWith(d, true) }
        it.name.lowercase() in junkNames || !own && it.ext in setOf("log", "tmp", "trace", "hprof")
    }
    // The gallery makes these again when it needs them.
    val thumbs = index.files.filter { "/.thumbnails/" in it.path && !it.name.startsWith(".") && "/Android/" !in it.path }
    return listOfNotNull(
        thumbs.takeIf { it.isNotEmpty() }?.let { Node("thumbs", "Old thumbnails", children = it.map { f -> f.node() }) },
        junk.takeIf { it.isNotEmpty() }?.let { Node("logs", "Logs and temporary files", children = it.map { f -> f.node() }) },
        emptyDirs(index).takeIf { it.isNotEmpty() }?.let { Node("empty", "Empty folders", children = it) },
    )
}

fun emptyDirs(index: Index): List<Node> {
    val used = HashSet<String>()
    for (file in index.files) {
        var dir = file.path.substringBeforeLast('/')
        while (used.add(dir) && dir.length > 1) dir = dir.substringBeforeLast('/')
    }
    // Longest first, so a folder is empty by the time its parent is removed.
    return index.dirs.filter { it !in used }.filter {
        val rel = index.rel(it)
        !rel.equals("Android", true) && !rel.startsWith("Android/", true) && !Safety.isProtected(rel)
    }.sortedByDescending { it.length }.map { Node("$it/", index.rel(it)) }
}

class ChatApp(val name: String, val pkgs: List<String>, private val folders: Regex, val title: String = name, val own: Boolean = false) {
    fun owns(rel: String) = folders.containsMatchIn(rel)

    companion object {
        /** A folder someone chose to watch. Its path is its name, so it stays the same and is the only one. */
        fun own(folder: String): ChatApp {
            val parts = folder.split('/')
            val plain = parts.last().lowercase() in setOf("media", "files", "images", "video", "videos")
            return ChatApp(folder, emptyList(), rx(Regex.escape(folder)), if (plain) parts.takeLast(2).joinToString("/") else parts.last(), true)
        }

        /** Chosen folders come first, the deepest one before those around it. */
        fun with(folders: Set<String>) = folders.sortedByDescending { it.length }.map(::own) + all

        private fun rx(s: String) = Regex("^(?:$s)/", RegexOption.IGNORE_CASE)

        // WhatsApp, Telegram, Viber and WeChat paths come from SD Maid SE (GPL-3.0).
        val all = listOf(
            ChatApp("WhatsApp", listOf("com.whatsapp"), rx("(?:Android/media/com\\.whatsapp/)?WhatsApp/(?:accounts/\\d+/)?Media/WhatsApp (?:Images|Video|Animated Gifs|Audio|Documents|Voice Notes|Video Notes)")),
            ChatApp("WhatsApp Business", listOf("com.whatsapp.w4b"), rx("(?:Android/media/com\\.whatsapp\\.w4b/)?WhatsApp Business/(?:accounts/\\d+/)?Media/WhatsApp Business (?:Images|Video|Animated Gifs|Audio|Documents|Voice Notes|Video Notes)")),
            ChatApp("Telegram", listOf("org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus", "org.thunderdog.challegram"), rx("Telegram/Telegram (?:Audio|Documents|Images|Video|Stories|Files)|(?:Pictures|Movies|Music|Download)/(?:Telegram|AyuGram)|Android/(?:data|media)/org\\.(?:telegram|thunderdog)\\.[\\w.]+/(?:files/)?(?:Telegram/Telegram (?:Audio|Documents|Images|Video|Stories|Files)|documents|music|videos|video_notes|animations|voice|photos|stories)")),
            ChatApp("Messenger", listOf("com.facebook.orca"), rx("(?:Pictures|Movies|DCIM)/Messenger")),
            // These keep chats inside the app; only what was saved to the phone can be listed.
            ChatApp("Instagram", listOf("com.instagram.android"), rx("(?:Pictures|Movies|DCIM|Download)/Instagram")),
            ChatApp("Snapchat", listOf("com.snapchat.android"), rx("(?:(?:Pictures|Movies|DCIM|Download)/)?Snapchat")),
            ChatApp("Signal", listOf("org.thoughtcrime.securesms"), rx("(?:Pictures|Movies|Music|DCIM|Download)/Signal")),
            ChatApp("Discord", listOf("com.discord"), rx("(?:Pictures|Movies|DCIM|Download)/Discord")),
            ChatApp("Slack", listOf("com.Slack"), rx("(?:Pictures|Movies|DCIM|Download)/Slack")),
            ChatApp("Viber", listOf("com.viber.voip"), rx("viber/media/[^/]+|(?:Pictures|Movies)/Viber|Android/data/com\\.viber\\.voip/files/\\.(?:converted_gifs|converted_videos|import|image|video|gif|ptt|vptt)")),
            ChatApp("WeChat", listOf("com.tencent.mm"), rx("(?:Pictures|Movies)/(?:WeiXin|WeChat)|(?:Android/data/com\\.tencent\\.mm|tencent)/MicroMsg/[^/]+/(?:sns|video|image2|voice2)")),
        )
    }
}

private val messageFile = Regex("crypt\\d*|db|db-(?:wal|shm|journal)|sqlite")

/** Message stores and their backups. Mods rename them (GBBackups), so any mention counts: losing one loses the chats. */
fun isMessages(rel: String) = rel.lowercase().let {
    "backup" in it || "database" in it || "msgstore" in it || messageFile.matches(it.substringAfterLast('/').substringAfterLast('.', ""))
}

/** The storage itself and Android's own folders hold too much that is not one app's. */
fun canWatch(folder: String) = folder.isNotEmpty() && '|' !in folder && folder.lowercase() !in setOf("android", "android/data", "android/media", "android/obb")

/** The folders right inside [folder] and their sizes, biggest first. */
fun folders(index: Index, folder: String): List<Pair<String, Long>> {
    val start = if (folder.isEmpty()) "" else "$folder/"
    val sizes = HashMap<String, Long>()
    fun add(rel: String, size: Long) {
        if (!rel.startsWith(start)) return
        val name = rel.substring(start.length).substringBefore('/')
        sizes.merge(start + name, size, Long::plus)
    }
    index.dirs.forEach { add(index.rel(it), 0) }
    index.files.forEach { file -> index.rel(file.path).let { if (it.indexOf('/', start.length) > 0) add(it, file.size) } }
    return sizes.toList().sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })
}

private val chatName = Regex("whats|insta|telegram|messenger|snapchat|viber|wechat|signal|discord|tiktok|facebook|twitter", RegexOption.IGNORE_CASE)

/** Folders named like a chat app that none of the known places cover, such as those of modded apps. */
fun likelyFolders(index: Index): List<Pair<String, Long>> {
    // What a known app keeps beside its media is its own business: stickers, status files and the like.
    val known = ChatApp.all.flatMapTo(HashSet()) { it.pkgs }
    val sizes = HashMap<String, Long>()
    for (file in index.files) {
        val rel = index.rel(file.path)
        val parts = rel.split('/')
        val deep = when (parts[0].lowercase()) {
            "android" -> 3
            "pictures", "movies", "dcim", "download", "music", "documents" -> 2
            else -> 1
        }
        if (parts.size <= deep || !chatName.containsMatchIn(parts[deep - 1]) || parts[deep - 1] in known || isMessages(rel) || index.apps.any { it.owns(rel) }) continue
        sizes.merge(parts.take(deep).joinToString("/"), file.size, Long::plus)
    }
    return sizes.toList().filter { it.second >= 1_000_000 }.sortedByDescending { it.second }
}

class ChatFile(val entry: FileEntry, val type: Type, val sent: Boolean)

class ChatMedia(val app: ChatApp, val files: List<ChatFile>) {
    val size = files.sumOf { it.entry.size }
}

fun chats(index: Index): List<ChatMedia> {
    val byApp = index.apps.associateWith { ArrayList<ChatFile>() }
    for (file in index.files) {
        if (file.name == ".nomedia") continue
        val rel = index.rel(file.path)
        val app = index.apps.firstOrNull { it.owns(rel) } ?: continue
        if (app.own && isMessages(rel)) continue
        val folder = rel.lowercase()
        val type = when {
            "voice" in folder || "/.ptt/" in folder -> Type.AUDIO
            "documents/" in folder -> Type.DOCUMENT
            else -> Type.of(file).let { if (it == Type.OTHER && !app.own) Type.DOCUMENT else it }
        }
        byApp.getValue(app) += ChatFile(file, type, "/sent/" in folder)
    }
    return byApp.map { (app, files) -> ChatMedia(app, files.sortedByDescending { it.entry.size }) }
        .filter { it.files.isNotEmpty() }.sortedByDescending { it.size }
}

fun oldChats(chats: List<ChatMedia>, now: Long): List<Node> = chats.mapNotNull { chat ->
    val old = chat.files.filter { it.entry.time < now - 182 * DAY }
    val parts = old.groupBy { it.type }.map { (type, files) ->
        Node("chat:${chat.app.name}:$type", type.title, children = files.map { it.entry.node() })
    }.sortedByDescending { it.size }
    if (parts.isEmpty()) null
    else Node("chat:${chat.app.name}", chat.app.title, children = parts, detail = "Older than 6 months")
}

const val LARGE = 100_000_000L

fun large(index: Index): List<Node> =
    index.files.filter { it.size >= LARGE && !index.rel(it.path).startsWith("Android/", true) }
        .sortedByDescending { it.size }.map { it.node(detail = index.rel(it.path).substringBeforeLast('/', "Main storage")) }

/** Pictures, videos, audio and documents people have, newest first. What apps keep for themselves and small preview copies are not theirs. */
fun byType(files: List<FileEntry>): Map<Type, List<FileEntry>> = files
    .filter { f -> f.name != ".nomedia" && APP_ONLY.none { it in f.path } }.sortedByDescending { it.time }.groupBy(Type::of)

private val APP_ONLY = listOf("/Android/data/", "/Android/obb/", "/.thumbnails/")

/** What fills shared storage, biggest first. */
fun breakdown(index: Index, chats: List<ChatMedia>): List<Pair<String, Long>> {
    val chatPaths = chats.flatMapTo(HashSet()) { c -> c.files.map { it.entry.path } }
    val sizes = LinkedHashMap<String, Long>()
    for (file in index.files) {
        if ("/Android/data/" in file.path || "/Android/obb/" in file.path) continue
        val name = if (file.path in chatPaths) "Chats" else Type.of(file).title
        sizes.merge(name, file.size, Long::plus)
    }
    return sizes.toList().sortedByDescending { it.second }
}
