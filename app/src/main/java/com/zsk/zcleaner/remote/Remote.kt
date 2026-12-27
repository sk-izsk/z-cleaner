package com.zsk.zcleaner.remote

import android.graphics.Bitmap
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Type
import com.zsk.zcleaner.scan.byType
import com.zsk.zcleaner.ui.smallPicture
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import android.media.MediaScannerConnection
import android.os.Environment
import android.view.Surface
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.clean.CleanResult
import com.zsk.zcleaner.scan.Group
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.defaultPicks
import com.zsk.zcleaner.ui.appLabel
import com.zsk.zcleaner.ui.bytes
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A phone or TV someone connected to before. */
data class Device(val host: String, val port: Int, val service: String?, val name: String) {
    val id get() = service ?: host

    fun write() = listOf(host, port, service.orEmpty(), name).joinToString("|")

    companion object {
        fun parse(text: String): Device? {
            val p = text.split('|', limit = 4)
            return Device(p[0], p.getOrNull(1)?.toIntOrNull() ?: return null, p.getOrNull(2)?.ifEmpty { null }, p.getOrNull(3) ?: return null)
        }

        /** A typed address stops working when wireless debugging restarts with a new port. Its announced [found] name does not. */
        fun named(saved: Set<String>, found: Found): Set<String> {
            val all = saved.mapNotNull(::parse)
            val typed = all.find { it.service == null && it.port != 5555 && it.host == found.host }
            if (found.service == null || typed == null) return saved
            val known = all.any { it.service == found.service }
            return saved - typed.write() + (if (known) emptySet() else setOf(typed.copy(port = found.port, service = found.service).write()))
        }
    }
}

data class FarState(
    val name: String,
    val on: Boolean = false,
    /** What it is doing now. */
    val busy: String? = null,
    val problem: String? = null,
    val needsCode: Boolean = false,
    val facts: Facts? = null,
    val apps: FarApps? = null,
    val groups: List<Group>? = null,
    val picked: Set<String> = emptySet(),
    val result: CleanResult? = null,
    val bin: Long = 0,
    val message: String? = null,
    /** The open folder there, what is in it, and what is ticked. */
    val path: String? = null,
    val files: List<Entry> = emptyList(),
    val marks: Set<String> = emptySet(),
    /** A single file that was just copied here, to open. */
    val saved: String? = null,
    /** Its pictures, videos, audio and documents. Null until asked for, and again when they may have changed. */
    val types: Map<Type, List<FileEntry>>? = null,
)

/** Left free on either side, since a full device misbehaves. */
private const val SPARE = 100_000_000L

/** One device: its connection, and what was found there. Lives as long as the app, so leaving the screen stops nothing. */
class Spot(private val graph: Graph, first: Device) {
    var device = first
        private set
    private val _state = MutableStateFlow(FarState(name = first.name))
    val state: StateFlow<FarState> = _state
    private val gate = Mutex()
    private var link: Link? = null
    private var far: Far? = null
    private var job: Job? = null

    fun change(step: (FarState) -> FarState) = _state.update(step)

    /** One thing at a time on each device. A lost connection ends up as a message, never as a crash. */
    private fun work(title: String, block: suspend (Far) -> Unit) {
        if (state.value.busy != null) return
        change { it.copy(busy = title, problem = null, message = null, saved = null) }
        job = graph.scope.launch(Dispatchers.IO) {
            try {
                gate.withLock { block(far ?: throw IOException("not connected")) }
            } catch (e: Refused) {
                change { it.copy(problem = e.message) }
            } catch (e: IOException) {
                val lost = link?.open != true
                if (lost) drop()
                change { it.copy(on = !lost, problem = if (lost) "The connection was lost. Is the device still on?" else "The device did not answer that. Try again.") }
            } finally {
                change { it.copy(busy = null) }
            }
        }
    }

    private fun drop() {
        link?.close()
        link = null
        far = null
    }

    fun connect() {
        if (state.value.busy != null || state.value.on) return
        change { FarState(device.name, busy = "Connecting. If it asks, choose Allow on the other device.") }
        job = graph.scope.launch(Dispatchers.IO) {
            try {
                gate.withLock {
                    graph.remote.key()
                    device.service?.let { name -> graph.remote.finder.again(name)?.let { device = device.copy(host = it.host, port = it.port) } }
                    when (val joined = Link.join(device.host, device.port)) {
                        is Joined.Ok -> {
                            link = joined.link
                            far = Far(joined.link)
                            val facts = far!!.facts()
                            // A name someone typed stays. Only an address makes way.
                            if (device.name == device.host || Link.isNear(device.name)) device = device.copy(name = facts.name)
                            graph.remote.save(device)
                            val bin = far!!.binSize()
                            change { it.copy(name = device.name, on = true, facts = facts, bin = bin) }
                        }
                        Joined.NeedsCode -> change { it.copy(needsCode = true) }
                        Joined.NotAllowed -> change { it.copy(problem = "The other device did not allow it. Connect again and choose Allow there.") }
                        Joined.Unreachable -> change { it.copy(problem = "Cannot reach it. Check that it is on, in the same Wi-Fi, and has debugging turned on.") }
                    }
                }
            } catch (_: IOException) {
                drop()
                change { it.copy(on = false, problem = "The connection was lost. Try again.") }
            } finally {
                change { it.copy(busy = null) }
            }
        }
    }

    fun pair(code: String, port: Int?) {
        if (state.value.busy != null) return
        change { it.copy(busy = "Pairing", problem = null) }
        graph.scope.launch(Dispatchers.IO) {
            var wrong: String? = "Could not pair."
            try {
                graph.remote.key()
                val at = port ?: graph.remote.finder.pairingPort(device.host)
                wrong = if (at == null) "No pairing box found. Open it on the other device, or type the port it shows after the address." else Link.pair(device.host, at, code)
            } finally {
                change { it.copy(busy = null, problem = wrong, needsCode = wrong != null) }
            }
            if (wrong == null) connect()
        }
    }

    private suspend fun show(path: String) {
        val files = link!!.list(path)
        change { it.copy(path = path, files = files, marks = emptySet()) }
    }

    fun browse(path: String) = work("Opening") { show(path) }

    private fun progress(verb: String, all: Long): (Long) -> Unit {
        var done = 0L
        var last = -1
        return { n ->
            done += n
            val now = if (all > 0) (done * 100 / all).toInt().coerceAtMost(100) else 100
            if (now != last) { last = now; change { it.copy(busy = "$verb, $now% of ${bytes(all)}") } }
        }
    }

    /** Copies what is ticked into Download/z-helm on this phone. The device keeps its own. */
    fun copyHere() = work("Looking inside") { _ -> copy(state.value.files.filter { it.path in state.value.marks }) }

    fun copyHere(files: List<FileEntry>) = work("Getting ready") { _ -> copy(files.map { Entry(it.path, it.name, false, it.size, it.time) }) }

    private suspend fun copy(picked: List<Entry>) {
        val link = link!!
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "z-helm/${plainName(device.name)}")
        // Links inside folders are left out, since they can lead in circles.
        val all = ArrayList<Pair<Entry, File>>()
        suspend fun add(entry: Entry, to: File) {
            if (entry.folder) link.list(entry.path).filter { !it.link }.forEach { add(it, File(to, plainName(it.name))) } else all += entry to to
        }
        picked.forEach { add(it, File(base, freeName(plainName(it.name)) { n -> File(base, n).exists() })) }
        if (all.isEmpty()) throw Refused("Nothing in there to copy, or Android keeps it closed.")
        if (!base.isDirectory && !base.mkdirs()) throw Refused("This phone did not let z-helm save there. Allow file access first.")
        val size = all.sumOf { it.first.size }
        if (size > base.usableSpace - SPARE) throw Refused("Not enough space here for ${bytes(size)}.")
        val step = progress("Copying here", size)
        var closed = 0
        for ((entry, to) in all) {
            to.parentFile!!.mkdirs()
            val part = File(to.path + ".part")
            try {
                link.pull(entry.path, part, step)
                if (!part.renameTo(to)) throw Refused("This phone could not save ${entry.name}.")
                to.setLastModified(entry.time)
            } catch (e: IOException) {
                if (e is Refused || !link.open) throw e
                closed++
            } finally {
                part.delete()
            }
        }
        MediaScannerConnection.scanFile(graph.app, all.map { it.second.path }.toTypedArray(), null, null)
        val n = all.size - closed
        change {
            it.copy(
                marks = emptySet(), saved = all.singleOrNull()?.second?.path?.takeIf { n == 1 },
                message = "${count(n)} copied to Download/z-helm/${base.name}" + if (closed > 0) ". ${count(closed)} could not be read" else "",
            )
        }
    }

    fun loadTypes() = work("Reading its files") { far -> types(far) }

    private suspend fun types(far: Far) { val all = byType(far.files()); change { it.copy(types = all) } }

    /** Moves files to the bin on that device. */
    fun bin(files: List<FileEntry>) = work("Moving to its bin") { far ->
        val picked = files.mapTo(HashSet()) { it.path }
        val result = far.clean(listOf(Group(Kind.LARGE, files.map { it.node() })), picked, emptySet(), System.currentTimeMillis())
        val bin = far.binSize()
        change {
            it.copy(
                bin = bin, types = it.types?.mapValues { (_, all) -> all.filter { f -> f.path !in result.gone } },
                message = "${count(result.gone.size)} moved to its bin, ${bytes(result.binned)}. " + result.notes.joinToString(" ").ifEmpty { "Put back or empty it on the page of this device" },
            )
        }
    }

    /** Brings a file here for a moment, only to look at it. */
    fun open(file: FileEntry, onReady: (String) -> Unit) = work("Opening") { _ ->
        val folder = File(graph.app.cacheDir, "open").apply { deleteRecursively(); mkdirs() }
        if (file.size > folder.usableSpace - SPARE) throw Refused("Not enough space here for ${bytes(file.size)}.")
        val to = File(folder, plainName(file.name))
        try {
            link!!.pull(file.path, to, progress("Opening", file.size))
        } catch (e: IOException) {
            to.delete()
            throw if (link?.open == true) Refused("That file could not be read there.") else e
        }
        withContext(Dispatchers.Main) { onReady(to.path) }
    }

    private val looking = Mutex()

    /**
     * A small picture of a photo there, or null. One at a time, so that scrolling does not flood an old TV.
     * shortcut: the whole photo travels, and videos show only their name; make small pictures on the device when that is too slow.
     */
    suspend fun picture(file: FileEntry): Bitmap? {
        if (Type.of(file) != Type.PHOTO || file.size > 20_000_000) return null
        return looking.withLock {
            val link = link ?: return null
            // Not cut off when its tile scrolls away: half a message would confuse the connection.
            withContext(NonCancellable + Dispatchers.IO) {
                val here = File.createTempFile("far", ".${file.ext}", graph.app.cacheDir)
                try {
                    link.pull(file.path, here) {}
                    smallPicture(FileEntry(here.path, file.size, file.time), 256)
                } catch (_: IOException) {
                    null
                } finally {
                    here.delete()
                }
            }
        }
    }

    /** Copies files of this phone into the open folder there. */
    fun send(paths: Collection<String>) = work("Getting ready") { far ->
        val link = link!!
        val folder = state.value.path!!
        val files = paths.map(::File).filter { it.isFile }
        val size = files.sumOf { it.length() }
        val free = far.facts().free
        if (size > free - SPARE) throw Refused("Not enough space there for ${bytes(size)}. It has ${bytes(free)} left.")
        val taken = link.list(folder).mapTo(HashSet()) { it.name }
        val step = progress("Sending", size)
        val part = "$folder/.zcleaner-part".replace("//", "/")
        var ok = false
        try {
            for (file in files) {
                val name = freeName(file.name) { it in taken }
                try {
                    link.push(file, part, step)
                } catch (e: IOException) {
                    throw if (link.open) Refused("That folder does not take files. Try one in shared storage, such as Download.") else e
                }
                if (!far.name(part, "$folder/$name".replace("//", "/"))) throw Refused("${file.name} could not be saved there.")
                taken += name
            }
            ok = true
        } finally {
            // Half a file is of no use, and it would take up space there.
            if (!ok && link.open) link.quietly { far.drop(part) }
        }
        show(folder)
        val facts = far.facts()
        change { it.copy(facts = facts, types = null, message = "${count(files.size)} sent") }
    }

    /** Installs apps of this phone there, one after the other. */
    fun install(paths: Collection<String>) = work("Getting ready") { far ->
        val files = paths.map(::File).filter { it.isFile }
        val size = files.sumOf { it.length() }
        val free = far.facts().free
        if (size > free - SPARE) throw Refused("Not enough space there for ${bytes(size)}. It has ${bytes(free)} left.")
        val step = progress("Installing", size)
        var data = false
        for (file in files) try {
            if (link!!.install(file, step)) data = true
        } catch (e: Refused) {
            throw if (files.size > 1) Refused("${file.name}: ${e.message}") else e
        }
        apps(far)
        val facts = far.facts()
        change {
            it.copy(facts = facts, message = "${if (files.size == 1) files[0].nameWithoutExtension else "${files.size} apps"} installed" + if (data) ". Its game data (obb) was not copied" else "")
        }
    }

    private fun count(n: Int) = "$n ${if (n == 1) "file" else "files"}"

    /** The device goes away while it answers, so a lost connection is what should happen here. */
    fun power(off: Boolean) = work(if (off) "Turning off" else "Restarting") { far ->
        val tv = state.value.facts?.tv == true
        try { if (off) far.turnOff(tv) else far.restart() } catch (_: IOException) { }
        if (off && tv) return@work change { it.copy(message = "Turned off. The power button of the remote control turns it on again") }
        drop()
        change { FarState(device.name, message = if (off) "Turned off. Use its power button to turn it on" else "Restarting. Connect again in a minute") }
    }

    fun screenshot() = work("Taking a screenshot") { _ ->
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "z-helm/${plainName(device.name)}")
        if (!base.isDirectory && !base.mkdirs()) throw Refused("This phone did not let z-helm save there. Allow file access first.")
        val to = File(base, freeName("Screenshot ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}.png") { File(base, it).exists() })
        link!!.save("exec:screencap -p", to)
        if (to.length() < 100) { to.delete(); throw Refused("The device did not give a picture.") }
        MediaScannerConnection.scanFile(graph.app, arrayOf(to.path), null, null)
        change { it.copy(saved = to.path, message = "Saved in Download/z-helm/${base.name}") }
    }

    /** Full means someone presses faster than the TV answers. Those presses are dropped, so it never runs on by itself. */
    private val keys = Channel<String>(6)
    fun press(key: String) { keys.trySend(key) }

    /** Shows its screen on [surface] until cancelled. False when it cannot. */
    suspend fun live(surface: Surface, onPicture: () -> Unit): Boolean = try {
        link?.live(surface, onPicture)
        true
    } catch (_: IOException) {
        false
    }

    /** Runs while the remote control is open. */
    suspend fun remoteControl() {
        change { it.copy(message = null, saved = null, problem = null) }
        while (keys.tryReceive().isSuccess) Unit
        val link = link ?: return
        val far = far ?: return
        fun heard(ok: Boolean) { if (!ok) change { it.copy(problem = "The TV did not take that.") } else if (state.value.problem != null) change { it.copy(problem = null) } }
        try {
            try {
                link.helper(graph.app.assets.open("tv/keys.dex").use { it.readBytes() }, keys, ::heard)
            } catch (e: IOException) {
                if (!link.open) throw e
                for (key in keys) heard(far.press(key))
            }
        } catch (_: IOException) {
            drop()
            change { it.copy(on = false, problem = "The connection was lost. Is the device still on?") }
        }
    }

    fun stop() { job?.cancel() }

    fun rename(name: String) {
        device = device.copy(name = name.trim())
        change { it.copy(name = device.name) }
        graph.scope.launch { graph.remote.save(device) }
    }

    /** Also stops whatever still runs there. */
    fun disconnect() {
        job?.cancel()
        drop()
        change { FarState(device.name) }
    }

    private suspend fun apps(far: Far) = far.apps({ graph.app.appLabel(it) }, graph.remote.notes).also { all -> change { it.copy(apps = all) } }

    fun scan() = work("Asking for its apps") { far ->
        val apps = apps(far)
        val groups = far.scan(apps, graph.scanner.rules, graph.scanner.clutter, System.currentTimeMillis()) { step -> change { it.copy(busy = step) } }
        change { it.copy(groups = groups, picked = defaultPicks(groups.filter { g -> g.nodes.isNotEmpty() }), result = null) }
    }

    fun clean() = work("Cleaning") { far ->
        val now = state.value
        // Asked again: an app may have been installed since the scan.
        val known = apps(far).known
        val result = far.clean(now.groups.orEmpty(), now.picked, known, System.currentTimeMillis()) { kind: Kind -> change { it.copy(busy = "Cleaning ${kind.title.lowercase()}") } }
        val facts = far.facts()
        val bin = far.binSize()
        change { it.copy(groups = null, types = null, picked = emptySet(), result = result, facts = facts, bin = bin) }
    }

    fun loadApps() = work("Asking for its apps") { apps(it) }

    fun closeIdle() = work("Closing idle apps") { far ->
        val back = far.closeIdle()
        val facts = far.facts()
        change { it.copy(facts = facts, message = if (back > 0) "${bytes(back)} of memory back" else "Nothing was idle") }
    }

    fun restore() = work("Putting files back") { far ->
        val n = far.restore()
        val bin = far.binSize()
        change { it.copy(bin = bin, groups = null, types = null, result = null, message = "$n ${if (n == 1) "file" else "files"} put back") }
    }

    fun emptyBin() = work("Emptying the bin") { far ->
        far.emptyBin()
        val facts = far.facts()
        val bin = far.binSize()
        change { it.copy(bin = bin, facts = facts, message = "Bin emptied") }
    }

    fun onApp(title: String, step: suspend (Far) -> Boolean) = work(title) { far ->
        val ok = step(far)
        apps(far)
        change { it.copy(message = if (ok) "Done" else "The device refused that") }
    }
}

/** Every other device, side by side. Nothing here runs until someone opens the screen. */
class Remote(private val graph: Graph) {
    val finder by lazy { Finder(graph.app) }
    private val spots = ConcurrentHashMap<String, Spot>()
    private var ready = false

    /** Package to why others turn it off, from the TV lists. */
    val notes: Map<String, String> by lazy {
        graph.app.assets.open("tv/apps.txt").bufferedReader().useLines { all ->
            all.filter { !it.startsWith("#") && " # " in it }.associate { it.substringBefore(" # ") to it.substringAfter(" # ") }
        }
    }

    @Synchronized
    fun key() {
        if (!ready) Link.useKey(File(graph.app.filesDir, "adb/key.pem"))
        ready = true
    }

    fun spot(device: Device): Spot = spots.getOrPut(device.id) { Spot(graph, device) }
    fun spot(id: String): Spot? = spots[id]

    suspend fun save(device: Device) = graph.store.update { s ->
        s.copy(devices = s.devices.filterTo(HashSet()) { Device.parse(it)?.id != device.id } + device.write())
    }

    /** Only while it is not in use, because this changes its id. */
    suspend fun named(found: Found) {
        val now = spots[found.host]?.state?.value
        if (found.service == null || now != null && (now.on || now.busy != null)) return
        graph.store.update { it.copy(devices = Device.named(it.devices, found)) }
    }

    suspend fun forget(id: String) {
        spots.remove(id)?.disconnect()
        graph.store.update { s -> s.copy(devices = s.devices.filterTo(HashSet()) { Device.parse(it)?.id != id }) }
    }
}
