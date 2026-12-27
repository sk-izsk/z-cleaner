package com.zsk.zcleaner.clean

import android.content.Context
import android.content.pm.ServiceInfo
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4LocationData
import androidx.media3.container.Mp4TimestampData
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.zsk.zcleaner.graph
import com.zsk.zcleaner.scan.BIN_DIR
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.isNever
import com.zsk.zcleaner.ui.bytes
import com.zsk.zcleaner.widget.note
import com.zsk.zcleaner.widget.notify
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

enum class Quality(val title: String, val side: Int, val bitrate: Int) {
    HIGH("Full HD", 1080, 6_000_000), SMALL("HD, smallest", 720, 3_000_000);

    /** Sound and packaging included. */
    fun size(ms: Long) = (bitrate + 200_000L) * ms / 8_000
}

class Video(val entry: FileEntry, val ms: Long) {
    /** Zero when making it again would not save at least a third. */
    fun saves(quality: Quality) = (entry.size - quality.size(ms)).takeIf { it * 3 >= entry.size } ?: 0
}

/** For the screen: which video is being made, how far, and how the last run went. */
data class Shrinking(val at: Int = 0, val of: Int = 0, val percent: Int = 0, val saved: Long = 0, val failed: Int = 0, val busy: Boolean = false)

val shrinking = MutableStateFlow(Shrinking())

/** Android's own media list knows how long each video is, so nothing has to be opened here. */
fun videos(context: Context, roots: List<String>, never: Set<String>): List<Video> {
    val data = MediaStore.Video.Media.DATA
    val columns = arrayOf(data, MediaStore.Video.Media.DURATION)
    val found = ArrayList<Video>()
    context.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, columns, null, null, null)?.use { rows ->
        while (rows.moveToNext()) {
            val path = rows.getString(0) ?: continue
            val ms = rows.getLong(1)
            val file = File(path)
            val root = roots.firstOrNull { path.startsWith("$it/") } ?: continue
            if (ms < 1_000 || path.startsWith("$root/Android/", true) || "/." in path || isNever(never, path) || !file.isFile) continue
            found += Video(FileEntry(path, file.length(), file.lastModified()), ms)
        }
    }
    return found.filter { it.entry.size >= 20_000_000 }.sortedByDescending { it.entry.size }
}

private fun list(context: Context) = File(context.filesDir, "shrink")

fun shrink(context: Context, paths: List<String>, quality: Quality) {
    // A file, because WorkManager takes no more than 10 KB.
    list(context).writeText((listOf(quality.name) + paths).joinToString("\u0000"))
    shrinking.value = Shrinking(of = paths.size, busy = true)
    WorkManager.getInstance(context).enqueueUniqueWork("shrink", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<ShrinkWork>().build())
}

fun stopShrinking(context: Context) {
    WorkManager.getInstance(context).cancelUniqueWork("shrink")
    shrinking.value = Shrinking()
}

/** What must survive in the new file. */
class Facts(val ms: Long, val sound: Boolean, val taken: Long?, val place: Pair<Float, Float>?)

fun facts(path: String): Facts? {
    val reader = MediaMetadataRetriever()
    return try {
        reader.setDataSource(path)
        fun get(key: Int) = reader.extractMetadata(key)
        if (get(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == null) return null
        Facts(
            get(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null,
            get(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null,
            taken(get(MediaMetadataRetriever.METADATA_KEY_DATE)), place(get(MediaMetadataRetriever.METADATA_KEY_LOCATION)),
        )
    } catch (_: RuntimeException) {
        null
    } finally {
        reader.release()
    }
}

/** Reads 20240131T120000.000Z. A file without a date says 1904. */
fun taken(text: String?): Long? = runCatching {
    LocalDateTime.parse(text!!.take(15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")).toInstant(ZoneOffset.UTC).toEpochMilli()
}.getOrNull()?.takeIf { it > 0 }

/** Reads +12.3456-078.9012/. */
fun place(text: String?): Pair<Float, Float>? =
    Regex("^([+-][\\d.]+)([+-][\\d.]+)").find(text.orEmpty())?.let { (it.groupValues[1].toFloatOrNull() ?: return null) to (it.groupValues[2].toFloatOrNull() ?: return null) }

class ShrinkWork(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val graph = context.graph

    override suspend fun doWork(): Result {
        val lines = runCatching { list(applicationContext).readText() }.getOrDefault("").split('\u0000')
        val quality = Quality.entries.find { it.name == lines[0] } ?: return Result.success()
        val paths = lines.drop(1)
        // Android may refuse this in the background; the work then goes on as long as it is allowed to.
        runCatching { setForeground(getForegroundInfo()) }
        graph.roots().forEach { root -> File(root, BIN_DIR).listFiles { f -> f.name.startsWith(TEMP) }?.forEach { it.delete() } }
        var saved = 0L
        var failed = 0
        try {
            paths.forEachIndexed { i, path ->
                shrinking.value = Shrinking(i + 1, paths.size, 0, saved, failed, true)
                val less = one(File(path), quality) { shrinking.value = shrinking.value.copy(percent = it) }
                if (less > 0) saved += less else failed++
            }
        } finally {
            list(applicationContext).delete()
            shrinking.value = if (isStopped) Shrinking() else Shrinking(paths.size, paths.size, 100, saved, failed)
        }
        notify(applicationContext, if (saved > 0) "Videos are ${bytes(saved)} smaller" else "No video could be made smaller", "The originals are in the bin for $BIN_DAYS days.")
        return Result.success()
    }

    /** Returns the bytes saved. The original is only moved once the new file is known to be good, and it goes to the bin. */
    @OptIn(UnstableApi::class)
    private suspend fun one(file: File, quality: Quality, onProgress: (Int) -> Unit): Long = withContext(Dispatchers.IO) {
        val root = graph.roots().firstOrNull { file.path.startsWith("${it.path}/") } ?: return@withContext 0
        val size = file.length()
        val time = file.lastModified()
        val old = facts(file.path) ?: return@withContext 0
        if (StatFs(root.path).availableBytes < quality.size(old.ms) * 3 / 2 + 200_000_000) return@withContext 0
        val dir = File(root, BIN_DIR).apply { mkdirs() }
        runCatching { File(dir, ".nomedia").createNewFile() }
        val temp = File(dir, "$TEMP${UUID.randomUUID()}.mp4")
        try {
            // Phones that cannot write HDR get a second try in normal colours.
            val made = listOf(Composition.HDR_MODE_KEEP_HDR, Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                .any { mode -> temp.delete(); encode(file, temp, old, time, quality, mode, onProgress) }
            val new = if (made) facts(temp.path) else null
            val good = new != null && abs(new.ms - old.ms) <= 1_000 && (new.sound || !old.sound) && temp.length() in 1..size * 4 / 5
            if (!good || file.length() != size || file.lastModified() != time) return@withContext 0
            val less = size - temp.length()
            withContext(NonCancellable) { if (swap(file, temp, size, time)) less else 0 }
        } finally {
            temp.delete()
        }
    }

    private suspend fun swap(file: File, temp: File, size: Long, time: Long): Boolean {
        temp.setLastModified(time)
        if (!graph.bin.move(file.path, size)) return false
        var target = File(file.parentFile, "${file.nameWithoutExtension}.mp4")
        var n = 1
        while (target.exists()) target = File(file.parentFile, "${file.nameWithoutExtension} (${n++}).mp4")
        if (!temp.renameTo(target)) {
            graph.bin.items.first().firstOrNull { it.path == file.path }?.let { graph.bin.restore(it) }
            return false
        }
        MediaScannerConnection.scanFile(applicationContext, arrayOf(target.path), null, null)
        graph.watch.log("Videos made smaller", size, binned = true)
        return true
    }

    @OptIn(UnstableApi::class)
    private suspend fun encode(from: File, to: File, facts: Facts, time: Long, quality: Quality, hdr: Int, onProgress: (Int) -> Unit): Boolean = withContext(Dispatchers.Main) {
        val seconds = Mp4TimestampData.unixTimeToMp4TimeSeconds(facts.taken ?: time)
        val muxer = InAppMp4Muxer.Factory { entries ->
            // Without this the gallery would show an old video as made today.
            entries.removeAll { it is Mp4TimestampData || it is Mp4LocationData }
            entries += Mp4TimestampData(seconds, seconds)
            facts.place?.let { entries += Mp4LocationData(it.first, it.second) }
        }
        val transformer = Transformer.Builder(applicationContext)
            .setVideoMimeType(MimeTypes.VIDEO_H265).setMuxerFactory(muxer)
            .setEncoderFactory(
                DefaultEncoderFactory.Builder(applicationContext)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(quality.bitrate).build()).build(),
            ).build()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(from)))
            .setEffects(Effects(emptyList(), if (shortSide(from.path) > quality.side) listOf(Presentation.createForShortSide(quality.side)) else emptyList())).build()
        coroutineScope {
            val poll = launch {
                val holder = ProgressHolder()
                while (true) {
                    delay(400)
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                }
            }
            val done = suspendCancellableCoroutine { next ->
                transformer.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) = next.resume(true)
                    override fun onError(composition: Composition, result: ExportResult, error: ExportException) {
                        android.util.Log.w("z-cleaner", "Video not made smaller", error)
                        next.resume(false)
                    }
                })
                next.invokeOnCancellation { android.os.Handler(android.os.Looper.getMainLooper()).post { transformer.cancel() } }
                transformer.start(Composition.Builder(EditedMediaItemSequence.Builder(setOfNotNull(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO.takeIf { facts.sound })).addItem(item).build()).setHdrMode(hdr).build(), to.path)
            }
            poll.cancel()
            done
        }
    }

    private fun shortSide(path: String): Int {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(path)
            listOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                .mapNotNull { reader.extractMetadata(it)?.toIntOrNull() }.minOrNull() ?: 0
        } finally {
            reader.release()
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val note = note(applicationContext, "Making videos smaller", "You can keep using your phone.", "shrink")
        return when {
            Build.VERSION.SDK_INT >= 35 -> ForegroundInfo(4, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= 29 -> ForegroundInfo(4, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> ForegroundInfo(4, note)
        }
    }

    private companion object { const val TEMP = "shrink-" }
}
