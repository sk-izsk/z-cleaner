package com.zsk.zcleaner.ui

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.remote.Entry
import com.zsk.zcleaner.remote.FarState
import com.zsk.zcleaner.remote.Spot
import com.zsk.zcleaner.remote.here
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val SHARED = "/storage/emulated/0"

/** One folder, looking the same whichever device it is on. [folders]: whole folders can be ticked too. */
@Composable
private fun Folder(
    path: String, files: List<Entry>?, marks: Set<String>, padding: PaddingValues, enabled: Boolean, folders: Boolean,
    places: List<Pair<String, String>>, onOpen: (String) -> Unit, onMark: (Entry) -> Unit, top: @Composable () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        item("top") {
            Column(Modifier.padding(bottom = 9.dp), Arrangement.spacedBy(9.dp)) {
                if (places.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    // The deepest place that holds the open folder.
                    val now = places.filter { (_, at) -> (path.trimEnd('/') + "/").startsWith(at.trimEnd('/') + "/") }.maxByOrNull { it.second.length }
                    places.forEach { FilterChip(it == now, { onOpen(it.second) }, { Text(it.first) }, enabled = enabled) }
                }
                Text(path.replaceFirst(SHARED, "Shared storage").removePrefix("/").ifEmpty { "Whole system" }.replace("/", " / "), Modifier.padding(horizontal = 4.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                top()
            }
        }
        if (files?.isEmpty() == true) item("none") { InfoRow("Nothing to see here", "The folder is empty, or Android keeps it closed.", Icons.folder) }
        itemsIndexed(files.orEmpty(), { _, f -> f.path }) { i, f ->
            Row(
                Modifier.animateItem().fillMaxWidth().clip(rowShape(i == 0, i == files!!.lastIndex)).background(c.surfaceContainer)
                    .clickable(enabled) { if (f.folder) onOpen(f.path) else onMark(f) }.heightIn(min = 64.dp).padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) {
                Icon(if (f.folder) Icons.folder else fileIcon(f), null, Modifier.size(24.dp), if (f.folder) c.primary else c.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    val day = if (f.time > 0) DateUtils.getRelativeTimeSpanString(f.time).toString() else null
                    Text(listOfNotNull(if (f.folder) null else bytes(f.size), day).joinToString(", "), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (!f.folder || folders) Row(
                    Modifier.clip(CircleShape).triStateToggleable((f.path in marks).toggleable(), enabled) { onMark(f) }.padding(9.dp).semantics { contentDescription = "Pick ${f.name}" },
                ) { Tick(f.path in marks) }
                else Icon(Icons.next, null, Modifier.padding(9.dp).size(18.dp))
            }
        }
    }
}

private fun fileIcon(f: Entry) = when (f.name.substringAfterLast('.').lowercase()) {
    "jpg", "jpeg", "png", "webp", "gif", "heic", "dng" -> Icons.photo
    "mp4", "mkv", "avi", "mov", "webm", "ts", "3gp" -> Icons.video
    "mp3", "m4a", "ogg", "opus", "flac", "wav", "aac" -> Icons.audio
    "apk", "apks", "xapk", "zip", "rar", "7z" -> Icons.box
    else -> Icons.log
}

private fun up(path: String) = path.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }

@Composable
fun FarFolders(graph: Graph, visits: Int, spot: Spot, s: FarState, back: () -> Unit) {
    var sending by rememberSaveable { mutableStateOf(false) }
    if (sending) return PickHere(graph, visits, "Send to ${s.name}", "Send", { true }, { sending = false }) { sending = false; spot.send(it) }
    val path = s.path!!
    val free = s.busy == null
    // Up through the folders, and out from where people start.
    val leave = { if (path == SHARED || path == "/") back() else if (free) spot.browse(up(path)) }
    BackHandler(onBack = leave)
    val size = s.files.filter { it.path in s.marks }.sumOf { it.size }
    Page("Files", leave, button = {
        when {
            !free -> BigButton("Stop") { spot.stop() }
            s.marks.isEmpty() -> BigButton("Send files here") { sending = true }
            else -> BigButton("Copy ${s.marks.size} to this phone" + if (size > 0) ", ${bytes(size)}" else "") { spot.copyHere() }
        }
    }) { padding ->
        Folder(
            path, s.files, s.marks, padding, free, folders = true,
            listOf("Shared storage" to SHARED, "Cards and USB" to "/storage", "Whole system" to "/"),
            spot::browse, { f -> spot.change { it.copy(marks = if (f.path in it.marks) it.marks - f.path else it.marks + f.path) } },
        ) { Doing(s) }
    }
}

/** Files of this phone, picked in the app itself. */
@Composable
fun PickHere(graph: Graph, visits: Int, title: String, verb: String, wanted: (Entry) -> Boolean, back: () -> Unit, onSend: (Set<String>) -> Unit) {
    if (!remember(visits) { graph.hasFiles }) {
        BackHandler(onBack = back)
        return Page(title, back) { Blank("Allow file access first", "Then you can pick files of this phone here.", "Allow", rememberAskFiles(graph)) }
    }
    val roots = remember { graph.roots().map { it.path } }
    var path by rememberSaveable { mutableStateOf(roots.firstOrNull() ?: SHARED) }
    var files by remember { mutableStateOf<List<Entry>?>(null) }
    // Path to size, kept while walking through folders.
    var marks by remember { mutableStateOf(emptyMap<String, Long>()) }
    LaunchedEffect(path) { files = null; files = withContext(Dispatchers.IO) { here(path).filter { it.folder || wanted(it) } } }
    val leave = { if (path in roots || path == "/") back() else path = up(path) }
    BackHandler(onBack = leave)
    Page(title, leave, button = {
        BigButton(if (marks.isEmpty()) "Pick files" else "$verb ${marks.size}, ${bytes(marks.values.sum())}", enabled = marks.isNotEmpty()) { onSend(marks.keys) }
    }) { padding ->
        Folder(
            path, files, marks.keys, padding, true, folders = false,
            roots.mapIndexed { i, r -> (if (i == 0) "This phone" else "Card") to r }, { path = it },
            { f -> marks = if (f.path in marks) marks - f.path else marks + (f.path to f.size) },
        )
    }
}
