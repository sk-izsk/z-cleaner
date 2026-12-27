package com.zsk.zcleaner.clean

import android.content.Context
import android.media.MediaScannerConnection
import androidx.room.AutoMigration
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import com.zsk.zcleaner.Cleaned
import com.zsk.zcleaner.Kept
import com.zsk.zcleaner.Measured
import com.zsk.zcleaner.WatchDao
import com.zsk.zcleaner.access.Access
import com.zsk.zcleaner.scan.BIN_DIR
import com.zsk.zcleaner.scan.Print
import com.zsk.zcleaner.scan.PrintDao
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

const val BIN_DAYS = 30

@Entity
data class Binned(
    @PrimaryKey val binPath: String,
    val path: String,
    val size: Long,
    val removedAt: Long,
)

@Dao
interface BinDao {
    @Query("SELECT * FROM Binned ORDER BY removedAt DESC, path") fun watch(): Flow<List<Binned>>
    @Query("SELECT * FROM Binned WHERE removedAt < :before") suspend fun older(before: Long): List<Binned>
    @Insert suspend fun add(item: Binned)
    @Query("DELETE FROM Binned WHERE binPath = :binPath") suspend fun forget(binPath: String)
}

@Database(
    entities = [Binned::class, Print::class, Measured::class, Cleaned::class, Kept::class], version = 2,
    autoMigrations = [AutoMigration(1, 2)],
)
abstract class Db : RoomDatabase() {
    abstract fun bin(): BinDao
    abstract fun prints(): PrintDao
    abstract fun watch(): WatchDao
}

class Bin(private val context: Context, private val dao: BinDao, private val access: Access, private val onFreed: suspend (Long) -> Unit, private val roots: () -> List<String>) {
    val items = dao.watch()

    suspend fun move(path: String, size: Long): Boolean = withContext(Dispatchers.IO) {
        val root = roots().first { path.startsWith("$it/") }
        val dir = File(root, BIN_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) return@withContext false
        runCatching { File(dir, ".nomedia").createNewFile() }
        val target = File(dir, UUID.randomUUID().toString() + "." + File(path).extension)
        // Recorded first: if the app dies halfway, the file is still listed and can be put back.
        val item = Binned(target.path, path, size, System.currentTimeMillis())
        dao.add(item)
        val moved = moveFile(path, target.path)
        if (moved) refresh(path) else dao.forget(item.binPath)
        moved
    }

    /** Never overwrites: a file that has taken the old place since then keeps it. */
    suspend fun restore(item: Binned): Boolean = withContext(Dispatchers.IO) {
        var target = File(item.path)
        var n = 1
        while (target.exists())
            target = File(target.parentFile, "${File(item.path).nameWithoutExtension} (${n++}).${target.extension}")
        target.parentFile?.mkdirs()
        val moved = moveFile(item.binPath, target.path)
        if (moved) {
            dao.forget(item.binPath)
            refresh(target.path)
        }
        moved
    }

    suspend fun delete(items: List<Binned>): Long = withContext(Dispatchers.IO) {
        items.sumOf { item ->
            val file = File(item.binPath)
            val inBin = file.parentFile?.name == BIN_DIR && file.parentFile?.parent in roots()
            val deleted = inBin && file.delete()
            if (deleted || inBin && !file.exists()) dao.forget(item.binPath)
            if (deleted) item.size else 0L
        }.also { onFreed(it) }
    }

    suspend fun deleteExpired() = delete(dao.older(System.currentTimeMillis() - BIN_DAYS * 86_400_000L))

    private suspend fun moveFile(from: String, to: String): Boolean {
        if (File(from).renameTo(File(to))) return true
        return access.elevated && access.run("mv", "-n", access.map(from), access.map(to)).ok && File(to).exists()
    }

    private fun refresh(path: String) = MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
}
