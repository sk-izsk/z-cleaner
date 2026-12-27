package com.zsk.zcleaner.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.access.Level
import com.zsk.zcleaner.remote.Spot
import com.zsk.zcleaner.scan.ChatApp
import com.zsk.zcleaner.scan.ChatFile
import com.zsk.zcleaner.scan.ChatMedia
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Type
import com.zsk.zcleaner.scan.isNever
import com.zsk.zcleaner.scan.likelyFolders
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun Snack(state: SnackbarHostState, modifier: Modifier) = SnackbarHost(state, modifier) { Snackbar(it, shape = RoundedCornerShape(20.dp)) }

/** Says where the files went and offers the way back. */
suspend fun SnackbarHostState.binned(graph: Graph, gone: Set<String>, size: Long) {
    if (gone.isEmpty()) {
        showSnackbar("Nothing moved. The files changed or are protected.")
        return
    }
    if (showSnackbar("${bytes(size)} in the bin for 30 days", "Undo") == SnackbarResult.ActionPerformed) {
        graph.bin.items.first().filter { it.path in gone }.distinctBy { it.path }.forEach { graph.bin.restore(it) }
        graph.session.start(quiet = true)
    }
}

@Composable
fun ChatsScreen(graph: Graph, nav: Nav, settings: Settings) {
    val scan = rememberScan(graph)
    val level by graph.access.level.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    var appName by rememberSaveable { mutableStateOf<String?>(null) }
    var type by rememberSaveable { mutableStateOf<Type?>(null) }
    var old by rememberSaveable { mutableStateOf(false) }
    var big by rememberSaveable { mutableStateOf(false) }
    var sent by rememberSaveable { mutableStateOf(false) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val chats = remember(scan, settings.never) {
        val found = scan?.chats.orEmpty()
        val installed = scan?.apps.orEmpty().mapTo(HashSet()) { it.pkg }
        // Installed apps with nothing to show are listed too, so it is clear they were looked at.
        val empty = scan?.index?.apps.orEmpty().filter { app -> found.none { it.app == app } && (app.own || app.pkgs.any { it in installed }) }
        (found + empty.map { ChatMedia(it, emptyList()) }).filter { "chat:${it.app.name}" !in settings.never && it.app.pkgs.none { p -> "pkg:$p" in settings.never } }
    }
    val likely = remember(scan) { scan?.let { likelyFolders(it.index) }.orEmpty() }
    val chat = chats.find { it.app.name == appName }
    val files = remember(chats, chat) { chat?.files ?: chats.flatMap { it.files }.sortedByDescending { it.entry.size } }
    val now = remember { System.currentTimeMillis() }
    val shown = remember(files, type, old, big, sent, settings.never) {
        files.filter {
            (type == null || it.type == type) && (!old || it.entry.time < now - 182 * 86_400_000L) &&
                (!big || it.entry.size > 10_000_000) && (!sent || it.sent) && !isNever(settings.never, it.entry.path)
        }
    }
    val chosen = remember(shown, picked) { shown.filter { it.entry.path in picked } }
    Box {
        Page("Chat media", nav::back, action = { RoundButton(Icons.folder, "Watched folders") { nav.go(Screen.Folders) }; SmallButton("Rules") { nav.go(Screen.Rules) } }, button = if (files.isEmpty()) null else {
            {
                val size = chosen.sumOf { it.entry.size }
                BigButton(if (chosen.isEmpty()) "Pick files to clean" else "Move ${chosen.size} to bin, ${bytes(size)}", enabled = chosen.isNotEmpty()) {
                    val nodes = chosen.map { it.entry.node() }
                    picked = emptySet()
                    scope.launch {
                        val result = graph.session.bin(Kind.CHATS, nodes)
                        snack.binned(graph, result.gone, result.binned)
                    }
                }
            }
        }) { padding ->
            if (scan == null) return@Page Waiting("Looking through your chats")
            if (chats.isEmpty()) return@Page Blank(
                "No chat media found", if (level == Level.NORMAL) "Some chat apps keep files where only ADB or root can look." else null,
                "Clean deeper",
            ) { nav.go(Screen.Access) }
            LazyVerticalGrid(
                GridCells.Adaptive(108.dp), contentPadding = padding,
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(10.dp)) {
                        if (chats.size > 1) FlowRow(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
                            fun show(name: String?) { appName = name; type = null; sent = false; picked = emptySet() }
                            FilterChip(chat == null, { show(null) }, { Text("All ${bytes(chats.sumOf { it.size })}") })
                            chats.forEach { FilterChip(it == chat, { show(it.app.name) }, { Text(if (it.files.isEmpty()) it.app.title else "${it.app.title} ${bytes(it.size)}") }) }
                        }
                        if (likely.isNotEmpty()) InfoRow(
                            if (likely.size == 1) "Watch ${ChatApp.own(likely[0].first).title} too?" else "${likely.size} more chat folders found",
                            "${bytes(likely.sumOf { it.second })} in folders of apps z-helm does not know", Icons.folder, onClick = { nav.go(Screen.Folders) },
                        ) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                        if (files.isEmpty()) {
                            InfoRow(
                                if (chat == null) "No saved chat files found" else "No saved ${chat.app.title} files found",
                                if (chat?.app?.own == true) "Message backups in this folder are left out on purpose." else if (level == Level.NORMAL) "Some chat apps keep files where only ADB or root can look." else "Chats kept inside the app are not listed. Its cache can be cleared in App caches.",
                                Icons.plug,
                            )
                            return@Column
                        }
                        Column(Modifier.fillMaxWidth().background(c.primaryContainer, RoundedCornerShape(32.dp)).padding(20.dp), Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(bytes(files.sumOf { it.entry.size }), color = c.onPrimaryContainer, style = MaterialTheme.typography.displaySmall)
                                Text("in ${chat?.app?.title ?: "all chat apps"}", Modifier.padding(bottom = 6.dp), color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                            }
                            TypeBar(files, type) { type = if (type == it) null else it }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            FilterChip(old, { old = !old }, { Text("Over 6 months") })
                            FilterChip(big, { big = !big }, { Text("Over 10 MB") })
                            if (files.any { it.sent }) FilterChip(sent, { sent = !sent }, { Text("Sent by you") })
                        }
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                            Text(if (shown.size == 1) "1 file" else "${shown.size} files", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleSmall)
                            SmallButton("All", enabled = shown.isNotEmpty()) { picked = shown.mapTo(HashSet()) { it.entry.path } }
                            SmallButton("None", enabled = picked.isNotEmpty()) { picked = emptySet() }
                        }
                    }
                }
                items(shown, key = { it.entry.path }) { file ->
                    val on = file.entry.path in picked
                    PickThumb(file.entry, on, file.type == Type.DOCUMENT, Modifier.animateItem(), { preview(context, file.entry.path) }) {
                        picked = if (on) picked - file.entry.path else picked + file.entry.path
                    }
                }
            }
        }
        Snack(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 110.dp))
    }
}

@Composable
private fun TypeBar(files: List<ChatFile>, picked: Type?, onPick: (Type) -> Unit) {
    val c = MaterialTheme.colorScheme
    val sizes = remember(files) { files.groupBy { it.type }.mapValues { (_, l) -> l.sumOf { it.entry.size } }.toList().sortedByDescending { it.second } }
    val total = sizes.sumOf { it.second }.coerceAtLeast(1)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        sizes.forEach { (type, size) ->
            val on = picked == null || picked == type
            Box(
                Modifier.weight((size.toFloat() / total).coerceAtLeast(.14f)).height(48.dp).clip(RoundedCornerShape(14.dp))
                    .background(if (on) c.primary else c.onPrimaryContainer.copy(alpha = .18f))
                    .combinedClickable { onPick(type) }.semantics { contentDescription = "${type.title}, ${bytes(size)}"; selected = picked == type },
                Alignment.Center,
            ) { Icon(type.icon, null, Modifier.size(20.dp), if (on) c.onPrimary else c.onPrimaryContainer) }
        }
    }
    val line = picked?.let { p -> "${p.title}, ${bytes(sizes.firstOrNull { it.first == p }?.second ?: 0)}" }
        ?: sizes.joinToString("   ") { "${it.first.title} ${bytes(it.second)}" }
    Text(line, color = c.onPrimaryContainer, style = MaterialTheme.typography.bodyMedium)
}

@Composable
fun PickThumb(file: FileEntry, on: Boolean, named: Boolean, modifier: Modifier, onPreview: () -> Unit, from: Spot? = null, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val scale by animateFloatAsState(if (on) .88f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "thumb")
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(20.dp)).background(if (on) c.primary else c.surfaceContainer)
            .combinedClickable(onLongClick = onPreview, onLongClickLabel = "Preview", onClick = onClick)
            .semantics { selected = on; contentDescription = "${file.name}, ${bytes(file.size)}" },
    ) {
        Box(Modifier.fillMaxSize().scale(scale).clip(RoundedCornerShape(16.dp))) {
            Thumb(file, Modifier.fillMaxSize(), from = from)
            Text(
                if (named) file.name else bytes(file.size),
                Modifier.align(Alignment.BottomStart).padding(6.dp).background(c.background.copy(alpha = .8f), RoundedCornerShape(8.dp)).padding(6.dp, 2.dp).heightIn(max = 32.dp),
                color = c.onBackground, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
            )
        }
        if (on) Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) { Tick(true, 26.dp) }
    }
}
