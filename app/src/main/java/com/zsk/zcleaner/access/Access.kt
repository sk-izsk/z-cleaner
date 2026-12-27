package com.zsk.zcleaner.access

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process as OsProcess
import com.zsk.zcleaner.BuildConfig
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Index
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

enum class Level { NORMAL, ADB, ROOT }

enum class Helper { MISSING, STOPPED, NOT_ALLOWED, READY }

class Out(val code: Int, val text: String) {
    val ok get() = code == 0
}

const val SHIZUKU = "moe.shizuku.privileged.api"

/** Runs commands with ADB rights through Shizuku, or as root. Arguments are never pasted into a command line. */
class Access(private val context: Context) {
    val user = OsProcess.myUid() / 100_000
    private val _level = MutableStateFlow(Level.NORMAL)
    val level: StateFlow<Level> = _level
    private val _helper = MutableStateFlow(Helper.MISSING)
    val helper: StateFlow<Helper> = _helper
    val elevated get() = level.value != Level.NORMAL

    private var shell: IShell? = null
    private val gate = Mutex()

    init {
        Shizuku.addBinderReceivedListenerSticky { refresh() }
        Shizuku.addBinderDeadListener { shell = null; refresh() }
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
        refresh()
    }

    fun refresh() {
        _helper.value = when {
            Shizuku.pingBinder() ->
                when (allowed()) {
                    true -> Helper.READY
                    false -> Helper.NOT_ALLOWED
                    null -> Helper.STOPPED
                }
            context.packageManager.getLaunchIntentForPackage(SHIZUKU) != null -> Helper.STOPPED
            else -> Helper.MISSING
        }
        if (_level.value != Level.ROOT) _level.value = if (_helper.value == Helper.READY) Level.ADB else Level.NORMAL
    }

    /** A widget can start the app from nothing, and Shizuku needs a moment to say hello. */
    suspend fun settle() { withTimeoutOrNull(1_500) { helper.first { it != Helper.STOPPED } } }

    /** Null while Shizuku's binder is here but not answering yet; the listener asks again once it does. */
    private fun allowed() = try {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: RuntimeException) {
        null
    }

    fun askShizuku() {
        try {
            if (Shizuku.pingBinder() && !Shizuku.isPreV11()) Shizuku.requestPermission(1)
        } catch (_: RuntimeException) {
            refresh()
        }
    }

    /** Shows the root manager's own question. Only called when the person chose root. */
    suspend fun askRoot(): Boolean {
        val allowed = su(listOf("id", "-u"), 60).text.trim() == "0"
        if (allowed) _level.value = Level.ROOT else leaveRoot()
        return allowed
    }

    fun leaveRoot() {
        if (_level.value == Level.ROOT) _level.value = Level.NORMAL
        refresh()
    }

    suspend fun run(vararg args: String, timeout: Int = 60): Out = when (level.value) {
        Level.ROOT -> su(args.toList(), timeout)
        Level.ADB -> shizuku(args.toList(), timeout)
        Level.NORMAL -> Out(-1, "")
    }

    /** Root sees shared storage at its real place, not through the per-app view. */
    fun map(path: String) =
        if (level.value == Level.ROOT) path.replaceFirst(Regex("^/storage/emulated/(\\d+)"), "/data/media/$1") else path

    suspend fun files(dir: String): List<FileEntry> {
        val real = map(dir)
        val out = run("find", real, "-type", "f", "-exec", "stat", "-c", "%s %Y %n", "{}", "+", timeout = 180)
        // Not asked from the level again: that can change while the command runs.
        return Index.parseStat(out.text, real).map { FileEntry(dir + it.path.removePrefix(real), it.size, it.time) }
    }

    /** Returns the paths that are really gone. */
    suspend fun remove(paths: List<String>): Set<String> {
        val gone = HashSet<String>()
        for (batch in paths.chunked(200)) {
            val real = batch.associateBy(::map)
            run("sh", "-c", REMOVE, "sh", *real.keys.toTypedArray()).text.lines().mapNotNullTo(gone) { real[it] }
        }
        return gone
    }

    companion object {
        /**
         * A fixed script; the paths are its arguments. Skips a path when a folder on the way is a link, since an app
         * could point its cache somewhere else, and prints only what is surely gone. /data/user/0 is Android's own link.
         */
        const val REMOVE = "for p; do d=\"\${p%/*}\"; [ -x \"\$d\" ] || continue; ok=1; " +
            "while [ -n \"\$d\" ]; do [ -L \"\$d\" ] && [ \"\$d\" != /data/user/0 ] && ok=0; d=\"\${d%/*}\"; done; " +
            "[ \$ok = 1 ] && rm -rf -- \"\$p\" && [ ! -e \"\$p\" ] && [ ! -L \"\$p\" ] && printf '%s\\n' \"\$p\"; done"
    }

    private suspend fun shizuku(args: List<String>, timeout: Int): Out = withContext(Dispatchers.IO) {
        try {
            val pipe = service()?.run(args.toTypedArray(), timeout) ?: return@withContext Out(-1, "")
            val bytes = ParcelFileDescriptor.AutoCloseInputStream(pipe).use { it.readBytes() }
            val end = bytes.lastIndexOf(0)
            if (end < 0) Out(-1, "")
            else Out(String(bytes, end + 1, bytes.size - end - 1).toIntOrNull() ?: -1, String(bytes, 0, end))
        } catch (_: android.os.RemoteException) {
            shell = null
            Out(-1, "")
        } catch (_: IOException) {
            Out(-1, "")
        }
    }

    private suspend fun service(): IShell? = gate.withLock {
        shell?.takeIf { it.asBinder().pingBinder() } ?: withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine { next ->
                val args = Shizuku.UserServiceArgs(ComponentName(context, ShellService::class.java))
                    .daemon(false).processNameSuffix("shell").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                        shell = IShell.Stub.asInterface(binder)
                        if (next.isActive) next.resume(shell)
                    }

                    override fun onServiceDisconnected(name: ComponentName) { shell = null }
                }
                // Shizuku can stop at any moment, and then this throws.
                try {
                    Shizuku.bindUserService(args, connection)
                } catch (_: RuntimeException) {
                    refresh()
                    next.resume(null)
                }
            }
        }
    }

    /** The command is fixed; the arguments travel over stdin with zero bytes between them. */
    private suspend fun su(args: List<String>, timeout: Int): Out = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder("su", "-c", "xargs -0 env").redirectErrorStream(true).start()
        } catch (_: IOException) {
            return@withContext Out(-1, "")
        }
        val text = CompletableDeferred<String>()
        Thread { text.complete(runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("")) }.start()
        runCatching { process.outputStream.use { it.write(args.joinToString("\u0000", postfix = "\u0000").toByteArray()) } }
        if (process.waitFor(timeout.toLong(), TimeUnit.SECONDS)) Out(process.exitValue(), text.await())
        else {
            process.destroyForcibly()
            Out(-1, "")
        }
    }
}
