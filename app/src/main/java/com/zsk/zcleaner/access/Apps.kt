package com.zsk.zcleaner.access

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process as OsProcess
import android.os.storage.StorageManager
import android.provider.Settings
import android.telecom.TelecomManager
import com.zsk.zcleaner.remote.Protected

class AppInfo(
    val pkg: String,
    val label: String,
    val system: Boolean,
    val frozen: Boolean,
    val size: Long,
    /** Cache inside the app, which other apps can never open. */
    val privateCache: Long,
    /** Cache in Android/data. Unknown before Android 12. */
    val sharedCache: Long,
    val lastUsed: Long,
    /** Since when a use would have been noticed: the install, or the start of Android's record. */
    val watchedSince: Long = 0,
    /** A preinstalled app that was uninstalled. It is still in the system image and can come back. */
    val removed: Boolean = false,
)

/** Apps someone added and has not opened for [days], biggest first. New ones, and ones Android has not watched that long, are left out. */
fun unused(apps: List<AppInfo>, untouchable: Set<String>, days: Int, now: Long): List<AppInfo> =
    apps.filter { !it.system && !it.frozen && it.pkg !in untouchable && maxOf(it.lastUsed, it.watchedSince) < now - days * 86_400_000L }
        .sortedByDescending { it.size }

class RunningApp(val pkg: String, val label: String, val bytes: Long, val idle: Boolean)

class Memory(val used: Long, val total: Long) {
    val percent get() = (used * 100 / total.coerceAtLeast(1)).toInt()
}

class Apps(private val context: Context, private val access: Access) {
    private val pm = context.packageManager

    val hasUsage: Boolean
        get() {
            val ops = context.getSystemService(AppOpsManager::class.java)
            @Suppress("DEPRECATION")
            return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, OsProcess.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
        }

    /** Includes apps removed with their data kept, so their folders are never called leftovers. */
    fun installed(): Set<String> =
        pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES).mapTo(HashSet()) { it.packageName }

    /** Only what can be opened now. */
    fun present(): Set<String> = pm.getInstalledApplications(0).mapTo(HashSet()) { it.packageName }

    fun list(): List<AppInfo> {
        // Asked for the year: left to choose, Android answers with the last month, and an app used before that looks unused.
        val usage = if (hasUsage) context.getSystemService(UsageStatsManager::class.java)
            .queryUsageStats(UsageStatsManager.INTERVAL_YEARLY, 0, System.currentTimeMillis()).orEmpty() else emptyList()
        val used = usage.groupBy { it.packageName }.mapValues { (_, all) ->
            // A VPN or a player is in use without being opened.
            all.maxOf { if (Build.VERSION.SDK_INT >= 29) maxOf(it.lastTimeUsed, it.lastTimeVisible, it.lastTimeForegroundServiceUsed) else it.lastTimeUsed }
        }
        val since = usage.minOfOrNull { it.firstTimeStamp } ?: System.currentTimeMillis()
        return pm.getInstalledApplications(0).filter { it.packageName != context.packageName }.map { app ->
            val stats = stats(app.packageName)
            val shared = if (stats != null && Build.VERSION.SDK_INT >= 31) stats.externalCacheBytes else 0
            AppInfo(
                app.packageName, app.loadLabel(pm).toString(), app.flags and ApplicationInfo.FLAG_SYSTEM != 0, !app.enabled,
                stats?.let { it.appBytes + it.dataBytes } ?: 0, ((stats?.cacheBytes ?: 0) - shared).coerceAtLeast(0), shared,
                used[app.packageName] ?: 0,
                try { maxOf(since, pm.getPackageInfo(app.packageName, 0).firstInstallTime) } catch (_: PackageManager.NameNotFoundException) { since },
            )
        }
    }

    fun removed(): List<AppInfo> = pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
        .filter { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.flags and ApplicationInfo.FLAG_INSTALLED == 0 }
        .map { AppInfo(it.packageName, it.loadLabel(pm).toString(), true, false, 0, 0, 0, 0, removed = true) }

    private fun stats(pkg: String) = try {
        if (hasUsage) context.getSystemService(StorageStatsManager::class.java)
            .queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, OsProcess.myUserHandle()) else null
    } catch (_: Exception) {
        null // the app was removed a moment ago, or its storage is not ready
    }

    /** Null when it cannot be measured. */
    fun privateCache(pkg: String): Long? = stats(pkg)?.let {
        (it.cacheBytes - if (Build.VERSION.SDK_INT >= 31) it.externalCacheBytes else 0).coerceAtLeast(0)
    }

    fun sharedCaches(): Long = if (Build.VERSION.SDK_INT < 31) 0
    else pm.getInstalledApplications(0).sumOf { stats(it.packageName)?.externalCacheBytes ?: 0 }

    fun memory(): Memory {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return Memory(info.totalMem - info.availMem, info.totalMem)
    }

    /** Things the phone needs while someone is using it. */
    fun untouchable(): Set<String> = buildSet {
        add(context.packageName); add(SHIZUKU); add("android")
        addAll(listOf("com.android.systemui", "com.android.settings", "com.android.phone", "com.google.android.gms"))
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.let { add(it.substringBefore('/')) }
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let(::add)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        pm.queryIntentActivities(home, 0).forEach { add(it.activityInfo.packageName) }
    }

    suspend fun running(): List<RunningApp> {
        if (!access.elevated) return emptyList()
        val installed = pm.getInstalledApplications(0).associateBy { it.packageName }
        return parseRunning(
            access.run("dumpsys", "activity", "lru").text, access.run("ps", "-A", "-o", "PID,RSS").text, access.user,
        ).filter { it.key in installed }.map { (pkg, p) ->
            RunningApp(pkg, installed.getValue(pkg).loadLabel(pm).toString(), p.first, p.second && pkg !in untouchable())
        }.sortedByDescending { it.bytes }
    }

    /** `am kill` leaves anything alone that is playing, showing or working. */
    suspend fun close(pkgs: Collection<String>) {
        val names = (pkgs - untouchable()).toTypedArray()
        if (names.isNotEmpty()) access.run("sh", "-c", "u=\$1; shift; for p; do am kill --user \"\$u\" \"\$p\"; done", "sh", "${access.user}", *names, timeout = 90)
    }

    suspend fun freeze(pkg: String, on: Boolean): Boolean {
        if (on && needed(pkg)) return false
        return if (on) access.run("pm", "disable-user", "--user", "${access.user}", pkg, timeout = 20).ok
        else access.run("pm", "enable", "--user", "${access.user}", pkg, timeout = 20).ok
    }

    private fun needed(pkg: String): Boolean {
        val system = try { pm.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0 } catch (_: PackageManager.NameNotFoundException) { return true }
        return Protected.keeps(pkg, untouchable(), system)
    }

    suspend fun stop(pkg: String): Boolean = !needed(pkg) && access.run("am", "force-stop", "--user", "${access.user}", pkg, timeout = 20).ok

    /** For preinstalled apps: gone for this person, still in the system image. */
    suspend fun removeForUser(pkg: String): Boolean =
        !needed(pkg) && access.run("pm", "uninstall", "--user", "${access.user}", pkg).ok

    suspend fun bringBack(pkg: String): Boolean = access.run("cmd", "package", "install-existing", "--user", "${access.user}", pkg).text.contains("installed for user")

    companion object {
        private val lruLine = Regex("#\\d+: (\\S+).*?\\s(\\d+):([\\w.]+)\\S*/(\\S+)")
        private val idleStates = setOf("cch", "cch+", "prev", "hvy", "svcb")

        /** Package to bytes and "every process is idle". Only this person's own apps, never system ones. */
        fun parseRunning(lru: String, ps: String, user: Int): Map<String, Pair<Long, Boolean>> {
            val rss = ps.lineSequence().mapNotNull { line ->
                val cells = line.trim().split(Regex("\\s+"))
                val pid = cells[0].toIntOrNull() ?: return@mapNotNull null
                pid to (cells.getOrNull(1)?.toLongOrNull() ?: 0) * 1024
            }.toMap()
            return lru.lineSequence().mapNotNull { lruLine.find(it) }
                .filter { it.groupValues[4].startsWith("u${user}a") }
                .groupBy { it.groupValues[3] }
                .mapValues { (_, all) ->
                    all.sumOf { rss[it.groupValues[2].toInt()] ?: 0 } to all.all { it.groupValues[1] in idleStates }
                }
        }
    }
}
