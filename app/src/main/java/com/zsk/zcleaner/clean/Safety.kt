package com.zsk.zcleaner.clean

import com.zsk.zcleaner.scan.BIN_DIR
import com.zsk.zcleaner.scan.ChatApp
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.isMessages
import java.io.File

/** The last gate before anything is removed. Every deletion in the app passes through here. */
object Safety {
    private val keep = setOf(
        "android", "android/data", "android/obb", "android/media", "dcim", "dcim/camera", "dcim/screenshots",
        "pictures", "pictures/screenshots", "movies", "music", "download", "downloads", "documents", "podcasts",
        "ringtones", "alarms", "notifications", "audiobooks", "recordings", "whatsapp", "whatsapp/media", "telegram",
    )
    private val privateCache = Regex("/data/(?:user/\\d+|data)/[A-Za-z][\\w.]*/(?:cache|code_cache)/[^/]+")
    private val systemLog = Regex("/data/(?:tombstones|anr|system/dropbox)/[^/]+")

    /** Syncthing stops syncing a folder that has lost its empty .stfolder. */
    fun isProtected(rel: String) = rel.trim('/').lowercase().let { it in keep || it.substringAfterLast('/') == ".stfolder" }

    /** [path] ends with a slash for an empty folder. */
    fun allowed(path: String, kind: Kind, roots: List<String>, installed: Set<String>, apps: List<ChatApp> = ChatApp.all): Boolean {
        val plain = path.removeSuffix("/")
        if (plain.any { it == '\n' || it == '\u0000' } || File(plain).toPath().normalize().toString() != plain) return false
        val name = plain.substringAfterLast('/')
        if (name == "." || name == "..") return false
        if (privateCache.matches(plain)) return kind == Kind.CACHES
        if (systemLog.matches(plain)) return kind == Kind.LOGS
        val root = roots.firstOrNull { plain.startsWith("$it/") } ?: return false
        val rel = plain.substring(root.length + 1)
        val parts = rel.split('/')
        if (isProtected(rel) || parts[0] == BIN_DIR) return false
        if (!parts[0].equals("Android", true)) return true
        if (parts.size < 4) return false
        return when (parts[1].lowercase()) {
            "media" -> kind != Kind.LEFTOVERS
            "data", "obb" -> when (kind) {
                Kind.LEFTOVERS -> parts[2] !in installed
                Kind.CACHES -> parts[1].equals("data", true)
                Kind.CHATS -> apps.any { it.owns(rel) && !(it.own && isMessages(rel)) }
                else -> false
            }
            else -> false
        }
    }

    /** False when a folder on the way is a link that leads somewhere else. */
    fun isInPlace(path: String, root: String): Boolean = try {
        val parent = File(path.removeSuffix("/")).parentFile!!
        parent.canonicalPath == File(root).canonicalPath + parent.path.removePrefix(root)
    } catch (_: java.io.IOException) {
        false
    }
}
