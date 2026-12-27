package com.zsk.zcleaner.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
import android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
import android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Phase
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.scan.Group
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.SHARED_ALL
import com.zsk.zcleaner.scan.Scan
import com.zsk.zcleaner.scan.stuck
import com.zsk.zcleaner.access.AutoTap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val scanKinds = listOf(Kind.CACHES, Kind.LEFTOVERS, Kind.APKS, Kind.LOGS, Kind.CHATS, Kind.DUPLICATES)

fun askFiles(context: Context) {
    if (Build.VERSION.SDK_INT < 30) return
    val own = Intent(ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(own) }.onFailure { context.startActivity(Intent(ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
}

@Composable
fun rememberAskFiles(graph: Graph): () -> Unit {
    val context = LocalContext.current
    val old = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { graph.access.refresh() }
    return {
        if (Build.VERSION.SDK_INT >= 30) askFiles(context)
        else old.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }
}

/** Screens that read files can be opened from outside too, before access was given or after it was taken away. */
@Composable
fun NeedsFiles(graph: Graph, nav: Nav, title: String, visits: Int, content: @Composable () -> Unit) {
    val allow = rememberAskFiles(graph)
    if (remember(visits) { graph.hasFiles }) content()
    else Page(title, nav::back) { Blank("Allow file access first", "z-helm sends nothing to the internet. What it reads stays on your phone.", "Allow", allow) }
}

fun askUsage(context: Context) {
    runCatching { context.startActivity(Intent(ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
        .onFailure { context.startActivity(Intent(ACTION_USAGE_ACCESS_SETTINGS)) }
}

/** Cleans, asking Android first when its shared-cache prompt is part of the choice. */
@Composable
fun rememberClean(graph: Graph, only: Kind? = null): () -> Unit {
    val scope = rememberCoroutineScope()
    var before by remember { mutableLongStateOf(0) }
    val prompt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { answer ->
        scope.launch {
            val freed = if (answer.resultCode != Activity.RESULT_OK) 0 else withContext(Dispatchers.IO) {
                delay(1_500)
                (before - graph.apps.sharedCaches()).coerceAtLeast(0)
            }
            graph.session.clean(freed, only)
        }
    }
    return {
        if (Build.VERSION.SDK_INT >= 30 && SHARED_ALL in graph.session.picked.value && graph.sandbox == null &&
            graph.settings.value?.never.orEmpty().none { it.startsWith("pkg:") }
        ) scope.launch {
            before = withContext(Dispatchers.IO) { graph.apps.sharedCaches() }
            runCatching { prompt.launch(Intent(StorageManager.ACTION_CLEAR_APP_CACHE)) }.onFailure { graph.session.clean(0, only) }
        } else graph.session.clean(0, only)
    }
}

@Composable
fun HomeScreen(graph: Graph, nav: Nav, settings: Settings, visits: Int) {
    val phase by graph.session.phase.collectAsStateWithLifecycle()
    val tab = nav.tab.intValue
    val home = phase == Phase.Home
    BackHandler(home && tab != 0) { nav.tab.intValue = 0 }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // The tabs stand on the navigation bar, so what is above them must not leave room for it again.
        Box(Modifier.weight(1f).then(if (home) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)) {
            when (if (home) tab else 0) {
                1 -> AppsScreen(graph, nav, visits)
                2 -> StorageScreen(graph, nav)
                3 -> DevicesScreen(graph, nav, settings)
                else -> CleanScreen(graph, nav, settings, phase, visits)
            }
        }
        if (home) Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(WindowInsets.navigationBars.asPaddingValues()).padding(vertical = 8.dp), Arrangement.SpaceEvenly,
        ) {
            listOf("Clean" to Icons.spark, "Apps" to Icons.apps, "Storage" to Icons.storage, "Devices" to Icons.tv).forEachIndexed { i, (name, icon) ->
                TabButton(name, icon, i == tab, Modifier.weight(1f)) { nav.tab.intValue = i }
            }
        }
    }
}

@Composable
private fun TabButton(name: String, icon: ImageVector, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val width by animateDpAsState(if (on) 64.dp else 32.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "tab")
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).selectable(on, role = Role.Tab, onClick = onClick).padding(vertical = 6.dp),
        Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
    ) {
        Box(Modifier.width(width.coerceAtLeast(0.dp)).height(32.dp).background(if (on) c.primaryContainer else c.surfaceContainer, RoundedCornerShape(16.dp)), Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), if (on) c.onPrimaryContainer else c.onSurfaceVariant)
        }
        Text(name, color = if (on) c.onSurface else c.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun CleanScreen(graph: Graph, nav: Nav, settings: Settings, phase: Phase, visits: Int) {
    val c = MaterialTheme.colorScheme
    val scan by graph.session.scan.collectAsStateWithLifecycle()
    val picked by graph.session.picked.collectAsStateWithLifecycle()
    val clean = rememberClean(graph)
    val haptics = LocalHapticFeedback.current
    BackHandler(phase != Phase.Home) {
        if (phase is Phase.Scanning || phase is Phase.Cleaning) graph.session.stop() else graph.session.home()
    }
    LaunchedEffect(phase is Phase.Done) { if (phase is Phase.Done) haptics.performHapticFeedback(HapticFeedbackType.Confirm) }

    val activity = LocalActivity.current
    val dark = isDark(settings)
    DisposableEffect(phase is Phase.Done, dark) {
        // The mint result page is bright in every theme, so the clock needs dark ink there.
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (dark && phase is Phase.Done) bars?.isAppearanceLightStatusBars = true
        onDispose { if (dark) bars?.isAppearanceLightStatusBars = false }
    }

    val full = phase is Phase.Scanning || phase is Phase.Cleaning || phase is Phase.Done
    val done = phase is Phase.Done
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        val top = insets.calculateTopPadding()
        val wide = maxWidth > 600.dp && maxWidth > maxHeight
        val bodyTop = top + 72.dp
        val bodyHeight = maxHeight - bodyTop - 16.dp
        val cardHeight = when {
            full -> maxHeight
            wide -> bodyHeight
            phase == Phase.Found -> 200.dp
            else -> (bodyHeight - 472.dp).coerceIn(190.dp, 340.dp)
        }
        val cardWidth = if (full) maxWidth else if (wide) maxWidth / 2 - 24.dp else maxWidth - 32.dp
        val move = MaterialTheme.motionScheme.slowSpatialSpec<Dp>()
        val x by animateDpAsState(if (full) 0.dp else 16.dp, move, label = "x")
        val y by animateDpAsState(if (full) 0.dp else bodyTop, move, label = "y")
        val w by animateDpAsState(cardWidth, move, label = "w")
        val h by animateDpAsState(cardHeight, move, label = "h")
        val corner by animateDpAsState(if (full) 0.dp else 36.dp, move, label = "corner")
        val card by animateColorAsState(if (done) c.tertiary else c.primaryContainer, spring(stiffness = 120f), label = "card")
        val blob by animateColorAsState(if (done) c.onTertiary else c.primary, spring(stiffness = 120f), label = "blob")

        if (!full) Row(Modifier.fillMaxWidth().padding(top = top + 12.dp, start = 24.dp, end = 16.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (phase == Phase.Found) "Found" else "z-helm", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, color = c.onBackground)
            RoundButton(Icons.settings, "Settings") { nav.go(Screen.Settings) }
        }
        Box(Modifier.offset(x, y).size(w.coerceAtLeast(0.dp), h.coerceAtLeast(0.dp)).background(card, RoundedCornerShape(corner.coerceAtLeast(0.dp))))

        val groups = scan?.groups.orEmpty()
        val bumps = when (phase) {
            Phase.Home -> if (groups.isEmpty()) restingBumps else scanKinds.map { k -> bump(groups.firstOrNull { it.kind == k }?.size ?: 0) }
            is Phase.Scanning -> scanKinds.map { bump(phase.sizes[it] ?: 0) }
            Phase.Found -> groups.map { g -> bump(g.size) * (.3f + .7f * if (g.size == 0L) 0f else g.root.pickedSize(picked).toFloat() / g.size) }
            is Phase.Cleaning -> groups.map { g -> if (g.kind < phase.kind) 0f else bump(g.root.pickedSize(picked)) }
            is Phase.Done -> List(6) { 0f }
        }
        // On a wide screen the full page puts the shape on the left half and the words on the right.
        val centerX = if (!full) cardWidth / 2 else if (wide) maxWidth / 4 else maxWidth / 2
        val centerY = if (!full) cardHeight / 2 else maxHeight * if (wide) .5f else .4f
        val side = if (phase == Phase.Found) minOf(190.dp, cardHeight) else if (full && wide) minOf(maxWidth / 2, maxHeight) else minOf(w, if (full) h * .6f else h)
        val blobSize by animateDpAsState(side, move, label = "blob")
        val blobX by animateDpAsState(if (phase == Phase.Found) 100.dp else centerX, move, label = "blobX")
        val blobY by animateDpAsState(centerY, move, label = "blobY")
        Box(Modifier.offset(x + blobX - blobSize / 2, y + blobY - blobSize / 2).size(blobSize.coerceAtLeast(0.dp))) {
            Clutter(bumps, blob, phase is Phase.Scanning || phase is Phase.Cleaning, Modifier.fillMaxSize(), if (phase == Phase.Found) .34f else .32f)
        }

        val area = if (wide) Modifier.offset(maxWidth / 2 + 8.dp, bodyTop).size(maxWidth / 2 - 24.dp, bodyHeight)
        else Modifier.offset(16.dp, bodyTop + cardHeight + 12.dp).size(maxWidth - 32.dp, (maxHeight - bodyTop - cardHeight - 12.dp).coerceAtLeast(0.dp))
        when (phase) {
            Phase.Home -> {
                val disk = remember(visits, phase) { StatFs(Environment.getDataDirectory().path) }
                Column(
                    Modifier.offset(16.dp, bodyTop).size(cardWidth, cardHeight), Arrangement.Center, Alignment.CenterHorizontally,
                ) {
                    Text(bytes(disk.availableBytes), color = c.onPrimary, style = MaterialTheme.typography.displaySmall)
                    Text("free of ${bytes(disk.totalBytes)}", color = c.onPrimary, style = MaterialTheme.typography.titleMedium)
                }
                HomeTools(graph, nav, scan, visits, area)
            }
            is Phase.Scanning -> Busy(
                bytes(phase.sizes.values.sum()), "found so far",
                phase.sizes.keys.lastOrNull()?.let { "Checked ${it.title.lowercase()}" } ?: "Reading ${"%,d".format(phase.files)} files",
                (phase.files.toFloat() / phase.expected.coerceAtLeast(20_000)).coerceAtMost(1f) * .7f + phase.sizes.size * .05f,
                centerX, centerY, wide, insets,
            ) { graph.session.stop() }
            is Phase.Cleaning -> Busy(
                bytes(phase.freed), "back so far", phase.kind.title,
                if (phase.total == 0L) 1f else (phase.freed.toFloat() / phase.total).coerceIn(0f, 1f),
                centerX, centerY, wide, insets,
            ) { graph.session.stop() }
            Phase.Found -> {
                val level by graph.access.level.collectAsStateWithLifecycle()
                val sum = groups.sumOf { it.root.pickedSize(picked) - stuck(it.root, picked, settings.never, level, AutoTap.on) }
                Column(
                    Modifier.offset(204.dp, bodyTop).size((cardWidth - 200.dp).coerceAtLeast(0.dp), cardHeight),
                    Arrangement.Center,
                ) {
                    Text(bytes(sum), color = c.onPrimaryContainer, style = MaterialTheme.typography.headlineLarge)
                    Text("to clean", color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                    Text("of ${bytes(groups.sumOf { it.size })} found", color = c.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
                }
                FoundList(graph, nav, scan, picked, area)
                BigButton(
                    if (sum == 0L && groups.none { it.root.leaves().any { n -> n.key in picked } }) "Pick something to clean" else "Clean ${bytes(sum)}",
                    (if (wide) Modifier.offset(maxWidth / 2 + 8.dp).width(maxWidth / 2 - 24.dp).align(Alignment.BottomStart)
                    else Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp))
                        .padding(bottom = insets.calculateBottomPadding() + 16.dp),
                    enabled = groups.any { it.root.leaves().any { n -> n.key in picked } }, onClick = clean,
                )
            }
            is Phase.Done -> DoneBody(phase, centerX, centerY, wide, insets) { graph.session.home() }
        }
    }
}

@Composable
private fun HomeTools(graph: Graph, nav: Nav, scan: Scan?, visits: Int, modifier: Modifier) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val hasFiles = remember(visits) { graph.hasFiles }
    val hasUsage = remember(visits) { graph.apps.hasUsage }
    val level by graph.access.level.collectAsStateWithLifecycle()
    val memory = remember(visits) { graph.apps.memory() }
    val allow = rememberAskFiles(graph)
    Column(modifier.verticalScroll(rememberScrollState()).padding(bottom = 12.dp), Arrangement.spacedBy(12.dp)) {
        BigButton(if (hasFiles) "Scan" else "Allow file access") { if (graph.hasFiles) graph.session.start() else allow() }
        val tools = listOf(
            Triple("Chats", Icons.chat, scan?.chats?.sumOf { it.size }?.let(::bytes)) to Screen.Chats,
            Triple("Duplicates", Icons.dupe, scan?.group(Kind.DUPLICATES)?.size?.let(::bytes)) to Screen.Duplicates,
            Triple("App caches", Icons.cache, scan?.group(Kind.CACHES)?.size?.let(::bytes)) to Screen.Caches,
            Triple("Memory", Icons.memory, "${memory.percent}%") to Screen.Memory,
            Triple("Swipe to clean", Icons.swipe, null as String?) to Screen.Swipe,
            Triple("Shrink videos", Icons.shrink, null as String?) to Screen.Shrink,
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            tools.chunked(2).forEach { pair ->
                Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(6.dp)) {
                    pair.forEach { (tool, screen) ->
                        Surface({ if (hasFiles || screen == Screen.Memory) nav.go(screen) else allow() }, Modifier.weight(1f).fillMaxHeight(), shape = RoundedCornerShape(26.dp), color = c.surfaceContainer) {
                            Column(Modifier.heightIn(min = 88.dp).padding(16.dp, 14.dp), Arrangement.SpaceBetween) {
                                Icon(tool.second, null, Modifier.size(24.dp), c.primary)
                                Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween, Alignment.Bottom) {
                                    Text(tool.first, Modifier.weight(1f, false), style = MaterialTheme.typography.titleMedium)
                                    tool.third?.let { Text(it, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                                }
                            }
                        }
                    }
                }
            }
        }
        TypeTiles(remember(scan) { scan?.types }) { if (hasFiles) nav.go(Screen.Files(it)) else allow() }
        when {
            !hasFiles -> InfoRow("Why file access", "z-helm sends nothing to the internet. What it reads stays on your phone.", Icons.lock)
            !hasUsage -> InfoRow("See app sizes", "Allow usage access to measure caches", Icons.apps, onClick = { askUsage(context) }) { Icon(Icons.next, null, Modifier.size(20.dp)) }
            else -> InfoRow(
                "Clean deeper",
                when (level.ordinal) { 0 -> "Connect ADB or root"; 1 -> "ADB is connected"; else -> "Root is connected" },
                Icons.plug, onClick = { nav.go(Screen.Access) },
            ) { Icon(Icons.next, null, Modifier.size(20.dp)) }
        }
    }
}

/** Where the words of a full page stand: under the shape, or beside it. */
private fun BoxWithConstraintsScope.words(wide: Boolean, insets: PaddingValues) = Modifier
    .align(if (wide) Alignment.CenterEnd else Alignment.BottomCenter).widthIn(max = if (wide) maxWidth / 2 else 560.dp).padding(insets).padding(32.dp, 24.dp)

@Composable
private fun Busy(amount: String, unit: String, line: String, progress: Float, x: Dp, y: Dp, wide: Boolean, insets: PaddingValues, onStop: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shown by animateFloatAsState(progress, spring(stiffness = 80f), label = "progress")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(Modifier.offset(x - 140.dp, y - 60.dp).size(280.dp, 120.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text(amount, color = c.onPrimary, style = MaterialTheme.typography.displaySmall)
            Text(unit, color = c.onPrimary, style = MaterialTheme.typography.titleMedium)
        }
        Column(words(wide, insets), Arrangement.spacedBy(20.dp)) {
            Text(line, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = c.onPrimaryContainer, style = MaterialTheme.typography.titleLarge)
            LinearWavyProgressIndicator({ shown.coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = c.primary, trackColor = c.onPrimaryContainer.copy(alpha = .25f))
            BigButton("Stop", color = c.background, ink = c.onBackground, onClick = onStop)
        }
    }
}

@Composable
private fun FoundList(graph: Graph, nav: Nav, scan: Scan?, picked: Set<String>, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val groups = scan?.groups.orEmpty()
    LazyColumn(modifier, contentPadding = PaddingValues(bottom = 130.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        listOf("Safe to clean" to groups.filter { it.kind.safe }, "Your files, check first" to groups.filter { !it.kind.safe }).forEach { (label, rows) ->
            val shown = rows.filter { it.nodes.isNotEmpty() }
            if (shown.isEmpty()) return@forEach
            item(label) { Label(label) }
            shown.forEachIndexed { i, group ->
                item(group.kind) {
                    val state = group.root.state(picked)
                    val part = group.root.pickedSize(picked)
                    Row(
                        Modifier.fillMaxWidth().clip(rowShape(i == 0, i == shown.lastIndex)).background(c.surfaceContainer).height(IntrinsicSize.Min).heightIn(min = 62.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.fillMaxHeight().triStateToggleable(state.toggleable(), role = Role.Checkbox) { graph.session.toggle(group.root) }
                                .semantics { contentDescription = "Clean ${group.kind.title}" }.padding(start = 16.dp, end = 10.dp), Alignment.Center,
                        ) { Tick(state, 40.dp, group.kind.icon) }
                        Row(
                            Modifier.weight(1f).fillMaxHeight().clickable(onClickLabel = "Choose what to clean") { nav.go(Screen.Choose(group.kind)) }.padding(end = 10.dp, top = 8.dp, bottom = 8.dp),
                            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(group.kind.title, style = MaterialTheme.typography.titleMedium)
                                Text(note(group, scan!!), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(bytes(if (state == null) part else group.size), style = MaterialTheme.typography.titleMedium)
                                if (state == null) Text("of ${bytes(group.size)}", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(Icons.next, null, Modifier.size(18.dp), c.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (groups.all { it.nodes.isEmpty() }) item("none") { Text("Nothing to clean. Your phone is tidy.", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium) }
        if (scan != null && scan.locked > 0) item("locked") {
            Spacer(Modifier.height(12.dp))
            InfoRow("${bytes(scan.locked)} more inside apps", "Needs ADB, root or auto-tap", Icons.lock, onClick = { nav.go(Screen.Access) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
        }
    }
}

private fun note(group: Group, scan: Scan): String {
    val n = group.nodes.size
    return when (group.kind) {
        Kind.CACHES -> if (group.nodes.any { it.key == SHARED_ALL }) "All apps, Android asks first" else if (n == 1) "1 app" else "$n apps"
        Kind.LEFTOVERS -> if (n == 1) "1 folder" else "$n folders"
        Kind.APKS -> "$n ${if (n == 1) "file" else "files"}, go to the bin"
        Kind.LOGS -> group.root.leaves().count().let { if (it == 1) "1 item" else "$it items" }
        Kind.CHATS -> "Older than 6 months"
        else -> "${scan.copies.sumOf { it.files.size - 1 }} copies"
    }
}

@Composable
private fun DoneBody(phase: Phase.Done, x: Dp, y: Dp, wide: Boolean, insets: PaddingValues, onDone: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val r = phase.result
    val pop = remember { androidx.compose.animation.core.Animatable(.4f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, spring(.4f, 300f)) }
    val free = remember { StatFs(Environment.getDataDirectory().path).availableBytes }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Icon(Icons.check, null, Modifier.offset(x - 48.dp, y - 48.dp).size(96.dp).scale(pop.value), c.tertiary)
        Column(words(wide, insets).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
            Text(
                if (r.freed > 0) "${bytes(r.freed)} back" else if (r.binned > 0) "In the bin" else "Nothing removed",
                Modifier.semantics { liveRegion = LiveRegionMode.Assertive }, color = c.onTertiary, style = MaterialTheme.typography.displayMedium,
            )
            Text("You now have ${bytes(free)} free.", color = c.onTertiary, style = MaterialTheme.typography.titleMedium)
            if (r.binned > 0) Text("${bytes(r.binned)} went to the bin. That space comes back when you empty it.", color = c.onTertiary, style = MaterialTheme.typography.bodyLarge)
            r.notes.forEach { Text(it, color = c.onTertiary, style = MaterialTheme.typography.bodyLarge) }
            BigButton("Done", Modifier.padding(top = 10.dp), color = c.onTertiary, ink = c.tertiary, onClick = onDone)
        }
    }
}

@Composable
fun ChooseScreen(graph: Graph, nav: Nav, kind: Kind) {
    val scan by graph.session.scan.collectAsStateWithLifecycle()
    val picked by graph.session.picked.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val now = scan
    if (kind == Kind.LARGE) return LargeScreen(graph, nav, now)
    val group = now?.group(kind)
    Page(kind.title, nav::back, button = { BigButton("Use this choice", onClick = nav::back) }) { padding ->
        if (group == null || group.nodes.isEmpty()) Blank("Nothing here", "This kind of clutter is clean.")
        else PickList(
            group.root, picked, padding, graph.session::toggle, { graph.session.set(group.root, it) },
        ) { scope.launch { graph.session.neverClean(it) } }
    }
}
