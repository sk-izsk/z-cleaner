package com.zsk.zcleaner.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zsk.zcleaner.Graph
import com.zsk.zcleaner.Kept
import com.zsk.zcleaner.Settings
import com.zsk.zcleaner.scan.FileEntry
import com.zsk.zcleaner.scan.Index
import com.zsk.zcleaner.scan.Kind
import com.zsk.zcleaner.scan.Type
import com.zsk.zcleaner.scan.isNever
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Deck(val title: String) { SHOTS("Screenshots"), BLURRY("Blurry"), VIDEOS("Big videos") }

fun deck(index: Index, deck: Deck): List<FileEntry> = index.files.filter { file ->
    val rel = index.rel(file.path)
    if (rel.startsWith("Android/", true) || "/." in file.path) return@filter false
    val shot = "screenshots/" in rel.lowercase() || file.name.startsWith("screenshot", true)
    when (deck) {
        Deck.SHOTS -> shot && Type.of(file) == Type.PHOTO
        Deck.BLURRY -> !shot && Type.of(file) == Type.PHOTO && rel.startsWith("DCIM/", true)
        Deck.VIDEOS -> Type.of(file) == Type.VIDEO && file.size >= 50_000_000
    }
}.let { files -> if (deck == Deck.VIDEOS) files.sortedByDescending { it.size } else files.sortedByDescending { it.time } }

/** How much neighbouring points differ. Sharp edges give large numbers; a shaken photo has none. */
fun sharpness(argb: IntArray, width: Int, height: Int): Double {
    fun grey(i: Int) = argb[i].let { .299 * (it shr 16 and 255) + .587 * (it shr 8 and 255) + .114 * (it and 255) }
    var sum = 0.0
    var squares = 0.0
    var n = 0
    for (y in 1 until height - 1) for (x in 1 until width - 1) {
        val i = y * width + x
        val d = grey(i - 1) + grey(i + 1) + grey(i - width) + grey(i + width) - 4 * grey(i)
        sum += d; squares += d * d; n++
    }
    return if (n == 0) 0.0 else squares / n - (sum / n) * (sum / n)
}

private const val BLURRY = 45.0

private fun blurry(path: String): Boolean = try {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val raw = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((minOf(bounds.outWidth, bounds.outHeight) / 480).coerceAtLeast(1)) })
    if (raw == null) false else {
        // One size for all, or a large photo would always look softer than a small one.
        val scale = 480f / minOf(raw.width, raw.height)
        val small = Bitmap.createScaledBitmap(raw, (raw.width * scale).toInt(), (raw.height * scale).toInt(), true)
        val pixels = IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) }
        sharpness(pixels, small.width, small.height) < BLURRY
    }
} catch (_: OutOfMemoryError) {
    false
}

@Composable
fun SwipeScreen(graph: Graph, nav: Nav, settings: Settings) {
    val scan = rememberScan(graph)
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var kind by remember { mutableStateOf(Deck.SHOTS) }
    var files by remember { mutableStateOf<List<FileEntry>?>(null) }
    var at by remember { mutableIntStateOf(0) }
    var out by remember { mutableStateOf(emptyList<FileEntry>()) }
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    val index = scan?.index
    LaunchedEffect(kind, index == null) {
        files = null
        at = 0
        out = emptyList()
        val now = index ?: return@LaunchedEffect
        files = withContext(Dispatchers.Default) {
            val kept = graph.watch.dao.kept().toHashSet()
            val all = deck(now, kind).filter { it.path !in kept && !isNever(settings.never, it.path) }
            // shortcut: only the newest 500 camera photos are checked for blur, keep results in the database when people want them all
            if (kind != Deck.BLURRY) all
            else all.take(500).chunked(8).flatMap { part -> coroutineScope { part.map { async { it.takeIf { f -> blurry(f.path) } } }.awaitAll().filterNotNull() } }
        }
    }
    fun move(then: () -> Unit = {}) {
        val going = out
        out = emptyList()
        // What was decided leaves the deck, so Undo of a swipe cannot bring back a file that moved.
        files = files?.drop(at)
        at = 0
        // Not this screen's own scope: leaving must not stop it halfway.
        val work = graph.scope.async { graph.session.bin(Kind.LARGE, going.map { it.node() }, kind.title) }
        then()
        scope.launch { work.await().let { snack.binned(graph, it.gone, it.binned) } }
    }
    fun ask(then: () -> Unit) { if (out.isEmpty()) then() else leaving = then }
    BackHandler(out.isNotEmpty()) { leaving = nav::back }
    Box {
        Page("Swipe to clean", { ask(nav::back) }, button = {
            // Always there: if it came with the first swipe, Bin and Keep would jump away under the finger.
            BigButton(if (out.isEmpty()) "Nothing picked for the bin" else "Move ${out.size} to bin, ${bytes(out.sumOf { it.size })}", enabled = out.isNotEmpty()) { move() }
        }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize(), Arrangement.spacedBy(12.dp)) {
                Segments(Deck.entries, kind, { it.title }) { pick -> if (pick != kind) ask { kind = pick } }
                val list = files
                when {
                    list == null -> Box(Modifier.weight(1f)) { Waiting(if (kind == Deck.BLURRY && index != null) "Looking for blurry photos" else "Collecting") }
                    at >= list.size -> Box(Modifier.weight(1f)) {
                        if (out.isEmpty()) Blank(if (list.isEmpty()) "Nothing to look at" else "All done", "What you keep is not asked about again.")
                        else Blank("All done", "${out.size} picked for the bin.")
                    }
                    else -> {
                        Cards(list, at, Modifier.weight(1f)) { keep ->
                            val file = list[at++]
                            if (keep) scope.launch { graph.watch.dao.keep(Kept(file.path)) } else out = out + file
                        }
                    }
                }
                if (!list.isNullOrEmpty()) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text("${(at + 1).coerceAtMost(list.size)} of ${list.size}", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleSmall)
                    if (at > 0) SmallButton("Undo last swipe") {
                        val file = list[--at]
                        out = out.filter { it !== file }
                        scope.launch { graph.watch.dao.unkeep(file.path) }
                    }
                }
            }
        }
        Snack(snack, Modifier.align(Alignment.BottomCenter).padding(bottom = 110.dp))
    }
    leaving?.let { then ->
        AlertDialog(
            { leaving = null },
            confirmButton = { TextButton({ leaving = null; move(then) }) { Text("Move to bin") } },
            dismissButton = { TextButton({ leaving = null; out = emptyList(); then() }) { Text("Leave them") } },
            title = { Text("Move ${out.size} to the bin?") },
            text = { Text("You swiped them away but did not move them yet.") },
        )
    }
}

@Composable
private fun Cards(files: List<FileEntry>, at: Int, modifier: Modifier, onDecide: (Boolean) -> Unit) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val calm = calm()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = with(LocalDensity.current) { maxWidth.toPx() }
        key(files[at].path) {
            val x = remember { Animatable(0f) }
            var gone by remember { mutableStateOf(false) }
            fun decide(keep: Boolean) {
                if (gone) return
                gone = true
                scope.launch {
                    if (!calm) x.animateTo(if (keep) width * 1.4f else -width * 1.4f, tween(220))
                    onDecide(keep)
                }
            }
            Column(Modifier.fillMaxSize(), Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    files.getOrNull(at + 1)?.let {
                        val near = (abs(x.value) / width).coerceIn(0f, 1f)
                        Thumb(it, Modifier.fillMaxSize().graphicsLayer { scaleX = .92f + .08f * near; scaleY = .92f + .08f * near; alpha = .4f + .6f * near }.clip(RoundedCornerShape(36.dp)), 1000, ContentScale.Fit)
                    }
                    Box(
                        Modifier.fillMaxSize().graphicsLayer { translationX = x.value; rotationZ = x.value / width * 10 }
                            .draggable(rememberDraggableState { d -> if (!gone) scope.launch { x.snapTo(x.value + d) } }, Orientation.Horizontal, onDragStopped = { speed ->
                                if (abs(x.value) > width * .28f || abs(speed) > 1_400 && speed * x.value > 0) decide(x.value > 0)
                                else if (!gone) x.animateTo(0f)
                            })
                            .clip(RoundedCornerShape(36.dp)).clickable(onClickLabel = "Open") { preview(context, files[at].path) },
                    ) {
                        Thumb(files[at], Modifier.fillMaxSize(), 1000, ContentScale.Fit)
                        val pull = (abs(x.value) / (width * .28f)).coerceIn(0f, 1f)
                        val keep = x.value > 0
                        Box(
                            Modifier.align(Alignment.Center).graphicsLayer { alpha = pull; scaleX = .6f + .4f * pull; scaleY = .6f + .4f * pull }.size(96.dp)
                                .background(if (keep) c.tertiary else c.primary, RoundedCornerShape(36.dp)), Alignment.Center,
                        ) { Icon(if (keep) Icons.check else Icons.bin, null, Modifier.size(44.dp), if (keep) c.onTertiary else c.onPrimary) }
                    }
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(files[at].name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.titleSmall)
                    Text("${bytes(files[at].size)}, ${DateUtils.getRelativeTimeSpanString(files[at].time)}", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    BigButton("Bin", Modifier.weight(1f), color = c.surfaceContainerHigh, ink = c.onSurface) { decide(false) }
                    BigButton("Keep", Modifier.weight(1f), color = c.tertiary, ink = c.onTertiary) { decide(true) }
                }
            }
        }
    }
}
