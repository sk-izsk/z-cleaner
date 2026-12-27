package com.zsk.zcleaner.remote

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** Files with an app inside. The last three are zip files that hold it in parts. */
fun isApp(name: String) = name.substringAfterLast('.').lowercase() in setOf("apk", "apks", "xapk", "apkm")

private val cpu = Regex("(?:^|[./_-])(arm64_v8a|armeabi_v7a|armeabi|x86_64|x86|mips64|mips)\\.apk$")

/** Which files of a bundle go to a device with these processors, best one first. Null when none of them fits. */
fun parts(names: List<String>, cpus: List<String>): List<String>? {
    val apks = names.filter { it.endsWith(".apk", true) }
    apks.find { it.substringAfterLast('/') == "universal.apk" }?.let { return listOf(it) }
    // Google's own bundles also hold whole apps for old phones, and second versions of a part.
    val some = (apks.filter { it.startsWith("splits/") }.ifEmpty { apks }).filter { !Regex("_[2-9]\\.apk$").containsMatchIn(it) }
    fun cpuOf(name: String) = cpu.find(name.lowercase().replace('-', '_').replace("splits/", ""))?.groupValues?.get(1)
    val made = some.mapNotNullTo(HashSet(), ::cpuOf)
    val best = cpus.map { it.lowercase().replace('-', '_') }.firstOrNull { it in made }
    if (made.isNotEmpty() && best == null) return null
    return some.filter { val c = cpuOf(it); c == null || c == best }
}

/** Android's answer in words. */
fun whyNot(answer: String): String {
    val code = Regex("INSTALL_[A-Z_]+").find(answer)?.value ?: return "The device refused it."
    return when {
        "UPDATE_INCOMPATIBLE" in code -> "The app there is from another maker or a modded one. Uninstall it there first, which deletes its data."
        "DOWNGRADE" in code -> "The device has a newer version."
        "STORAGE" in code -> "Not enough space there."
        "ABI" in code -> "It is not made for that device's processor."
        "OLDER_SDK" in code -> "It needs a newer Android."
        "MISSING_SPLIT" in code -> "Parts of this app are missing. Use its whole bundle."
        "ABORTED" in code || "USER_RESTRICTED" in code -> "It was not allowed on that device."
        "VERIFICATION" in code -> "Play Protect on that device blocked it."
        else -> "The device refused it ($code)."
    }
}

/** Installs [file], or updates the app and keeps its data. Nothing is stored there on the way. True when game data was left out. */
suspend fun Link.install(file: File, onBytes: (Long) -> Unit): Boolean {
    suspend fun pm(vararg args: String) = run(Far.line("pm", *args), 300)
    suspend fun all(parts: List<Pair<Long, () -> java.io.InputStream>>) {
        val made = pm("install-create", "-r", "-S", "${parts.sumOf { it.first }}").text
        val id = Regex("\\[(\\d+)]").find(made)?.groupValues?.get(1) ?: throw Refused(whyNot(made))
        var done = false
        try {
            parts.forEachIndexed { i, (size, open) ->
                val said = feed("exec:pm install-write -S $size $id part$i.apk -", open, onBytes)
                if (!said.contains("Success")) throw Refused(whyNot(said))
            }
            val said = pm("install-commit", id).text
            // Commit ends the session itself, whether it worked or not.
            done = true
            if (!said.contains("Success")) throw Refused(whyNot(said))
        } finally {
            if (!done && this.open) quietly { pm("install-abandon", id) }
        }
    }
    if (file.extension.equals("apk", true)) { all(listOf(file.length() to { file.inputStream() })); return false }
    val zip = try { ZipFile(file) } catch (_: IOException) { throw Refused("${file.name} is damaged or not a bundle.") }
    return zip.use {
        val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
        val cpus = run("getprop ro.product.cpu.abilist", 20).text.trim().split(',')
        val names = parts(entries.map { it.name }, cpus) ?: throw Refused("It is not made for that device's processor.")
        if (names.isEmpty()) throw Refused("There is no app in ${file.name}.")
        all(names.map { n -> zip.getEntry(n).let { it.size to { zip.getInputStream(it) } } })
        entries.any { it.name.endsWith(".obb", true) }
    }
}
