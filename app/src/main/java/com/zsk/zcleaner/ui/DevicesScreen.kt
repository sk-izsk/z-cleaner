package com.zsk.zcleaner.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.remote.Device
import com.zsk.zcleaner.remote.FarApp
import com.zsk.zcleaner.remote.FarState
import com.zsk.zcleaner.remote.Found
import com.zsk.zcleaner.remote.Link
import com.zsk.zcleaner.remote.Spot
import com.zsk.zcleaner.remote.isApp
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.Type
import com.zsk.zcleaner.scan.binned
import kotlinx.coroutines.launch

internal const val NEAR = "android.permission.ACCESS_LOCAL_NETWORK"

/** Phones and TVs in the same network. Each one that is connected stays connected while others are used. */
@Composable
fun DevicesScreen(graph: Graph, nav: Nav, settings: Settings) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var allowed by remember { mutableStateOf(Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(NEAR) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(RequestPermission()) { allowed = it }
    if (!allowed) return Page("Devices", null) {
        Blank("Your other phones and TVs", "z-helm needs to see devices on your Wi-Fi. It connects only to the ones you choose, and never to the internet.", "Allow") { ask.launch(NEAR) }
    }
    val found = remember { mutableStateMapOf<String, Found>() }
    LaunchedEffect(Unit) {
        graph.remote.finder.look().collect {
            found[it.host] = found[it.host]?.takeIf { old -> old.service != null } ?: it
            graph.remote.named(it)
        }
    }
    val names = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(Unit) { graph.remote.finder.names().collect { (host, name) -> names[host] = name } }
    var typing by rememberSaveable { mutableStateOf(false) }
    val saved = remember(settings.devices) { settings.devices.mapNotNull(Device::parse).sortedBy { it.name } }
    val fresh = found.values.filter { f -> saved.none { it.id == (f.service ?: f.host) || it.host == f.host } }.sortedBy { it.host }
    fun open(device: Device) {
        graph.remote.spot(device).connect()
        nav.go(Screen.Far(device.id))
    }
    Page("Devices", null, button = { BigButton("Type an address") { typing = true } }) { padding ->
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (saved.isNotEmpty()) item("saved") { Label("Yours") }
            itemsIndexed(saved, { _, d -> d.id }) { i, device ->
                val state by graph.remote.spot(device).state.collectAsStateWithLifecycle()
                val facts = state.facts
                InfoRow(
                    state.name, state.busy ?: if (state.on && facts != null) "Connected, ${bytes(facts.free)} free of ${bytes(facts.total)}" else "Not connected",
                    if (facts?.tv ?: (device.service == null)) Icons.tv else Icons.phone, i == 0, i == saved.lastIndex, { open(device) },
                ) { Icon(Icons.next, null, Modifier.size(18.dp)) }
            }
            item("near") { Label("Found on your Wi-Fi") }
            itemsIndexed(fresh, { _, f -> "+${f.host}" }) { i, f ->
                InfoRow(
                    names[f.host] ?: f.host, listOfNotNull(f.host.takeIf { it in names }, if (f.service != null) "Wireless debugging is on" else "Network debugging is on").joinToString(", "), if (f.service != null) Icons.phone else Icons.tv,
                    i == 0, i == fresh.lastIndex, { open(Device(f.host, f.port, f.service, names[f.host] ?: f.host)) },
                ) { Icon(Icons.next, null, Modifier.size(18.dp)) }
            }
            if (fresh.isEmpty()) item("none") { InfoRow("Still looking", "Turn on debugging on the other device, as below.") }
            item("how") {
                Column(Modifier.padding(top = 9.dp), Arrangement.spacedBy(3.dp)) {
                    Label("Get the other device ready")
                    InfoRow("On a TV", "Settings, System, About: press OK on the build number 7 times. Then in Developer options turn on USB debugging, and Network debugging if it is there.", Icons.tv, last = false)
                    InfoRow("On a phone", "Settings, About phone: tap the build number 7 times. Then in Developer options turn on Wireless debugging.", Icons.phone, first = false)
                    Text("Turn debugging off there when you are done. Someone else on your Wi-Fi could ask to connect too.", Modifier.padding(8.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    if (typing) {
        var text by rememberSaveable { mutableStateOf("") }
        val host = text.trim().substringBefore(':')
        val port = if (':' in text) text.trim().substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } else 5555
        AlertDialog(
            { typing = false },
            confirmButton = { TextButton({ typing = false; open(saved.find { it.host == host }?.copy(port = port!!) ?: Device(host, port!!, found[host]?.service?.takeIf { port != 5555 }, host)) }, enabled = Link.isNear(host) && port != null) { Text("Connect") } },
            dismissButton = { TextButton({ typing = false }) { Text("Cancel") } },
            title = { Text("Address of the device") },
            text = {
                OutlinedTextField(
                    text, { text = it }, singleLine = true, label = { Text("For example 192.168.1.20:5555") },
                    supportingText = { Text("Only addresses in your own network or VPN") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            },
        )
    }
}

private enum class View { MAIN, FOUND, APPS, FILES, TYPE, INSTALL, REMOTE }

@Composable
fun FarScreen(graph: Graph, nav: Nav, id: String, visits: Int) {
    // Android may have ended the app meanwhile, and connections do not outlive it.
    val spot = remember(id) { graph.remote.spot(id) } ?: return LaunchedEffect(Unit) { nav.back() }
    val s by spot.state.collectAsStateWithLifecycle()
    var view by rememberSaveable { mutableStateOf(View.MAIN) }
    var type by rememberSaveable { mutableStateOf(Type.PHOTO) }
    BackHandler(view != View.MAIN) { view = View.MAIN }
    val groups = s.groups
    val apps = s.apps
    when {
        view == View.REMOTE && s.on -> RemoteControl(spot, s) { view = View.MAIN }
        view == View.INSTALL && s.on -> PickHere(graph, visits, "Install on ${s.name}", "Install", { isApp(it.name) }, { view = View.MAIN }) { view = View.MAIN; spot.install(it) }
        view == View.FILES && s.on && s.path != null -> FarFolders(graph, visits, spot, s) { view = View.MAIN }
        view == View.TYPE && s.on -> FarTypes(spot, s, type) { view = View.MAIN }
        view == View.FOUND && s.on && groups != null -> FarFiles(spot, s) { view = View.MAIN }
        view == View.APPS && s.on && apps != null -> FarAppList(spot, s) { view = View.MAIN }
        else -> FarMain(graph, nav, spot, s, { type = it; view = View.TYPE }) { view = it }
    }
}

@Composable
fun Doing(s: FarState, onStop: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    s.busy?.let {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.surfaceContainer).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp)) {
            Text(it, style = MaterialTheme.typography.titleMedium)
            LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            onStop?.let { stop -> SmallButton("Stop", onClick = stop) }
        }
    }
    val context = LocalContext.current
    (s.problem ?: s.message)?.let {
        InfoRow(it, null, if (s.problem != null) Icons.plug else Icons.check) { s.saved?.let { path -> SmallButton("Open") { preview(context, path) } } }
        s.saved?.takeIf { path -> path.endsWith(".png") || path.endsWith(".jpg") }?.let { path ->
            Thumb(FileEntry(path, 0, 0), Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(24.dp)), 1024, ContentScale.Fit)
        }
    }
}

@Composable
private fun FarMain(graph: Graph, nav: Nav, spot: Spot, s: FarState, showType: (Type) -> Unit, show: (View) -> Unit) {
    val c = MaterialTheme.colorScheme
    var emptying by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var power by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val free = s.busy == null
    val go: @Composable () -> Unit = {
        when {
            !s.on -> BigButton("Connect", enabled = free) { spot.connect() }
            s.groups != null -> BigButton("See what was found", enabled = free) { show(View.FOUND) }
            else -> BigButton("Scan", enabled = free) { spot.scan() }
        }
    }
    Page(s.name, nav::back, button = if (s.needsCode) null else go) { padding ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(9.dp)) {
            val facts = s.facts
            if (facts != null) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).background(c.primaryContainer).padding(24.dp)) {
                Text(bytes(facts.free), color = c.onPrimaryContainer, style = MaterialTheme.typography.displayMedium)
                Text("free of ${bytes(facts.total)}", color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Android ${facts.android}" + if (facts.memoryTotal > 0) ", ${bytes(facts.memoryUsed)} of ${bytes(facts.memoryTotal)} memory in use" else "",
                    Modifier.padding(top = 12.dp), color = c.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium,
                )
            }
            Doing(s, spot::stop)
            if (s.needsCode) Pairing(spot, free)
            s.result?.let { r ->
                val title = if (r.freed == 0L && r.binned > 0) "${bytes(r.binned)} in its bin" else "${bytes(r.freed)} back" + if (r.binned > 0) ", ${bytes(r.binned)} in its bin" else ""
                InfoRow(title, r.notes.joinToString(" ").ifEmpty { null }, Icons.check)
            }
            if (s.on) TypeTiles(s.types, free, showType)
            if (s.on) Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (s.facts?.tv == true) InfoRow("Remote control", "Arrows, volume, playing and typing", Icons.tv, last = false, onClick = { show(View.REMOTE) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow("Apps", "Force stop, freeze or uninstall, system apps too", Icons.apps, first = s.facts?.tv != true, last = false, onClick = { if (free) { if (s.apps == null) spot.loadApps(); show(View.APPS) } }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow("Install an app", "From an APK or a bundle on this phone", Icons.box, first = false, last = false, onClick = { if (free) show(View.INSTALL) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow("Files", "Look through its folders, copy both ways", Icons.folder, first = false, last = false, onClick = { if (free) { if (s.path == null) spot.browse(SHARED); show(View.FILES) } }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                InfoRow("Screenshot", "Saved on this phone", Icons.camera, first = false, last = false) { SmallButton("Take", enabled = free) { spot.screenshot() } }
                InfoRow("Close idle apps", "Leaves alone what is playing or showing", Icons.memory, first = false, last = false) { SmallButton("Close", enabled = free) { spot.closeIdle() } }
                InfoRow("Power", null, Icons.power, first = false, last = s.bin == 0L) {
                    SmallButton("Restart", enabled = free) { power = false }
                    SmallButton("Turn off", enabled = free) { power = true }
                }
                if (s.bin > 0) InfoRow("Bin, ${bytes(s.bin)}", "Stays on that device until you empty it", Icons.bin, first = false) {
                    SmallButton("Put back", enabled = free) { spot.restore() }
                    SmallButton("Empty", enabled = free) { emptying = true }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallButton("Rename") { naming = true }
                if (s.on) SmallButton("Disconnect") { spot.disconnect() }
                SmallButton("Forget this device") { graph.scope.launch { graph.remote.forget(spot.device.id) }; nav.back() }
            }
        }
    }
    power?.let { off ->
        AlertDialog(
            { power = null },
            confirmButton = { TextButton({ power = null; spot.power(off) }) { Text(if (off) "Turn off" else "Restart") } },
            dismissButton = { TextButton({ power = null }) { Text("Cancel") } },
            title = { Text("${if (off) "Turn off" else "Restart"} ${s.name}?") },
            text = {
                Text(
                    when {
                        !off -> "Whatever runs there stops. It is back in a minute or two, and then you can connect again."
                        s.facts?.tv == true -> "It goes to standby, as with its own remote."
                        else -> "You can only turn it on again with its own power button."
                    },
                )
            },
        )
    }
    if (naming) {
        var name by rememberSaveable { mutableStateOf(s.name) }
        AlertDialog(
            { naming = false },
            confirmButton = { TextButton({ naming = false; spot.rename(name) }, enabled = name.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton({ naming = false }) { Text("Cancel") } },
            title = { Text("Name of this device") },
            text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true, label = { Text("For example Living room TV") }) },
        )
    }
    if (emptying) AlertDialog(
        { emptying = false },
        confirmButton = { TextButton({ emptying = false; spot.emptyBin() }) { Text("Delete for good") } },
        dismissButton = { TextButton({ emptying = false }) { Text("Cancel") } },
        title = { Text("Empty the bin on ${s.name}?") },
        text = { Text("${bytes(s.bin)} will be deleted there and cannot be put back.") },
    )
}

@Composable
private fun Pairing(spot: Spot, free: Boolean) {
    var code by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text("Pair once", style = MaterialTheme.typography.titleLarge)
        Text("On the other device open Developer options, Wireless debugging, Pair device with pairing code. Keep that box open and type its code here.", style = MaterialTheme.typography.bodyMedium)
        val digits = KeyboardOptions(keyboardType = KeyboardType.Number)
        OutlinedTextField(code, { v -> code = v.filter { it.isDigit() }.take(6) }, Modifier.fillMaxWidth(), label = { Text("6-digit code") }, singleLine = true, keyboardOptions = digits)
        OutlinedTextField(port, { v -> port = v.filter { it.isDigit() }.take(5) }, Modifier.fillMaxWidth(), label = { Text("Port in that box, only if asked") }, singleLine = true, keyboardOptions = digits)
        BigButton("Pair", enabled = free && code.length == 6 && (port.isEmpty() || port.toInt() in 1..65535)) { spot.pair(code, port.toIntOrNull()) }
    }
}

@Composable
private fun FarFiles(spot: Spot, s: FarState, back: () -> Unit) {
    val groups = s.groups.orEmpty().filter { it.nodes.isNotEmpty() }
    val root = remember(s.groups) { Node("all", "", children = groups.map { it.root }) }
    var sure by rememberSaveable { mutableStateOf(false) }
    val any = s.picked.isNotEmpty()
    if (groups.isEmpty()) return Page("Found", back) { Blank("Nothing to clean", "This device is tidy.") }
    Page("Found", back, button = { BigButton("Clean ${bytes(root.pickedSize(s.picked))}", enabled = any && s.busy == null) { sure = true } }) { padding ->
        // A file can be large and a copy too, and then both lines show the same tick.
        PickList(root, s.picked, padding, { node -> spot.change { it.copy(picked = node.toggle(it.picked)) } }, { on -> spot.change { it.copy(picked = root.set(it.picked, on)) } }, null)
    }
    if (sure) {
        val own = groups.filter { it.kind.binned }.sumOf { it.root.pickedSize(s.picked) }
        AlertDialog(
            { sure = false },
            confirmButton = { TextButton({ sure = false; back(); spot.clean() }) { Text("Clean") } },
            dismissButton = { TextButton({ sure = false }) { Text("Cancel") } },
            title = { Text("Clean ${s.name}?") },
            text = {
                Text(
                    "Caches, logs and leftovers are deleted on that device." +
                        if (own > 0) " ${bytes(own)} of media, copies and install files go to a bin there. That space is free once you empty it." else "",
                )
            },
        )
    }
}

private enum class Apps { ADDED, SYSTEM, OFTEN, REMOVED }

@Composable
private fun FarAppList(spot: Spot, s: FarState, back: () -> Unit) {
    val c = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableStateOf(Apps.ADDED) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf<Pair<FarApp, Boolean>?>(null) }
    val all = s.apps?.list.orEmpty()
    val some = remember(s.apps) { all.filter { it.note != null && !it.needed && it.info.system } }
    val gone = s.apps?.removed.orEmpty()
    val often = tab == Apps.OFTEN
    val shown = when (tab) {
        Apps.ADDED -> all.filter { !it.info.system }
        Apps.SYSTEM -> all.filter { it.info.system }
        Apps.OFTEN -> some
        Apps.REMOVED -> gone
    }
    Page("Apps", back) { padding ->
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item("top") {
                Column(Modifier.padding(bottom = 9.dp), Arrangement.spacedBy(9.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(tab == Apps.ADDED, { tab = Apps.ADDED }, { Text("Added") })
                        FilterChip(tab == Apps.SYSTEM, { tab = Apps.SYSTEM }, { Text("Preinstalled") })
                        if (s.facts?.tv == true && some.isNotEmpty()) FilterChip(often, { tab = Apps.OFTEN }, { Text("Often turned off, ${some.size}") })
                        if (gone.isNotEmpty() || tab == Apps.REMOVED) FilterChip(tab == Apps.REMOVED, { tab = Apps.REMOVED }, { Text("Uninstalled, ${gone.size}") })
                    }
                    if (often) Text("Other people turned these off on their TVs. Read what each one does first. You can undo it here.", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    Doing(s)
                }
            }
            itemsIndexed(shown, { _, a -> a.info.pkg }) { i, app ->
                val info = app.info
                Column(Modifier.animateItem().clip(rowShape(i == 0, i == shown.lastIndex)).background(c.surfaceContainer)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { open = if (open == info.pkg) null else info.pkg }.heightIn(min = 64.dp).padding(16.dp, 10.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(info.label, style = MaterialTheme.typography.titleMedium)
                            val about = listOfNotNull(if (info.frozen) "Frozen" else null, if (often) app.note else info.pkg.takeIf { it != info.label })
                            if (about.isNotEmpty()) Text(about.joinToString(", "), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        if (info.size > 0) Text(bytes(info.size), style = MaterialTheme.typography.titleSmall)
                    }
                    AnimatedVisibility(open == info.pkg) {
                        FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                            val free = s.busy == null
                            when {
                                info.removed -> SmallButton("Bring back", enabled = free) { spot.onApp("Bringing back ${info.label}") { it.bringBack(app) } }
                                info.frozen -> SmallButton("Unfreeze", enabled = free) { spot.onApp("Unfreezing ${info.label}") { it.freeze(app, false) } }
                                app.needed -> Text("The device needs this one, so it stays on.", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                                else -> {
                                    SmallButton("Force stop", enabled = free) { spot.onApp("Stopping ${info.label}") { it.stop(app) } }
                                    SmallButton("Freeze", enabled = free) { asking = app to false }
                                }
                            }
                            if (!info.removed && !app.needed) SmallButton("Uninstall", enabled = free) { asking = app to true }
                        }
                    }
                }
            }
        }
    }
    asking?.let { (app, remove) ->
        AlertDialog(
            { asking = null },
            confirmButton = {
                TextButton({
                    asking = null
                    if (remove) spot.onApp("Uninstalling ${app.info.label}") { it.uninstall(app) } else spot.onApp("Freezing ${app.info.label}") { it.freeze(app, true) }
                }) { Text(if (remove) "Uninstall" else "Freeze") }
            },
            dismissButton = { TextButton({ asking = null }) { Text("Cancel") } },
            title = { Text("${if (remove) "Uninstall" else "Freeze"} ${app.info.label} on ${s.name}?") },
            text = { Text(when {
                !remove -> "It disappears there until you unfreeze it here. Its data stays."
                app.info.system -> "It came with the device, and other parts may need it. Its data is deleted. You can bring the app back under Uninstalled, but not its data. Freezing keeps the data."
                else -> "The app and its data are deleted there. This cannot be undone."
            }) },
        )
    }
}
