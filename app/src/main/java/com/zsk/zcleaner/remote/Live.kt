package com.zsk.zcleaner.remote

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.io.IOException
import java.util.concurrent.BlockingQueue
import java.util.concurrent.TimeUnit

const val LIVE_WIDTH = 960
const val LIVE_HEIGHT = 540

/** Shows H.264 as Android's screenrecord writes it, piece by piece, until an empty piece comes. Interrupt the thread to stop it. */
fun play(pieces: BlockingQueue<ByteArray>, surface: Surface, onPicture: () -> Unit) {
    val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    try {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, LIVE_WIDTH, LIVE_HEIGHT)
        // Else some decoders keep the first 20 pictures back. A decoder that does not know a key skips it.
        format.setInteger("low-latency", 1)
        format.setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
        format.setInteger("vendor.qti-ext-dec-picture-order.enable", 1)
        codec.configure(format, surface, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val units = Units()
        fun show() {
            while (true) {
                val out = codec.dequeueOutputBuffer(info, 0)
                if (out >= 0) { codec.releaseOutputBuffer(out, true); onPicture() } else if (out == MediaCodec.INFO_TRY_AGAIN_LATER) return
            }
        }
        while (true) {
            val piece = pieces.poll(PAUSE, TimeUnit.MILLISECONDS)
            if (piece?.isEmpty() == true) return
            for (unit in if (piece == null) units.end() else units.add(piece)) {
                var at = -1
                while (at < 0) {
                    if (Thread.interrupted()) throw InterruptedException()
                    at = codec.dequeueInputBuffer(10_000)
                    show()
                }
                val room = codec.getInputBuffer(at)!!
                if (unit.size > room.capacity()) { codec.queueInputBuffer(at, 0, 0, 0, 0); continue }
                room.put(unit)
                codec.queueInputBuffer(at, 0, unit.size, System.nanoTime() / 1000, 0)
            }
            show()
        }
    } catch (e: IllegalStateException) {
        // The picture went off the screen, or this phone cannot decode it.
        throw IOException(e)
    } finally {
        codec.release()
    }
}

/** After this long without a new piece, the last picture has arrived whole. Nothing in the stream says so. */
private const val PAUSE = 100L

/** Cuts the stream at its start codes (0 0 0 1), since the decoder wants whole units. */
class Units {
    private var rest = ByteArray(0)

    /** What is left, when nothing follows for now. */
    fun end(): List<ByteArray> = if (rest.size > 4) listOf(rest).also { rest = ByteArray(0) } else emptyList()

    fun add(piece: ByteArray): List<ByteArray> {
        val from = (rest.size - 3).coerceAtLeast(1)
        val all = rest + piece
        val out = ArrayList<ByteArray>()
        var start = 0
        var i = from
        while (i + 3 < all.size) {
            if (all[i] == ZERO && all[i + 1] == ZERO && all[i + 2] == ZERO && all[i + 3] == ONE) { out += all.copyOfRange(start, i); start = i; i += 4 } else i++
        }
        rest = all.copyOfRange(start, all.size)
        return out
    }

    private companion object { const val ZERO: Byte = 0; const val ONE: Byte = 1 }
}
