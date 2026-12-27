package com.zsk.zcleaner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.remote.FarState
import com.zsk.zcleaner.remote.Spot
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Type
import com.zsk.zcleaner.scan.isNever
import kotlinx.coroutines.launch

private val shownTypes = listOf(Type.PHOTO, Type.VIDEO, Type.AUDIO, Type.DOCUMENT)

/** Type.title is written into the history of What grew, so it cannot change. */
val Type.label get() = if (this == Type.PHOTO) "Images" else title

/** Four doors to all files of one type. Sizes show once [files] are known. */
@Composable
fun TypeTiles(files: Map<Type, List<FileEntry>>?, enabled: Boolean = true, onOpen: (Type) -> Unit) {
    val c = MaterialTheme.colorScheme
    val sizes = remember(files) { files?.let { all -> shownTypes.associateWith { t -> all[t].orEmpty().sumOf { it.size } } } }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        shownTypes.forEach { type ->
            Surface({ onOpen(type) }, Modifier.weight(1f), enabled, RoundedCornerShape(26.dp), c.surfaceContainer) {
                Column(Modifier.heightIn(min = 88.dp).padding(4.dp, 14.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    Icon(type.icon, null, Modifier.size(24.dp), c.primary)
                    Text(type.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    sizes?.let { Text(bytes(it.getValue(type)), color = c.onSurfaceVariant, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
    }
}

/** All files of one type, here or on another device ([from]). Tap picks, hold opens. */
@Composable
private fun TypeFiles(
    type: Type, files: List<FileEntry>, picked: Set<String>, padding: PaddingValues, from: Spot?, enabled: Boolean,
    onPicked: (Set<String>) -> Unit, onOpen: (FileEntry) -> Unit, top: @Composable () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    var big by rememberSaveable { mutableStateOf(false) }
    val shown = remember(files, big) { if (big) files.sortedByDescending { it.size } else files }
    val pictures = type == Type.PHOTO || type == Type.VIDEO
    fun pick(f: FileEntry) { if (enabled) onPicked(if (f.path in picked) picked - f.path else picked + f.path) }
    LazyVerticalGrid(
        if (pictures) GridCells.Adaptive(108.dp) else GridCells.Fixed(1), contentPadding = padding,
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(if (pictures) 6.dp else 3.dp),
    ) {
        item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(bottom = 6.dp), Arrangement.spacedBy(9.dp)) {
                top()
                Text(
                    "${if (files.size == 1) "1 file" else "${"%,d".format(files.size)} files"}, ${bytes(remember(files) { files.sumOf { it.size } })}. Tap to pick, hold to open.",
                    Modifier.padding(horizontal = 8.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { FilterChip(big, { big = !big }, { Text("Largest first") }) }
                    SmallButton("All", enabled = enabled && files.isNotEmpty()) { onPicked(files.mapTo(HashSet()) { it.path }) }
                    SmallButton("None", enabled = enabled && picked.isNotEmpty()) { onPicked(emptySet()) }
                }
            }
        }
        if (pictures) items(shown, key = { it.path }) { f ->
            // A video of another device has no picture, so its name helps more than its size.
            PickThumb(f, f.path in picked, from != null && type == Type.VIDEO, Modifier.animateItem(), { if (enabled) onOpen(f) }, from) { pick(f) }
        } else itemsIndexed(shown, key = { _, f -> f.path }) { i, f ->
            val on = f.path in picked
            Row(
                Modifier.animateItem().fillMaxWidth().clip(rowShape(i == 0, i == shown.lastIndex)).background(c.surfaceContainer)
                    .combinedClickable(enabled, onLongClickLabel = "Open", onLongClick = { onOpen(f) }) { pick(f) }.semantics { selected = on }
                    .heightIn(min = 64.dp).padding(16.dp, 8.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) {
                Icon(type.icon, null, Modifier.size(24.dp), c.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    val folder = f.path.substringBeforeLast('/').removePrefix(SHARED).trim('/').ifEmpty { "Main storage" }
                    Text("${bytes(f.size)}, $folder", color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodySmall)
                }
                Tick(on)
            }
        }
    }
}

/** This phone. */
@Composable
fun TypeScreen(graph: Graph, nav: Nav, settings: Settings, type: Type) {
    val scan = rememberScan(graph)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val files = remember(scan, settings.never) { scan?.types?.get(type).orEmpty().filter { !isNever(settings.never, it.path) } }
    val chosen = remember(files, picked) { files.filter { it.path in picked } }
    Box {
        Page(type.label, nav::back, button = if (files.isEmpty()) null else {
            {
                BigButton(if (chosen.isEmpty()) "Pick files to clean" else "Move ${chosen.size} to bin, ${bytes(chosen.sumOf { it.size })}", enabled = chosen.isNotEmpty()) {
                    val nodes = chosen.map { it.node() }
                    picked = emptySet()
                    scope.launch {
                        val result = graph.session.bin(Kind.LARGE, nodes, type.label)
                        snack.binned(graph, result.gone, result.binned)
                    }
                }
            }
        }) { padding ->
            if (scan == null) Waiting("Reading your files")
            else if (files.isEmpty()) Blank("No ${type.label.lowercase()} here")
            else TypeFiles(type, files, picked, padding, null, true, { picked = it }, { preview(context, it.path) })
        }
        Snack(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 110.dp))
    }
}

/** Another device. */
@Composable
fun FarTypes(spot: Spot, s: FarState, type: Type, back: () -> Unit) {
    val context = LocalContext.current
    var picked by remember { mutableStateOf(emptySet<String>()) }
    // Not again after a failure: that would go round in circles.
    LaunchedEffect(Unit) { if (s.types == null) spot.loadTypes() }
    val files = s.types?.get(type).orEmpty()
    val chosen = remember(files, picked) { files.filter { it.path in picked } }
    val free = s.busy == null
    Page(type.label, back, button = when {
        !free && s.types != null -> ({ BigButton("Stop") { spot.stop() } })
        free && s.types == null -> ({ BigButton("Try again") { spot.loadTypes() } })
        chosen.isEmpty() -> null
        else -> ({
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val c = MaterialTheme.colorScheme
                BigButton("To its bin", Modifier.weight(1f), color = c.secondaryContainer, ink = c.onSecondaryContainer) { spot.bin(chosen); picked = emptySet() }
                BigButton("Copy ${chosen.size} here", Modifier.weight(1f)) { spot.copyHere(chosen); picked = emptySet() }
            }
        })
    }) { padding ->
        when {
            s.types == null && !free -> Waiting("Reading its files")
            files.isEmpty() -> Column(Modifier.padding(padding), Arrangement.spacedBy(9.dp)) { Doing(s); if (s.types != null) InfoRow("No ${type.label.lowercase()} on this device", null, type.icon) }
            else -> TypeFiles(type, files, picked, padding, spot, free, { picked = it }, { f -> spot.open(f) { preview(context, it) } }) { Doing(s) }
        }
    }
}
