/*
 * PHash is the similar-photo comparison from SD Maid SE by d4rken (GPL-3.0),
 * https://github.com/d4rken-org/sdmaid-se at 066df15, itself based on Elliot Shepherd's pHash.
 * Changed for z-cleaner in December 2026: works on a plain array, returns two longs.
 */
package com.zsk.zcleaner.scan

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.cos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

@Entity
data class Print(
    @PrimaryKey val path: String,
    val size: Long,
    val time: Long,
    val sha: String? = null,
    val a: Long = 0,
    val b: Long = 0,
    val pixels: Int = 0,
    /** False when the picture could not be read or is too plain to compare. */
    val looks: Boolean = false,
    val looked: Boolean = false,
)

@Dao
interface PrintDao {
    @Query("SELECT * FROM Print") suspend fun all(): List<Print>
    @Upsert suspend fun save(prints: List<Print>)
    @Query("DELETE FROM Print WHERE path IN (:paths)") suspend fun drop(paths: List<String>)
}

enum class Match(val title: String) { EXACT("Exact"), CLOSE("Close"), SIMILAR("Similar") }

class DupePhoto(val entry: FileEntry, val pixels: Int = 0)

/** Best copy first. */
class DupeSet(val files: List<DupePhoto>, val match: Match) {
    val key get() = files.minOf { it.entry.path }

    fun extra(keep: String) = files.filter { it.entry.path != keep }

    fun node(index: Index): Node {
        val best = files.first().entry
        val where = index.rel(best.path).substringBeforeLast('/', "Main storage")
        return Node(
            "dupe:${best.path}", best.name, detail = "Keeps the one in $where",
            children = extra(best.path).map {
                it.entry.node(detail = index.rel(it.entry.path).substringBeforeLast('/', "Main storage"), keep = best.path)
            },
        )
    }
}

private val copyFolders = Regex("whatsapp|telegram|messenger|viber|wechat|weixin|download|/sent/|bluetooth", RegexOption.IGNORE_CASE)

/** Originals before copies from chats, then sharper, bigger, older. */
val bestFirst: Comparator<DupePhoto> =
    compareBy<DupePhoto> { copyFolders.containsMatchIn(it.entry.path) }
        .thenByDescending { it.pixels }.thenByDescending { it.entry.size }
        .thenBy { it.entry.time }.thenBy { it.entry.path.length }.thenBy { it.entry.path }

class Duplicates(private val dao: PrintDao) {
    suspend fun exact(index: Index): List<DupeSet> = withContext(Dispatchers.IO) {
        val known = dao.all().associateBy { it.path }
        val fresh = ArrayList<Print>()
        val sets = candidates(index).groupBy { it.size }.values.filter { it.size > 1 }.flatMap { same ->
            ensureActive()
            // The two ends rule out nearly every false match before the whole file is read.
            same.groupBy { ends(it) }.filterKeys { it != null }.values.filter { it.size > 1 }.flatMap { likely ->
                likely.groupBy { file ->
                    val old = known[file.path]?.takeIf { it.size == file.size && it.time == file.time }
                    old?.sha ?: sha(file)?.also { fresh += (old ?: Print(file.path, file.size, file.time)).copy(sha = it) }
                }.filterKeys { it != null }.values.filter { it.size > 1 }
            }
        }.map { set -> DupeSet(set.map { DupePhoto(it) }.sortedWith(bestFirst), Match.EXACT) }
        fresh.chunked(500).forEach { dao.save(it) }
        sets.sortedByDescending { it.files.drop(1).sumOf { f -> f.entry.size } }
    }

    /** Photos that look alike. Slow the first time; fingerprints are kept after that. */
    suspend fun alike(index: Index, onProgress: (Int, Int) -> Unit): List<DupeSet> = coroutineScope {
        val photos = candidates(index).filter { Type.of(it) == Type.PHOTO }
        val known = dao.all().associateBy { it.path }
        val gate = Semaphore(4)
        val done = java.util.concurrent.atomic.AtomicInteger()
        val prints = ArrayList<Pair<FileEntry, Print>>()
        for (chunk in photos.chunked(200)) {
            val batch = chunk.map { file ->
                async(Dispatchers.Default) {
                    val old = known[file.path]?.takeIf { it.size == file.size && it.time == file.time }
                    val print = if (old?.looked == true) old
                    else gate.withPermit { look(file, old ?: Print(file.path, file.size, file.time)) }
                    onProgress(done.incrementAndGet(), photos.size)
                    Triple(file, print, print !== old)
                }
            }.awaitAll()
            dao.save(batch.filter { it.third }.map { it.second })
            batch.filter { it.second.looks }.mapTo(prints) { it.first to it.second }
        }
        withContext(Dispatchers.Default) { groupAlike(prints) }
    }

    private fun look(file: FileEntry, print: Print): Print {
        val done = print.copy(looked = true)
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0) return done
            val options = BitmapFactory.Options().apply {
                inSampleSize = Integer.highestOneBit((minOf(bounds.outWidth, bounds.outHeight) / 64).coerceAtLeast(1))
            }
            val raw = BitmapFactory.decodeFile(file.path, options) ?: return done
            val degrees = when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                3 -> 180f
                6 -> 90f
                8 -> 270f
                else -> 0f
            }
            val turned = if (degrees == 0f) raw
            else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(degrees) }, true)
            val small = Bitmap.createScaledBitmap(turned, 64, 64, true)
            val pixels = IntArray(64 * 64).also { small.getPixels(it, 0, 64, 0, 0, 64, 64) }
            val hash = PHash.of(pixels)
            done.copy(a = hash.a, b = hash.b, pixels = bounds.outWidth * bounds.outHeight, looks = hash.variance >= 100.0)
        } catch (_: java.io.IOException) {
            done
        } catch (_: OutOfMemoryError) {
            print
        }
    }

    companion object {
        fun candidates(index: Index) = index.files.filter {
            it.size > 10_000 && Type.of(it) != Type.OTHER && "/Android/data/" !in it.path && "/Android/obb/" !in it.path && "/." !in it.path
        }

        fun groupAlike(prints: List<Pair<FileEntry, Print>>): List<DupeSet> {
            val left = ArrayList(prints.sortedBy { it.first.path })
            val sets = ArrayList<DupeSet>()
            val taken = BooleanArray(left.size)
            for (i in left.indices) {
                if (taken[i]) continue
                val one = left[i].second
                var worst = 1.0
                val group = arrayListOf(left[i])
                for (j in i + 1 until left.size) {
                    if (taken[j]) continue
                    val like = PHash.similarity(one, left[j].second)
                    if (like >= SIMILAR) {
                        taken[j] = true
                        group += left[j]
                        worst = minOf(worst, like)
                    }
                }
                if (group.size > 1) sets += DupeSet(
                    group.map { DupePhoto(it.first, it.second.pixels) }.sortedWith(bestFirst),
                    if (worst > CLOSE) Match.CLOSE else Match.SIMILAR,
                )
            }
            return sets.sortedByDescending { s -> s.files.drop(1).sumOf { it.entry.size } }
        }

        private const val CLOSE = 0.95
        private const val SIMILAR = 0.88

        private fun ends(file: FileEntry): String? = try {
            RandomAccessFile(file.path, "r").use { f ->
                val part = ByteArray(minOf(16_384, file.size).toInt())
                val md = MessageDigest.getInstance("SHA-256")
                f.readFully(part); md.update(part)
                f.seek(file.size - part.size); f.readFully(part); md.update(part)
                md.digest().hex()
            }
        } catch (_: java.io.IOException) { null }

        fun sha(file: FileEntry): String? = try {
            File(file.path).inputStream().use { input ->
                val md = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(1 shl 16)
                while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
                md.digest().hex()
            }
        } catch (_: java.io.IOException) { null }

        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    }
}

object PHash {
    class Result(val a: Long, val b: Long, val variance: Double)

    private const val SIZE = 64
    private const val KEEP = 12
    private const val BITS = (KEEP - 1) * (KEEP - 1)
    private val table = Array(SIZE) { i -> DoubleArray(SIZE) { u -> cos((2 * i + 1) / (2.0 * SIZE) * u * Math.PI) } }

    fun of(argb: IntArray): Result {
        val grey = Array(SIZE) { x ->
            DoubleArray(SIZE) { y ->
                val p = argb[y * SIZE + x]
                .213 * (p shr 16 and 255) + .715 * (p shr 8 and 255) + .072 * (p and 255)
            }
        }
        val half = Array(SIZE) { i -> DoubleArray(KEEP) { v -> var s = 0.0; for (j in 0 until SIZE) s += table[j][v] * grey[i][j]; s } }
        val terms = DoubleArray(BITS)
        var n = 0
        for (u in 1 until KEEP) for (v in 1 until KEEP) {
            var s = 0.0
            for (i in 0 until SIZE) s += table[i][u] * half[i][v]
            terms[n++] = s / 4
        }
        val mean = terms.average()
        val words = LongArray(2)
        terms.forEachIndexed { i, t -> if (t > mean) words[i / 64] = words[i / 64] or (1L shl i % 64) }
        return Result(words[0], words[1], terms.sumOf { (it - mean) * (it - mean) } / BITS)
    }

    fun similarity(x: Print, y: Print) = 1 - ((x.a xor y.a).countOneBits() + (x.b xor y.b).countOneBits()) / BITS.toDouble()
}
