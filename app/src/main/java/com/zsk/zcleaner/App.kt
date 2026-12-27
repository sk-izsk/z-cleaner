package com.zsk.zcleaner

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.room.Room
import com.zsk.zcleaner.access.Access
import com.zsk.zcleaner.access.Apps
import com.zsk.zcleaner.clean.Bin
import com.zsk.zcleaner.clean.Cleaner
import com.zsk.zcleaner.clean.Db
import com.zsk.zcleaner.widget.keepWatch
import com.zsk.zcleaner.widget.refreshWidgets
import com.zsk.zcleaner.remote.Remote
import com.zsk.zcleaner.scan.Duplicates
import com.zsk.zcleaner.scan.Scanner
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class App : Application() {
    lateinit var graph: Graph

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
    }
}

val Context.graph get() = (applicationContext as App).graph

/** Everything, wired by hand. */
class Graph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val store = Store(app)
    val settings = store.settings.stateIn(scope, SharingStarted.Eagerly, null)
    val access = Access(app, this)
    val apps = Apps(app, access)

    /** Debug builds only: a folder that stands in for shared storage, so tests never see real files. It outlives a restart. */
    var sandbox: File? = if (BuildConfig.DEBUG) File(app.filesDir, "sandbox").takeIf { it.exists() }?.let { File(it.readText()) } else null
        set(folder) {
            File(app.filesDir, "sandbox").run { if (folder == null) delete() else writeText(folder.path) }
            field = folder
        }

    private val db = Room.databaseBuilder(app, Db::class.java, "z.db").build()
    val watch = Watch(this, db.watch())
    val bin = Bin(app, db.bin(), access, { watch.log("Bin emptied", it) }) { roots().map { it.path } }
    val duplicates = Duplicates(db.prints())
    val scanner = Scanner(app, this)
    val cleaner = Cleaner(this)
    val session = Session(this)
    val remote = Remote(this)

    /** Done once ADB or root, if there, has answered. */
    val ready = scope.launch { if (store.settings.first().root) access.askRoot() else access.settle() }

    init {
        scope.launch { bin.deleteExpired() }
        scope.launch { keepWatch(app) }
        scope.launch { access.level.drop(1).collect { refreshWidgets(app) } }
    }

    fun roots(): List<File> {
        sandbox?.let { return listOf(it) }
        val main = Environment.getExternalStorageDirectory()
        if (Build.VERSION.SDK_INT < 30) return listOf(main)
        val cards = app.getSystemService(StorageManager::class.java).storageVolumes
            .filter { it.state == Environment.MEDIA_MOUNTED }.mapNotNull { it.directory }
        return (listOf(main) + cards).distinct()
    }

    /** Writable shared storage, the one permission every scan needs. */
    val hasFiles
        get() = if (sandbox?.canWrite() == true) true
        else if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else app.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
}
