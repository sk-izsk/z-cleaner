/* How a refused key, a sleeping TV and a wrong code are told apart follows Tellyscope (GPL-3.0), https://github.com/man15h/tellyscope. */
package com.zsk.zcleaner.remote

import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore
import com.flyfishxu.kadb.exception.AdbPairAuthException
import com.zsk.zcleaner.access.Out
import java.io.EOFException
import android.view.Surface
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.ForwardingSink
import okio.ForwardingSource
import okio.Path.Companion.toPath
import okio.sink
import okio.source

/** Runs one command line on a device. Throws [IOException] when the device is gone. */
fun interface Shell {
    suspend fun run(command: String, timeout: Int): Out
}

sealed interface Joined {
    class Ok(val link: Link) : Joined
    /** Wireless debugging that has never met this phone. */
    data object NeedsCode : Joined
    data object NotAllowed : Joined
    data object Unreachable : Joined
}

/** One open ADB connection. */
class Link private constructor(private val adb: Kadb) : Shell, AutoCloseable {
    val open get() = adb.connectionCheck()

    override suspend fun run(command: String, timeout: Int): Out {
        // Kadb would quietly connect again, and that puts a new question on a TV that said no.
        if (!open) throw IOException("closed")
        return try {
            withTimeoutOrNull(timeout * 1000L) { runInterruptible(Dispatchers.IO) { adb.shell(command) } }?.let { Out(it.exitCode, it.output) }
                ?: throw IOException("no answer")
        } catch (e: IllegalStateException) {
            if (e is CancellationException) throw e
            throw IOException(e)
        }
    }

    /** Empty too when Android keeps the folder closed: ADB does not tell the two apart. */
    suspend fun list(path: String): List<Entry> {
        // The slash makes a link such as /sdcard open the folder it stands for.
        val folder = path.trimEnd('/') + "/"
        val all = talk { adb.openSync().use { it.list(folder) } }.filter { it.name != "." && it.name != ".." }.map {
            val kind = it.mode and 0xF000
            Entry(folder + it.name, it.name, kind == 0x4000, if (kind == 0x8000) it.size else 0, it.mtimeSec * 1000, kind == 0xA000)
        }
        // Where a link leads is only known by asking.
        val open = Far.batches(all.filter { it.link }.map { it.path })
            .flatMapTo(HashSet()) { run(Far.line("sh", "-c", "for p; do [ -d \"\$p\" ] && printf '%s\\n' \"\$p\"; done", "sh", *it.toTypedArray()), 30).text.lines() }
        return all.map { if (it.path in open) it.copy(folder = true) else it }.inOrder()
    }

    suspend fun pull(path: String, to: File, onBytes: (Long) -> Unit) = talk { job ->
        to.sink().use { file ->
            adb.pull(object : ForwardingSink(file) {
                override fun write(source: Buffer, byteCount: Long) { job.ensureActive(); super.write(source, byteCount); onBytes(byteCount) }
            }, path)
        }
    }

    suspend fun push(from: File, path: String, onBytes: (Long) -> Unit) = talk { job ->
        from.source().use { file ->
            adb.push(object : ForwardingSource(file) {
                override fun read(sink: Buffer, byteCount: Long): Long { job.ensureActive(); return super.read(sink, byteCount).also { if (it > 0) onBytes(it) } }
            }, path, 420, from.lastModified())
        }
    }

    /** Starts [service] and gives it the bytes of [from]. Returns what it says at the end. */
    suspend fun feed(service: String, from: () -> InputStream, onBytes: (Long) -> Unit): String = talk { job ->
        adb.open(service).use { stream ->
            from().use { file ->
                val bytes = ByteArray(1 shl 16)
                while (true) {
                    job.ensureActive()
                    val n = file.read(bytes)
                    if (n < 0) break
                    stream.sink.write(bytes, 0, n)
                    onBytes(n.toLong())
                }
            }
            stream.sink.flush()
            stream.source.readUtf8()
        }
    }

    /** Saves what [service] prints, byte for byte. */
    suspend fun save(service: String, to: File) = talk { _ -> adb.open(service).use { stream -> to.sink().use { stream.source.readAll(it) } } }

    /**
     * Sends [keys] through the helper in tools/helper, which answers in a few thousandths of a second. Runs until cancelled.
     * Throws when the helper cannot run there.
     */
    suspend fun helper(dex: ByteArray, keys: ReceiveChannel<String>, onAnswer: (Boolean) -> Unit) {
        val path = "/data/local/tmp/z-cleaner-keys.dex"
        talk { adb.push(Buffer().write(dex), path, 420, System.currentTimeMillis()) }
        val stream = talk { adb.open("exec:CLASSPATH=$path app_process / com.zsk.zcleaner.helper.Keys $path") }
        try {
            // A TV's own libraries may print lines in between.
            suspend fun hear(vararg wanted: String): String = withTimeoutOrNull(15_000) {
                talk { generateSequence { stream.source.readUtf8Line() ?: throw IOException("helper ended") }.first { it in wanted } }
            } ?: throw IOException("helper silent")
            hear("ready")
            for (key in keys) {
                talk { stream.sink.writeUtf8("$key\n").flush() }
                onAnswer(hear("1", "0") == "1")
            }
        } finally {
            quietly { talk { stream.close() } }
            quietly { run("rm -f $path", 10) }
        }
    }

    /** Shows the screen of the device on [surface] until cancelled. Nothing is stored there. */
    suspend fun live(surface: Surface, onPicture: () -> Unit) {
        val record = "screenrecord --output-format=h264 --size ${LIVE_WIDTH}x$LIVE_HEIGHT --bit-rate 3000000"
        while (true) {
            var seen = false
            val stream = talk { adb.open("exec:$record --time-limit 170 -") }
            val pieces = ArrayBlockingQueue<ByteArray>(64)
            val reader = hands.launch {
                try {
                    val bytes = ByteArray(1 shl 16)
                    while (true) {
                        val n = stream.source.read(bytes)
                        if (n < 0) break
                        if (n > 0) runInterruptible { pieces.put(bytes.copyOf(n)) }
                    }
                } catch (_: IOException) {
                } catch (_: IllegalStateException) {
                }
                runInterruptible { pieces.put(ByteArray(0)) }
            }
            try {
                talk { play(pieces, surface) { seen = true; onPicture() } }
            } finally {
                reader.cancel()
                quietly { talk { stream.close() } }
                // With a still picture it would only notice at its next frame.
                quietly { run("pkill -f '$record'", 10) }
            }
            // Android stops a recording after three minutes, so it starts again. Without any picture it never will.
            if (!seen) throw IOException("no picture")
        }
    }

    /** For tidying up after something was stopped. */
    suspend fun quietly(block: suspend () -> Unit) { withContext(NonCancellable) { try { block() } catch (_: IOException) { } } }

    private suspend fun <T> talk(block: (Job) -> T): T {
        if (!open) throw IOException("closed")
        val job = currentCoroutineContext().job
        return try {
            runInterruptible(Dispatchers.IO) { block(job) }
        } catch (e: IllegalStateException) {
            if (e is CancellationException) throw e
            throw IOException(e)
        }
    }

    override fun close() = adb.close()

    companion object {
        private val hands = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** One key for this app, so a device has to say yes only once. It never leaves the app's own folder. */
        fun useKey(file: File) = KadbCert.configure(OkioFilePrivateKeyStore(file.path.toPath()))

        /** Only addresses inside a home, office or VPN. ADB must never travel over the open internet. */
        fun isNear(host: String): Boolean {
            val n = host.split('.').map { it.toIntOrNull()?.takeIf { v -> v in 0..255 } ?: return false }
            if (n.size != 4) return false
            return n[0] == 10 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1] in 16..31 || n[0] == 169 && n[1] == 254 || n[0] == 100 && n[1] in 64..127
        }

        suspend fun answers(host: String, port: Int, wait: Int = 3_000): Boolean = try {
            runInterruptible(Dispatchers.IO) { Socket().use { it.connect(InetSocketAddress(host, port), wait) } }
            true
        } catch (_: IOException) {
            false
        }

        /** Waits up to a minute, since someone may have to walk to the TV and press Allow. */
        suspend fun join(host: String, port: Int): Joined {
            if (!isNear(host) || port !in 1..65535 || !answers(host, port)) return Joined.Unreachable
            val adb = Kadb.create(host, port, 3_000)
            // A blocking read does not stop when cancelled. Closing the connection ends it.
            val hello = hands.async { adb.shell("echo ok").output.trim() }
            var kept = false
            return try {
                when (withTimeoutOrNull(60_000) { hello.await() }) {
                    "ok" -> { kept = true; Joined.Ok(Link(adb)) }
                    null -> Joined.NotAllowed
                    else -> Joined.Unreachable
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: AdbPairAuthException) {
                Joined.NeedsCode
            } catch (e: Exception) {
                val causes = generateSequence<Throwable>(e) { it.cause }.take(9).toList()
                when {
                    causes.any { it is SSLException && it.message.orEmpty().contains("alert", true) } -> Joined.NeedsCode
                    causes.any { it is EOFException || it is InterruptedIOException } && answers(host, port) -> Joined.NotAllowed
                    else -> Joined.Unreachable
                }
            } finally {
                if (!kept) adb.close()
            }
        }

        /** Null when it worked, else what to tell the person. */
        suspend fun pair(host: String, port: Int, code: String): String? {
            if (!isNear(host)) return "That address is not on your own network."
            val work = hands.async { Kadb.pair(host, port, code) }
            return try {
                if (withTimeoutOrNull(30_000) { work.await(); true } == true) null else "The device stopped answering."
            } catch (e: CancellationException) {
                throw e
            } catch (_: AdbPairAuthException) {
                "That code is not right. Open the pairing box again for a new one."
            } catch (_: Exception) {
                "Could not pair. Keep the pairing box open on the other device and try again."
            } finally {
                work.cancel()
            }
        }
    }
}
