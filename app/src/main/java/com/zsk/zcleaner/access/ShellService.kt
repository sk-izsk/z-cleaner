package com.zsk.zcleaner.access

import android.os.ParcelFileDescriptor
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** Lives in Shizuku's process with ADB rights. Only z-cleaner can bind to it. */
class ShellService : IShell.Stub() {
    override fun destroy() = exitProcess(0)

    override fun run(args: Array<String>, timeoutSeconds: Int): ParcelFileDescriptor {
        val (read, write) = ParcelFileDescriptor.createPipe()
        Thread {
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                val code = try {
                    val process = ProcessBuilder(*args).redirectErrorStream(true).start()
                    process.outputStream.close()
                    // Some commands hang for good on newer Android instead of failing.
                    Thread {
                        if (!process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)) process.destroyForcibly()
                    }.start()
                    process.inputStream.use { it.copyTo(out) }
                    process.waitFor()
                } catch (_: java.io.IOException) {
                    -1
                }
                runCatching { out.write(byteArrayOf(0) + code.toString().toByteArray()) }
            }
        }.start()
        return read
    }
}
