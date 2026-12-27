package com.zsk.zcleaner.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.scan.DupeSet
import com.zsk.zcleaner.scan.Index
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Match
import com.zsk.zcleaner.scan.isNever
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun DuplicatesScreen(graph: Graph, nav: Nav, settings: Settings) {
    val scan = rememberScan(graph)
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val c = MaterialTheme.colorScheme
    var match by rememberSaveable { mutableStateOf(Match.EXACT) }
    var alike by remember { mutableStateOf<List<DupeSet>?>(null) }
    var alikeOf by remember { mutableStateOf<Index?>(null) }
    var progress by remember { mutableStateOf(0 to 0) }
    var skipped by remember { mutableStateOf(emptySet<String>()) }
    var gone by remember { mutableStateOf(emptySet<String>()) }
    var keep by remember { mutableStateOf(emptyMap<String, String>()) }
    var merging by remember { mutableStateOf(false) }
    var askAll by remember { mutableStateOf(false) }

    LaunchedEffect(match, scan?.index) {
        if (match == Match.EXACT || scan == null || alikeOf === scan.index) return@LaunchedEffect
        alike = graph.duplicates.alike(scan.index) { done, all -> progress = done to all }
        alikeOf = scan.index
        gone = emptySet()
    }
    val sets = remember(scan, alike, match, gone, settings.never) {
        val all = if (match == Match.EXACT) scan?.copies else alike?.filter { set ->
            // Groups that are only exact copies already have their own tab.
            set.match == match && scan?.copies.orEmpty().none { exact -> set.files.all { f -> exact.files.any { it.entry.path == f.entry.path } } }
        }
        all?.map { set -> DupeSet(set.files.filter { (match == Match.EXACT || it.entry.path !in gone) && !isNever(settings.never, it.entry.path) }, set.match) }?.filter { it.files.size > 1 }
    }
    val left = sets?.filter { it.key !in skipped }.orEmpty()
    fun kept(set: DupeSet) = keep[set.key]?.takeIf { k -> set.files.any { it.entry.path == k } } ?: set.files.first().entry.path
    val current = left.firstOrNull()

    fun bin(which: List<DupeSet>) {
        val nodes = which.flatMap { set -> kept(set).let { k -> set.extra(k).map { it.entry.node(keep = k) } } }
        merging = true
        scope.launch {
            delay(420) // the copies slide into the kept photo first
            val result = graph.session.bin(Kind.DUPLICATES, nodes)
            gone = gone + result.gone
            merging = false
            snack.binned(graph, result.gone, result.binned)
        }
    }

    Box {
        Page("Duplicates", nav::back) { padding ->
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding), Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.SpaceBetween, Alignment.Bottom) {
                    Text(bytes(left.sumOf { s -> s.extra(kept(s)).sumOf { it.entry.size } }), style = MaterialTheme.typography.displaySmall)
                    Text("${left.size} ${if (left.size == 1) "group" else "groups"} left", color = c.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
                }
                Segments(Match.entries, match, { it.title }) { match = it }
                when {
                    sets == null -> Column(Modifier.fillMaxWidth().padding(vertical = 64.dp)) {
                        Box(Modifier.aspectRatio(1.6f)) {
                            Waiting(if (match == Match.EXACT || progress.second == 0) "Comparing files" else "Compared ${progress.first} of ${progress.second} photos")
                        }
                    }
                    current == null -> Column(Modifier.fillMaxWidth().aspectRatio(1f)) {
                        Blank("No ${match.title.lowercase()} copies", if (match == Match.EXACT) "Try close or similar photos next." else null)
                    }
                    else -> {
                        AnimatedContent(
                            current.key, transitionSpec = { slideInHorizontally { it / 2 } + fadeIn() togetherWith slideOutHorizontally { -it / 2 } + fadeOut() }, label = "group",
                        ) { key ->
                            val set = left.firstOrNull { it.key == key } ?: return@AnimatedContent
                            SetCard(set, kept(set), merging, scan!!.index::rel) { if (!merging) keep = keep + (set.key to it) }
                        }
                        Text("Tap a copy to keep that one instead. Hold to preview.", Modifier.align(Alignment.CenterHorizontally), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            SmallButton("Skip", Modifier.weight(.5f), !merging) { skipped = skipped + current.key }
                            BigButton("Keep one, bin ${current.files.size - 1}", Modifier.weight(1f), !merging) { bin(listOf(current)) }
                        }
                        if (left.size > 1) TextButton({ askAll = true }, Modifier.align(Alignment.CenterHorizontally), !merging) { Text("Do this for every group") }
                    }
                }
            }
        }
        Snack(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
    }
    if (askAll) AlertDialog(
        { askAll = false },
        confirmButton = { TextButton({ askAll = false; bin(left) }) { Text("Move to bin") } },
        dismissButton = { TextButton({ askAll = false }) { Text("Cancel") } },
        title = { Text("Keep one from each group?") },
        text = { Text("${left.sumOf { it.files.size - 1 }} copies go to the bin for 30 days. One from every group stays where it is." + if (match == Match.SIMILAR) " Similar photos are not identical, so look through them first." else "") },
    )
}

@Composable
private fun SetCard(set: DupeSet, kept: String, merging: Boolean, rel: (String) -> String, onKeep: (String) -> Unit) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(c.primaryContainer, RoundedCornerShape(36.dp)).padding(12.dp), Arrangement.spacedBy(8.dp)) {
        set.files.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { photo ->
                    val path = photo.entry.path
                    val on = path == kept
                    val away by animateFloatAsState(if (merging && !on) 0f else 1f, MaterialTheme.motionScheme.defaultSpatialSpec(), label = "merge")
                    val corner = RoundedCornerShape(if (on) 40.dp else 22.dp)
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).scale(away.coerceAtLeast(0f)).alpha(away.coerceIn(0f, 1f)).clip(corner).background(if (on) c.primary else c.surfaceContainer)
                            .combinedClickable(onLongClick = { preview(context, path) }, onLongClickLabel = "Preview") { onKeep(path) }
                            .semantics { selected = on; contentDescription = "${if (on) "Keeping" else "Copy"} ${photo.entry.name}" }.padding(if (on) 5.dp else 0.dp),
                    ) {
                        Thumb(photo.entry, Modifier.fillMaxSize().clip(corner), 512)
                        Text(
                            if (on) "Keep" else rel(path).substringBeforeLast('/', "Main storage").substringAfterLast('/') + ", " + bytes(photo.entry.size),
                            Modifier.align(Alignment.BottomStart).padding(10.dp).background(if (on) c.primary else c.background.copy(alpha = .85f), RoundedCornerShape(10.dp)).padding(8.dp, 3.dp),
                            color = if (on) c.onPrimary else c.onBackground, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}
