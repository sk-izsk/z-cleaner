package com.zsk.zcleaner.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.scan.ChatApp
import com.zsk.zcleaner.scan.canWatch
import com.zsk.zcleaner.scan.folders
import com.zsk.zcleaner.scan.likelyFolders
import kotlinx.coroutines.launch

/** Folders of changed or unknown apps, which then count as a chat app of their own. */
@Composable
fun FoldersScreen(graph: Graph, nav: Nav, settings: Settings) {
    val c = MaterialTheme.colorScheme
    val scan = rememberScan(graph)
    // Null shows the list, "" the top of the storage.
    var at by rememberSaveable { mutableStateOf<String?>(null) }
    fun watch(folder: String, on: Boolean) { graph.scope.launch { graph.session.watch(folder, on) } }
    val up = { at = at?.takeIf { it.isNotEmpty() }?.substringBeforeLast('/', "") }
    BackHandler(at != null) { up() }

    val here = at
    if (here != null) return Page(here.substringAfterLast('/').ifEmpty { "Pick a folder" }, up, button = {
        val known = here in settings.folders
        BigButton(if (known) "Already watched" else "Watch this folder", enabled = !known && canWatch(here)) {
            watch(here, true)
            at = null
        }
    }) { padding ->
        val index = scan?.index ?: return@Page Waiting("Reading your folders")
        val inside = remember(index, here) { folders(index, here) }
        if (inside.isEmpty()) return@Page Blank("No folders in here", "You can watch this one.")
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            itemsIndexed(inside, { _, f -> f.first }) { i, (folder, size) ->
                InfoRow(folder.substringAfterLast('/'), bytes(size), Icons.folder, i == 0, i == inside.lastIndex, { at = folder }) {
                    Icon(if (folder in settings.folders) Icons.check else Icons.next, if (folder in settings.folders) "Watched" else null, Modifier.size(18.dp))
                }
            }
        }
    }
    Page("Watched folders", nav::back, button = { BigButton("Pick a folder") { at = "" } }) { padding ->
        val index = scan?.index ?: return@Page Waiting("Reading your folders")
        val watched = settings.folders.sorted()
        val likely = remember(index, settings.folders) { likelyFolders(index).filter { it.first !in settings.folders } }
        LazyColumn(contentPadding = padding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            item("note") {
                Text(
                    "For modded or unknown apps that use their own folder. A watched folder shows up in Chats and in scans, with the same filters and rules. Message backups are never touched.",
                    Modifier.padding(8.dp, 0.dp, 8.dp, 12.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (watched.isNotEmpty()) item("mine") { Label("Watched") }
            itemsIndexed(watched, { _, f -> f }) { i, folder ->
                val size = remember(scan) { scan.chats.find { it.app.name == folder }?.size ?: 0 }
                InfoRow(ChatApp.own(folder).title, "$folder, ${bytes(size)}", Icons.folder, i == 0, i == watched.lastIndex, { nav.go(Screen.Chats) }) {
                    SmallButton("Stop") { watch(folder, false) }
                }
            }
            if (likely.isNotEmpty()) item("likely") { Label("Found on your phone") }
            itemsIndexed(likely, { _, f -> "+${f.first}" }) { i, (folder, size) ->
                InfoRow(ChatApp.own(folder).title, "$folder, ${bytes(size)}", Icons.folder, i == 0, i == likely.lastIndex) {
                    SmallButton("Watch") { watch(folder, true) }
                }
            }
        }
    }
}
