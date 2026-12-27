/*
 * Rule format, matching and data from SD Maid SE by d4rken (GPL-3.0),
 * https://github.com/d4rken-org/sdmaid-se at 066df15.
 * JsonAppSieve and ManualMarker rewritten for z-cleaner in December 2026: plain string checks, no regex markers.
 */
package com.zsk.zcleaner.scan

import org.json.JSONArray
import org.json.JSONObject

enum class Area { SDCARD, PUBLIC_DATA, PUBLIC_MEDIA }

class CacheRule(
    val label: String,
    private val areas: Set<Area>,
    private val pkgs: Set<String>,
    private val starts: List<String>,
    private val contains: List<String>,
    private val not: List<String>,
    patterns: List<String>,
) {
    private val regexes by lazy { patterns.map { Regex(it, RegexOption.IGNORE_CASE) } }

    /** [path] is relative to its area. A rule written for certain apps only counts while one is installed. */
    fun matches(area: Area, path: String, installed: Set<String>): Boolean {
        if (area !in areas || pkgs.isNotEmpty() && pkgs.none { it in installed }) return false
        if (starts.isNotEmpty() && starts.none { path.startsWith(it, true) }) return false
        if (contains.isNotEmpty() && contains.none { path.contains(it, true) }) return false
        if (not.any { path.contains(it, true) }) return false
        if (pkgs.isNotEmpty() && area != Area.SDCARD && path.substringBefore('/') !in pkgs) return false
        // Some rules name only a folder. One that names nothing at all must not match everything.
        return if (regexes.isEmpty()) starts.isNotEmpty() || contains.isNotEmpty() else regexes.any { it.matches(path) }
    }

    fun owner(installed: Set<String>) = pkgs.firstOrNull { it in installed }

    companion object {
        val files = mapOf(
            "hidden_caches_files" to "Hidden caches",
            "thumbnail_files" to "Thumbnails",
            "webcaches" to "Web pages",
            "advertisement_files" to "Ads",
            "analytics_files" to "Tracking files",
            "bug_reporting_files" to "Crash files",
        )

        fun parse(label: String, json: String): List<CacheRule> =
            JSONObject(json).getJSONArray("appFilter").objects().flatMap { app ->
                app.getJSONArray("fileFilter").objects().mapNotNull { f ->
                    val areas = f.strings("locations").mapNotNull { a -> Area.entries.find { it.name == a } }.toSet()
                    if (areas.isEmpty()) null
                    else CacheRule(
                        label, areas, app.strings("packages").toSet(), f.strings("startsWith"),
                        f.strings("contains"), f.strings("notContains"), f.strings("patterns"),
                    )
                }
            }
    }
}

/** Which removed or installed app a folder in shared storage belongs to. */
class Clutter(json: String) {
    class Claim(val pkgs: List<String>, val regexes: List<Regex>, val risky: Boolean)

    private val byPath = HashMap<String, MutableList<Claim>>()

    init {
        JSONArray(json).objects().forEach { entry ->
            val pkgs = entry.strings("pkgs")
            val regexes = entry.strings("regexPkgs").map(::Regex)
            entry.getJSONArray("mrks").objects().forEach { m ->
                if (m.getString("loc") == "SDCARD" && m.has("path") && !m.has("regex"))
                    byPath.getOrPut(m.getString("path").lowercase()) { ArrayList() } +=
                        Claim(pkgs, regexes, m.has("flags") || m.has(",flags"))
            }
        }
    }

    fun claims(rel: String): List<Claim> = byPath[rel.lowercase()].orEmpty()

    /** The removed owner, or null when an owner is installed or the folder is one people keep files in. */
    fun removedOwner(rel: String, installed: Set<String>): String? {
        val claims = claims(rel)
        if (claims.isEmpty() || claims.any { it.risky }) return null
        val present = claims.any { c -> c.pkgs.any { it in installed } || c.regexes.any { r -> installed.any(r::matches) } }
        return if (present) null else claims.firstNotNullOfOrNull { it.pkgs.firstOrNull() } ?: rel.substringAfterLast('/')
    }
}

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

private fun JSONObject.strings(name: String): List<String> =
    optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
