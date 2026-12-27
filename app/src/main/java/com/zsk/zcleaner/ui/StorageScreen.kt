package com.zsk.zcleaner.ui

import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.clean.BIN_DAYS
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Node
import com.zsk.zcleaner.scan.Scan
import kotlinx.coroutines.launch

@Composable
fun StorageScreen(graph: Graph, nav: Nav) {
    val c = MaterialTheme.colorScheme
    val scan = rememberScan(graph)
    val bin by graph.bin.items.collectAsStateWithLifecycle(emptyList())
    val disk = remember(scan) { StatFs(Environment.getDataDirectory().path) }
    val used = disk.totalBytes - disk.availableBytes
    Box(Modifier.fillMaxWidth(), Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).padding(top = WindowInsets.systemBars.asPaddingValues().calculateTopPadding())) {
            Text("Storage", Modifier.padding(24.dp, 20.dp, 16.dp, 18.dp), style = MaterialTheme.typography.headlineSmall, color = c.onBackground)
            if (scan == null) return@Column if (graph.hasFiles) Waiting("Reading your storage") else Blank("Allow file access first", "Open the Clean tab to do that.")
            val parts = remember(scan) {
                val list = scan.breakdown + ("Apps" to scan.apps.sumOf { it.size })
                (list + ("System and other" to (used - list.sumOf { it.second }).coerceAtLeast(0))).filter { it.second > 0 }.sortedByDescending { it.second }
            }
            val shades = listOf(1f, .78f, .6f, .46f, .34f, .25f, .18f, .14f)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), Arrangement.spacedBy(12.dp)) {
                Column(Modifier.fillMaxWidth().background(c.primaryContainer, RoundedCornerShape(36.dp)).padding(20.dp), Arrangement.spacedBy(14.dp)) {
                    Column {
                        Text(bytes(used), color = c.onPrimaryContainer, style = MaterialTheme.typography.displaySmall)
                        Text("used of ${bytes(disk.totalBytes)}", color = c.onPrimaryContainer, style = MaterialTheme.typography.titleMedium)
                    }
                    Row(Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(16.dp)), Arrangement.spacedBy(3.dp)) {
                        parts.forEachIndexed { i, (_, size) ->
                            val share by animateFloatAsState((size.toFloat() / disk.totalBytes).coerceAtLeast(.012f), label = "part")
                            Box(Modifier.weight(share).fillMaxHeight().background(c.primary.copy(alpha = shades[i.coerceAtMost(7)]), RoundedCornerShape(6.dp)))
                        }
                        Box(Modifier.weight((disk.availableBytes.toFloat() / disk.totalBytes).coerceAtLeast(.01f)))
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val change = rememberChange(graph, 7)
                    InfoRow("What grew", if (change == null) "Shows from tomorrow" else "${signed(change.total)} since ${since(change.since)}", Icons.grew, last = false, onClick = { nav.go(Screen.Grew) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                    InfoRow("Large files", "${scan.large.size} over 100 MB, ${bytes(scan.large.sumOf { it.size })}", Icons.storage, first = false, last = false, onClick = { nav.go(Screen.Choose(Kind.LARGE)) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                    InfoRow("Bin", if (bin.isEmpty()) "Empty" else "${bin.size} files, ${bytes(bin.sumOf { it.size })}", Icons.bin, first = false, last = false, onClick = { nav.go(Screen.Bin) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                    InfoRow("Clean history", "What you got back each month", Icons.clock, first = false, onClick = { nav.go(Screen.History) }) { Icon(Icons.next, null, Modifier.size(18.dp)) }
                }
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    parts.forEachIndexed { i, (name, size) ->
                        InfoRow(name, null, first = i == 0, last = i == parts.lastIndex) {
                            Text(bytes(size), style = MaterialTheme.typography.titleSmall)
                            Box(Modifier.size(14.dp).background(c.primary.copy(alpha = shades[i.coerceAtMost(7)]), RoundedCornerShape(5.dp)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LargeScreen(graph: Graph, nav: Nav, scan: Scan?) {
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val settings by graph.settings.collectAsStateWithLifecycle()
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val root = remember(scan, settings?.never) {
        Node("LARGE", "Large files", children = scan?.large.orEmpty().mapNotNull { it.without(settings?.never.orEmpty()) })
    }
    Box {
        Page("Large files", nav::back, button = if (root.children.isEmpty()) null else {
            {
                val chosen = root.children.filter { it.key in picked }
                BigButton(if (chosen.isEmpty()) "Pick files to clean" else "Move ${chosen.size} to bin, ${bytes(chosen.sumOf { it.size })}", enabled = chosen.isNotEmpty()) {
                    picked = emptySet()
                    scope.launch {
                        val result = graph.session.bin(Kind.LARGE, chosen)
                        snack.binned(graph, result.gone, result.binned)
                    }
                }
            }
        }) { padding ->
            if (root.children.isEmpty()) Blank("No large files", "Nothing here is over 100 MB.")
            else PickList(root, picked, padding, { picked = it.toggle(picked) }, { picked = root.set(picked, it) }) { scope.launch { graph.session.neverClean(it) } }
        }
        Snack(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 110.dp))
    }
}

@Composable
fun BinScreen(graph: Graph, nav: Nav) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val items by graph.bin.items.collectAsStateWithLifecycle(null)
    var asking by remember { mutableStateOf(false) }
    val list = items ?: return Page("Bin", nav::back) {}
    val total = list.sumOf { it.size }
    Box {
        Page("Bin", nav::back, button = if (list.isEmpty()) null else ({ BigButton("Empty bin, ${bytes(total)}") { asking = true } })) { padding ->
            if (list.isEmpty()) return@Page Blank("The bin is empty", "Photos, chat media and other files you clean wait here for $BIN_DAYS days.")
            LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                item("note") { Text("Files here still take up space. They are deleted after $BIN_DAYS days.", Modifier.padding(8.dp, 0.dp, 8.dp, 12.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
                itemsIndexed(list, { _, b -> b.binPath }) { i, item ->
                    Row(
                        Modifier.animateItem().fillMaxWidth().clip(rowShape(i == 0, i == list.lastIndex)).background(c.surfaceContainer)
                            .clickable(onClickLabel = "Preview") { preview(context, item.binPath) }.padding(12.dp, 8.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        Thumb(FileEntry(item.binPath, item.size, item.removedAt), Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)))
                        Column(Modifier.weight(1f)) {
                            Text(item.path.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.titleSmall)
                            val left = (BIN_DAYS - (System.currentTimeMillis() - item.removedAt) / 86_400_000).coerceAtLeast(0)
                            Text("${bytes(item.size)}, $left days left", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        RoundButton(Icons.undo, "Put back ${item.path.substringAfterLast('/')}") {
                            scope.launch {
                                val back = graph.bin.restore(item)
                                if (back) graph.session.start(quiet = true)
                                snack.showSnackbar(if (back) "Put back" else "Could not put it back. It is still in the bin.")
                            }
                        }
                    }
                }
            }
        }
        Snack(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 110.dp))
    }
    if (asking) AlertDialog(
        { asking = false },
        confirmButton = {
            TextButton({
                asking = false
                scope.launch { val freed = graph.bin.delete(list); snack.showSnackbar("${bytes(freed)} back") }
            }) { Text("Delete for good") }
        },
        dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
        title = { Text("Delete ${list.size} ${if (list.size == 1) "file" else "files"}?") },
        text = { Text("This frees ${bytes(total)} and cannot be undone.") },
    )
}
